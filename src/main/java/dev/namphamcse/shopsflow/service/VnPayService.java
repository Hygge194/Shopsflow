package dev.namphamcse.shopsflow.service;

import dev.namphamcse.shopsflow.config.VnPayConfig;
import dev.namphamcse.shopsflow.entity.Order;
import dev.namphamcse.shopsflow.entity.OrderItem;
import dev.namphamcse.shopsflow.entity.Product;
import dev.namphamcse.shopsflow.entity.User;
import dev.namphamcse.shopsflow.entity.enums.OrderStatus;
import dev.namphamcse.shopsflow.exception.BusinessRuleViolationException;
import dev.namphamcse.shopsflow.exception.ResourceNotFoundException;
import dev.namphamcse.shopsflow.repository.OrderRepository;
import dev.namphamcse.shopsflow.repository.ProductRepository;
import dev.namphamcse.shopsflow.util.VnPayUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
public class VnPayService {

    private final OrderRepository orderRepo;
    private final ProductRepository productRepo;
    private final VnPayConfig vnPayConfig;

    @Transactional
    public String createPaymentLink(Long orderId, User user, HttpServletRequest request) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (!order.getUser().getId().equals(user.getId())) {
            throw new BusinessRuleViolationException("Order does not belong to user: " + orderId);
        }

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new BusinessRuleViolationException("Order is not pending: " + orderId);
        }

        String vnp_Version = "2.1.0";
        String vnp_Command = "pay";
        String vnp_TxnRef = String.valueOf(order.getId());
        String vnp_IpAddr = VnPayUtil.getIpAddress(request);
        String vnp_TmnCode = vnPayConfig.getTmnCode();

        Map<String, String> vnp_Params = new HashMap<>();
        vnp_Params.put("vnp_Version", vnp_Version);
        vnp_Params.put("vnp_Command", vnp_Command);
        vnp_Params.put("vnp_TmnCode", vnp_TmnCode);

        // VNPay amount is multiplied by 100 (subunits)
        BigDecimal amount = order.getTotalAmount().multiply(new BigDecimal(100)).setScale(0, RoundingMode.HALF_UP);
        vnp_Params.put("vnp_Amount", amount.toPlainString());
        vnp_Params.put("vnp_CurrCode", "VND");

        vnp_Params.put("vnp_TxnRef", vnp_TxnRef);
        vnp_Params.put("vnp_OrderInfo", "Thanh toan don hang " + vnp_TxnRef);
        vnp_Params.put("vnp_OrderType", "other");
        vnp_Params.put("vnp_Locale", "vn");
        vnp_Params.put("vnp_ReturnUrl", vnPayConfig.getReturnUrl());
        vnp_Params.put("vnp_IpAddr", vnp_IpAddr);

        ZonedDateTime createdDate = ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
        String vnp_CreateDate = createdDate.format(formatter);
        vnp_Params.put("vnp_CreateDate", vnp_CreateDate);

        String vnp_ExpireDate = createdDate.plusMinutes(15).format(formatter);
        vnp_Params.put("vnp_ExpireDate", vnp_ExpireDate);

        List<String> fieldNames = new ArrayList<>(vnp_Params.keySet());
        Collections.sort(fieldNames);
        StringBuilder hashData = new StringBuilder();
        StringBuilder query = new StringBuilder();
        Iterator<String> itr = fieldNames.iterator();
        while (itr.hasNext()) {
            String fieldName = itr.next();
            String fieldValue = vnp_Params.get(fieldName);
            if ((fieldValue != null) && (fieldValue.length() > 0)) {
                try {
                    String encField = URLEncoder.encode(fieldName, StandardCharsets.US_ASCII.toString());
                    String encValue = URLEncoder.encode(fieldValue, StandardCharsets.US_ASCII.toString());

                    hashData.append(encField).append('=').append(encValue);
                    query.append(encField).append('=').append(encValue);
                } catch (UnsupportedEncodingException e) {
                    throw new RuntimeException("Encoding failure", e);
                }
                if (itr.hasNext()) {
                    query.append('&');
                    hashData.append('&');
                }
            }
        }

        String queryUrl = query.toString();
        String vnp_SecureHash = VnPayUtil.hmacSHA512(vnPayConfig.getHashSecret().trim(), hashData.toString());
        return vnPayConfig.getApiUrl() + "?" + queryUrl + "&vnp_SecureHash=" + vnp_SecureHash;
    }

    @Transactional
    public Map<String, String> processIpn(Map<String, String> params) {
        String vnp_SecureHash = params.get("vnp_SecureHash");

        // Verify Signature
        Map<String, String> sortedParams = new TreeMap<>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key.startsWith("vnp_") && !key.equals("vnp_SecureHash") && !key.equals("vnp_SecureHashType")) {
                sortedParams.put(key, val);
            }
        }

        StringBuilder hashData = new StringBuilder();
        Iterator<Map.Entry<String, String>> itr = sortedParams.entrySet().iterator();
        while (itr.hasNext()) {
            Map.Entry<String, String> entry = itr.next();
            try {
                hashData.append(URLEncoder.encode(entry.getKey(), StandardCharsets.US_ASCII.toString()));
                hashData.append('=');
                hashData.append(URLEncoder.encode(entry.getValue(), StandardCharsets.US_ASCII.toString()));
            } catch (UnsupportedEncodingException e) {
                // Ignore
            }
            if (itr.hasNext()) {
                hashData.append('&');
            }
        }

        String calculatedHash = VnPayUtil.hmacSHA512(vnPayConfig.getHashSecret().trim(), hashData.toString());
        if (!calculatedHash.equalsIgnoreCase(vnp_SecureHash)) {
            return Map.of("RspCode", "97", "Message", "Invalid Checksum");
        }

        // Find Order
        String txnRef = params.get("vnp_TxnRef");
        if (txnRef == null) {
            return Map.of("RspCode", "01", "Message", "Order not found");
        }
        Long orderId;
        try {
            orderId = Long.parseLong(txnRef);
        } catch (NumberFormatException e) {
            return Map.of("RspCode", "01", "Message", "Order not found");
        }

        Order order = orderRepo.findById(orderId).orElse(null);
        if (order == null) {
            return Map.of("RspCode", "01", "Message", "Order not found");
        }

        // Verify Amount
        String amountStr = params.get("vnp_Amount");
        if (amountStr == null) {
            return Map.of("RspCode", "04", "Message", "Invalid Amount");
        }
        BigDecimal vnpAmount = new BigDecimal(amountStr).divide(new BigDecimal(100));
        if (order.getTotalAmount().compareTo(vnpAmount) != 0) {
            return Map.of("RspCode", "04", "Message", "Invalid Amount");
        }

        // Verify Order status is PENDING
        if (order.getStatus() != OrderStatus.PENDING) {
            return Map.of("RspCode", "02", "Message", "Order already confirmed");
        }

        // Process status
        String responseCode = params.get("vnp_ResponseCode");
        String transactionNo = params.get("vnp_TransactionNo");
        if ("00".equals(responseCode)) {
            order.setStatus(OrderStatus.PAID);
            order.setVnpayTransId(transactionNo);
            orderRepo.save(order);
        } else {
            order.setStatus(OrderStatus.CANCELLED);
            // Restore inventory stock
            for (OrderItem item : order.getItems()) {
                Product product = item.getProduct();
                product.setStockQuantity(product.getStockQuantity() + item.getQuantity());
                productRepo.save(product);
            }
            orderRepo.save(order);
        }

        return Map.of("RspCode", "00", "Message", "Confirm Success");
    }
}
