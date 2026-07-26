# Hướng dẫn Tích hợp Cổng thanh toán VNPay (Frontend React)

Tài liệu này hướng dẫn cách kết nối Frontend React với các API VNPay vừa triển khai ở backend.

---

## 1. Luồng thanh toán tổng quan
1. Người dùng tiến hành đặt hàng. Backend tạo Order ở trạng thái `PENDING`.
2. Frontend gọi API **POST `/api/payment/vnpay/checkout/{orderId}`** để sinh liên kết thanh toán.
3. Backend trả về JSON chứa trường `payUrl` (URL dẫn đến VNPay Sandbox).
4. Frontend chuyển hướng trình duyệt của người dùng sang `payUrl`.
5. Người dùng thực hiện thanh toán trên trang VNPay Sandbox:
   - Sử dụng thẻ test của VNPay (xem thông tin thẻ test bên dưới).
6. Sau khi thanh toán xong, VNPay tự động chuyển hướng người dùng về địa chỉ `VNPAY_RETURN_URL` (mặc định là `http://localhost:5173/payment-result`) kèm theo các tham số kết quả (Query Parameters).
7. Đồng thời, VNPay gọi Webhook IPN (`VNPAY_IPN_URL`) của backend để cập nhật trạng thái đơn hàng bất đồng bộ.
8. Trang `/payment-result` trên frontend hiển thị kết quả dựa trên các query parameters nhận được.

---

## 2. Thông tin thẻ Test VNPay Sandbox
Khi thanh toán trên môi trường Sandbox, hãy sử dụng các thông tin thẻ sau:
- **Ngân hàng**: NCB
- **Số thẻ**: `9704198526191432198`
- **Tên chủ thẻ**: `NGUYEN VAN A`
- **Ngày phát hành**: `07/15`
- **Mã OTP**: `123456`

---

## 3. Hướng dẫn gọi API từ Frontend

### Bước 1: Tạo yêu cầu thanh toán (Checkout)
Khi người dùng bấm nút "Thanh toán", thực hiện gọi API sau:

```javascript
import axios from 'axios';

async function handleVNPayCheckout(orderId) {
  try {
    // API yêu cầu xác thực JWT (trong Header Authorization)
    const token = localStorage.getItem('token');
    
    const response = await axios.post(
      `http://localhost:8080/api/payment/vnpay/checkout/${orderId}`,
      {},
      {
        headers: {
          Authorization: `Bearer ${token}`
        }
      }
    );

    const { payUrl } = response.data;
    if (payUrl) {
      // Chuyển hướng người dùng sang VNPay Sandbox
      window.location.href = payUrl;
    }
  } catch (error) {
    console.error("Lỗi khởi tạo thanh toán VNPay:", error);
    alert("Không thể khởi tạo cổng thanh toán VNPay. Vui lòng thử lại!");
  }
}
```

### Bước 2: Nhận và hiển thị kết quả tại trang `PaymentResult`
Cấu hình router trên React App để bắt URL `/payment-result`. Ví dụ component `PaymentResult.jsx`:

```jsx
import React, { useEffect, useState } from 'react';
import { useSearchParams, useNavigate } from 'react-router-dom';

export default function PaymentResult() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const [status, setStatus] = useState('processing'); // processing | success | failed

  const responseCode = searchParams.get('vnp_ResponseCode');
  const orderId = searchParams.get('vnp_TxnRef');
  const amount = searchParams.get('vnp_Amount');
  const transactionNo = searchParams.get('vnp_TransactionNo');

  useEffect(() => {
    if (responseCode === '00') {
      setStatus('success');
    } else {
      setStatus('failed');
    }
  }, [responseCode]);

  return (
    <div style={{ padding: '40px', textAlign: 'center' }}>
      {status === 'processing' && <h2>Đang xử lý kết quả giao dịch...</h2>}
      
      {status === 'success' && (
        <div className="payment-success">
          <h2 style={{ color: '#2ecc71' }}>Thanh toán thành công!</h2>
          <p>Mã đơn hàng: <strong>{orderId}</strong></p>
          <p>Số tiền: <strong>{parseInt(amount) / 100} VND</strong></p>
          <p>Mã giao dịch VNPay: <strong>{transactionNo}</strong></p>
          <button onClick={() => navigate('/orders')}>Xem danh sách đơn hàng</button>
        </div>
      )}

      {status === 'failed' && (
        <div className="payment-failed">
          <h2 style={{ color: '#e74c3c' }}>Thanh toán thất bại hoặc đã bị hủy</h2>
          <p>Mã đơn hàng: <strong>{orderId}</strong></p>
          <p>Mã lỗi từ VNPay: <strong>{responseCode}</strong></p>
          <button onClick={() => navigate('/cart')}>Quay lại giỏ hàng</button>
        </div>
      )}
    </div>
  );
}
```

---

## 4. Kiểm tra trạng thái đồng bộ
Trang `/payment-result` nhận thông tin từ Client redirect. 
Để đảm bảo trạng thái hiển thị chính xác nhất (vì IPN có thể xử lý chậm hơn vài giây), Frontend có thể gọi API Backend:
**GET `/api/orders/{orderId}`** để lấy trạng thái thực tế của đơn hàng từ database (`status: "PAID"` hoặc `status: "PENDING"`, `status: "CANCELLED"`).
