# RentLedger — Kết quả nâng cấp đợt 2

- **Ngày:** 2026-12-28
- **Nền:** `main` tại `e2d996f` (bản 2.1.0). Bản mới: 2.2.0
- **Phạm vi:** BUG-06, BUG-07, BUG-10 trong [lộ trình](04-danh-gia-va-lo-trinh-nang-cap.md), cùng hai việc đợt 1 để lại: ghi sổ tiền trả lại sau tất toán và sửa thông tin toà nhà. Quyết định thiết kế: ADR-11, 12, 13 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đợt này, chủ nhà không tạo được hợp đồng đúng từ giao diện, tiền về thiếu mã không có trong sổ, tiền trả lại người thuê không ghi được, và số ngày trễ hạn do người bấm tự khai. Nay cả bốn việc đều làm được trên giao diện, và mọi khoản tiền vào ra tài khoản đều có trong sổ cái.

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Biểu mẫu hợp đồng gửi ngầm 2 người ở, một số điện thoại mẫu, chỉ số đầu 100 kWh và 10 m³ | Có đủ 8 ô, ban đầu đều trống. Chỉ số điện thoại được bỏ trống |
| Biểu mẫu lập hoá đơn điền sẵn chỉ số mới bằng chỉ số cũ cộng 245 kWh và 9 m³ | Để trống, chỉ gợi ý chỉ số cũ. Tháng mặc định là tháng hiện tại, không còn cố định `2027-01` |
| Tất toán điền sẵn 200.000đ tiền hư hại | Để trống và bắt buộc nhập, vì tất toán không hoàn tác được |
| Tiền về thiếu mã chỉ nằm trong hàng đợi, sổ cái không biết | Vào sổ ngay, ở tài khoản mới 2190. Khi ghép với hoá đơn thì chuyển sang đúng chỗ |
| Tiền không phải tiền nhà nằm trong hàng đợi mãi | Chủ nhà đưa ra khỏi sổ, bắt buộc ghi lý do |
| Tiền về sau tất toán hiện là "phải trả lại" nhưng không ghi sổ được | Có nút ghi nhận đã trả. Không trả quá số đang giữ |
| Hoá đơn không có hạn trả | Hạn trả bằng ngày lập cộng số ngày của toà nhà (mặc định 5, đặt được từ 0 đến 60) |
| Người bấm tự khai số ngày trễ, bấm nhiều lần thì cộng dồn, nợ 30.000đ vẫn bị phạt 50.000đ | Hệ thống tự đếm ngày. Chưa quá hạn thì từ chối. Mỗi lần chỉ thu thêm phần chênh, tổng không quá 10% và không vượt khoản nợ |
| Không sửa được toà nhà | Có tab riêng cho chủ nhà. Đổi số tài khoản thì mã QR của mọi hoá đơn còn nợ đổi theo, và nhật ký ghi cả số cũ lẫn số mới |

Sửa kèm: người đăng nhập sau trên cùng cửa sổ không còn thấy trang trống hoặc hợp đồng đã chọn của người trước. Các action trong workflow CI đã lên phiên bản chạy Node 24.

## 3. Quy tắc phí trễ hạn

- 1% mỗi ngày trên phần tiền nhà còn nợ, tối đa 10%, tối thiểu 50.000đ, không bao giờ vượt khoản nợ đó.
- Tiền trả vào được tính cho tiền nhà trước, phí sau. Vì vậy không có phí chồng lên phí.
- Có thể nhập số khác qua API, nhưng không vượt mức của 10 ngày.
- Khoản hư hại sau tất toán không bị tính phí trễ hạn.
- Hệ thống không tự thu phí. Phải có người bấm.

Mức 1%, 10% và 50.000đ giữ nguyên từ bản cũ, đang cố định trong mã. **Chủ nhà cần đối chiếu với hợp đồng thuê của mình.**

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 14/14, 11/11, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 40/40 |
| Cài mới bằng compose rồi chạy E2E trên image | 5/5 hành trình |
| Nâng cấp dữ liệu do bản 2.0 và bản 2.1 thật tạo ra | Đối chiếu bằng 0 ở cả bốn mục. 4 khoản chờ (1.800.000đ) đã vào sổ. Sau đó ghép, đưa ra và trả lại tiền: vẫn bằng 0 |
| Dữ liệu cũ sai, hoặc thiếu khoá bí mật | API vẫn dừng và nêu lý do như đợt 1 |
| Đổi tài khoản cùng lúc với lập hoá đơn, tạo hợp đồng và tiền về | 12 vòng, không hoá đơn còn nợ nào giữ tài khoản cũ |
| Test có bắt được lỗi không | Phá 7 chỗ khác nhau. Lần đầu test bỏ sót 2 khoá khi đổi tài khoản, nên đã viết thêm test. Nay cả 7 đều bị bắt; bản đối chứng đạt |

**Đánh giá độc lập** chạy 25 vòng, mỗi vòng 11 thao tác cùng lúc trên hai toà nhà. Không tìm thấy chỗ nào ghi sai hay ghi trùng tiền, không có đường nào để người thuê làm được việc của chủ nhà. Có 6 điểm cần sửa, đều đã sửa:

1. Webhook gửi số tài khoản nhận bị sai dạng thì cả khoản tiền bị từ chối, dù mã hoá đơn đúng. Nay trường này chỉ là gợi ý.
2. Xoá trống ô tiền hư hại rồi bấm xác nhận thì tất toán với 0 đồng. Nay ô này bắt buộc nhập.
3. Bảng xem trước tất toán không cập nhật khi trả lại tiền dư trong lúc đang mở.
4. Hai người cùng mở trang toà nhà: người lưu sau có thể vô tình đặt lại số tài khoản cũ. Nay bị từ chối và được nhắc tải lại.
5. Ký tự NUL trong ô chữ báo sai loại lỗi.
6. Bộ test tích hợp phụ thuộc thứ tự chạy nên có thể hỏng ngẫu nhiên trên CI (lỗi có từ đợt 1). Nay thứ tự được cố định.

## 5. Cần làm khi nâng cấp từ bản 2.1

1. Sao lưu cơ sở dữ liệu rồi khởi động bản 2.2.
2. Mở hàng đợi đối soát. Các khoản đang chờ nay nằm trong sổ, nên hãy đưa những khoản không phải tiền nhà ra ngoài.
3. Vào tab **Building** đặt số ngày trả theo hợp đồng. Hoá đơn cũ được gán hạn là ngày lập cộng 5, nên hoá đơn còn nợ lâu sẽ hiện quá hạn ngay.
4. Hệ thống nào đang gọi API phí trễ hạn với `daysOverdue` thì giá trị đó nay bị bỏ qua.

## 6. Chưa làm

- **Vẫn chỉ nên dùng cho một chủ nhà** (SEC-03): kế toán và chủ nhà nào cũng thấy mọi toà nhà.
- Nếu có nhiều toà nhà mà cổng báo có không gửi số tài khoản nhận, khoản thiếu mã tạm tính cho toà nhà lâu nhất cho tới khi được ghép.
- Hàng đợi đối soát chọn sẵn hoá đơn còn nợ đầu tiên. Bấm vội thì ghép nhầm, và chưa có thao tác gỡ ghép.
- Không sửa được hợp đồng sau khi tạo.
- Người thuê đã lưu ảnh mã QR cũ vẫn trả vào tài khoản cũ.
- Chi tiết bậc điện vẫn có thể lệch số tiền trên hoá đơn do làm tròn (BUG-13). Hết phiên đăng nhập thì giao diện chưa tự về trang đăng nhập (BUG-17).
- Chưa giới hạn số lần đăng nhập sai (SEC-07), chưa thu hồi được phiên (SEC-06), xuất CSV chưa chặn công thức (SEC-08).
- Webhook dùng định dạng riêng. Chưa cổng báo có nào gửi thẳng vào được, và mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
