# RentLedger — Kết quả nâng cấp đợt 8

- **Ngày:** 2026-12-30
- **Nền:** `main` tại `98991d5` (bản 2.7.0). Bản mới: 2.8.0
- **Phạm vi:** N2-04 và BUG-05 (đọc mã hoá đơn trong nội dung chuyển khoản). Quyết định thiết kế: ADR-21 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Ngân hàng thường thêm chữ trước và sau nội dung chuyển khoản, dính chữ vào mã hoặc chèn khoảng trắng giữa mã. Bản 2.7 không đọc được những trường hợp đó, nên tiền nằm trong hàng đợi dù khách đã ghi đúng mã. Nay các dạng này được đọc đúng và hoá đơn tự thành đã trả.

Với khoản tiền không có mã, hàng đợi gợi ý hoá đơn có khả năng nhất. Người dùng vẫn phải tự chọn và xác nhận.

## 2. Những gì đã đổi

| Nội dung chuyển khoản | Bản 2.7 | Bản 2.8 |
| :-- | :-- | :-- |
| `RL202612P302A4F1chuyen tien` | Vào hàng đợi | Trả hoá đơn |
| `RL 202612 P302 A4F1` | Vào hàng đợi | Trả hoá đơn |
| `QRL202612P302A4F1` | Vào hàng đợi | Trả hoá đơn |
| Có hai mã, mã đầu đã trả xong | Tính hết vào mã đầu, thành tiền dư | Trả hoá đơn còn nợ |
| Mã bị cắt hoặc sai ở 4 ký tự cuối | Vào hàng đợi, không gợi ý | Vào hàng đợi, gợi ý đúng phòng |
| `NGUYEN VAN AN chuyen tien`, `phong 302`, số điện thoại | Vào hàng đợi, không gợi ý | Vào hàng đợi, có gợi ý kèm lý do |

Gợi ý tính trên mọi toà nhà của chủ nhà, và nêu lý do: mã, điện thoại, tên, phòng, số tiền. Nếu có hơn ba hoá đơn khớp ngang nhau thì không gợi ý, vì lúc đó chỉ là đoán.

## 3. Quyết định đáng chú ý

**Giữ nguyên dạng mã, khác với lộ trình ban đầu.** Lộ trình đề xuất mã mới có chữ số kiểm tra. Bản này so từng đoạn trong nội dung với mã có thật trong cơ sở dữ liệu, nên mã gõ sai không khớp với hoá đơn nào và chữ số kiểm tra không thêm được gì. Mã cũ vẫn đọc được bằng mắt trên sao kê (tháng và phòng), và các mã QR đã gửi khách không đổi.

## 4. Bằng chứng

Tất cả chạy trên mã cuối cùng, sau khi sửa theo đánh giá độc lập.

| Kiểm tra | Kết quả |
| :-- | :-- |
| Unit (Java) | 69 đạt (trước 23) |
| Tích hợp và tải đồng thời | 104 đạt (102 + 2) |
| Giao diện web | 26 đạt, kiểm tra kiểu đạt |
| Hành trình trình duyệt thật | 8/8 đạt, trên cơ sở dữ liệu trống |
| Nâng cấp từ bản 2.7 thật | Dữ liệu giữ nguyên, khoản cũ dính chữ có gợi ý đúng phòng, sổ cái vẫn khớp |
| Cố ý làm hỏng mã 20 chỗ | Test bắt được cả 20 |

Đánh giá độc lập tìm ra 3 lỗi mức trung bình, đã sửa và có test:

1. **Dò mã của chủ nhà khác.** Một chủ nhà có thể gửi nhiều mã đoán vào tài khoản của mình và biết mã nào có thật. Nay chỉ mã của chính họ được tính.
2. **Hai khoản về cùng lúc, cùng ghi hai mã.** Cả hai từng trả vào hoá đơn đầu, hoá đơn sau vẫn nợ. Bản 2.7 cũng bị. Nay hệ thống khoá trước rồi mới chọn.
3. **Gợi ý nhầm người.** Mã gõ sai của phòng P302 có thể trông giống mã của phòng P3. Nay hoá đơn đã trả cũng được dùng để nhận ra đúng khách.

Các điểm nhỏ cũng đã sửa: nút gợi ý hiện mã và toà nhà để phân biệt, bỏ khớp vẫn giữ được mã, và "phong 3/2027" không còn bị hiểu là phòng 3.

## 5. Cần làm khi nâng cấp từ bản 2.7

Sao lưu rồi khởi động bản 2.8. Cơ sở dữ liệu không đổi cấu trúc, không ai phải đăng nhập lại. Các khoản đang chờ trong hàng đợi không tự khớp lại, nhưng sẽ có gợi ý.

## 6. Chưa làm

- **Chưa có mẫu nội dung chuyển khoản thật.** Các mẫu trong test do tôi dựng theo những dạng đã biết. Nếu bạn gặp nội dung có mã đúng mà vẫn vào hàng đợi, gửi lại đoạn đó (xoá tên và số tài khoản) để thêm vào test.
- Chỉ đọc 2.000 ký tự đầu của nội dung. Bản 2.7 đọc cả phần sau, nhưng nội dung chuyển khoản thực tế ngắn hơn nhiều.
- Một khoản chuyển chỉ trả một hoá đơn, kể cả khi ghi nhiều mã. Phần dư thành tiền trả trước của khách đó.
- Khách dùng lại mã QR của tháng trước đã trả thì tiền thành tiền trả trước, hoá đơn mới vẫn nợ cho tới khi có người bấm trừ.
- Chưa thử với tài khoản SePay thật, và mã QR chưa được quét bằng ứng dụng ngân hàng thật.
