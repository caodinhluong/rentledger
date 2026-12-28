# RentLedger — Kết quả nâng cấp đợt 3

- **Ngày:** 2026-12-28
- **Nền:** `main` tại `de518ba` (bản 2.2.0). Bản mới: 2.3.0
- **Phạm vi:** SEC-06, 07, 08 và BUG-17 trong [lộ trình](04-danh-gia-va-lo-trinh-nang-cap.md), cùng việc gỡ ghép mà đợt 2 để lại. Quyết định thiết kế: ADR-14, 15 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đợt này, bấm đăng xuất chỉ xoá token trên trình duyệt, không ai đổi được mật khẩu, kế toán nghỉ việc vẫn vào được, và ai cũng có thể dò mật khẩu không giới hạn. Ghép nhầm một khoản tiền thì không sửa được. Nay cả năm việc đều đã xử lý, có trên giao diện.

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Đăng xuất không có tác dụng trên máy chủ. Token bị lộ dùng được 7 ngày và gia hạn mãi | Đăng xuất là hết hiệu lực ngay. Có nút đăng xuất mọi thiết bị |
| Token gia hạn dùng lại nhiều lần | Mỗi token dùng một lần. Token cũ quay lại thì phiên bị kết thúc và có trong nhật ký |
| Không đổi được mật khẩu | Đổi trong tab **Account**. Mọi thiết bị khác bị đăng xuất |
| Không thu lại được quyền của người đã nghỉ | Chủ nhà xem danh sách tài khoản, đóng và mở lại. Đóng là người đó bị đăng xuất ngay |
| Dò mật khẩu không giới hạn | 10 lần cho mỗi tài khoản từ một địa chỉ, 50 lần cho mỗi địa chỉ, trong 15 phút |
| Băm mật khẩu 65.536 vòng, không nâng được | 600.000 vòng theo khuyến nghị của OWASP. Mật khẩu cũ tự chuyển sang khi chủ của nó đăng nhập |
| Hàng đợi chọn sẵn hoá đơn đầu tiên | Phải tự chọn hoá đơn thì nút ghép mới bấm được |
| Ghép nhầm không sửa được | Mở hoá đơn, bấm **Not for this invoice** và ghi lý do. Hoá đơn mở nợ lại, tiền về hàng đợi. Dùng được cả cho khoản tự khớp |
| Hết phiên thì kẹt ở màn hình chính với lỗi 401. Mất mạng một lúc thì bị đăng xuất | Hết phiên thì về trang đăng nhập kèm lý do. Mất mạng thì vẫn giữ phiên |
| Ô CSV bắt đầu bằng `=` có thể chạy như công thức | Được thêm dấu nháy phía trước |

## 3. Quy tắc cần biết

- Phiên hết hạn sau 7 ngày không dùng, và tối đa 30 ngày.
- Không ai tự đóng được tài khoản của mình, nên luôn còn ít nhất một chủ nhà.
- Phần tiền thừa của khoản ghép nhầm đã được dùng hoặc trả lại thì không gỡ được nữa.
- Gỡ ghép sau khi đã tất toán thì hoá đơn thành khoản nợ của người đã rời đi, vì tiền cọc đã trả rồi.
- Tài khoản demo không đổi mật khẩu và không đóng được, để bản demo luôn dùng được.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 15/15, 19/19, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 55/55 (53 tích hợp, 2 tải đồng thời) |
| Cài mới bằng compose rồi chạy E2E trên image | 6/6 hành trình |
| Nâng cấp dữ liệu do bản 2.0, 2.1 và 2.2 thật tạo ra | Đối chiếu bằng 0. Gỡ hết 4 khoản đã khớp ở mỗi bản: sau từng lần gỡ vẫn bằng 0 |
| Token của bản 2.2, cùng khoá bí mật | Bị từ chối, đăng nhập lại bằng mật khẩu cũ thì được |
| Test có bắt được lỗi không | Phá 11 chỗ khác nhau. Lần đầu bỏ sót 1 (hai người cùng gỡ một khoản), nên đã viết thêm test. Nay cả 11 đều bị bắt; bản đối chứng đạt |

Một bản đánh giá độc lập không tìm thấy bút toán sai, deadlock hay cách né việc thu hồi phiên, nhưng nêu 5 điểm. Cả 5 đã sửa:

1. Khi bật chế độ reverse proxy, người trong cùng mạng nội bộ có thể khai địa chỉ giả để né giới hạn đăng nhập. Nay chỉ tin đúng địa chỉ của proxy; đã thử lại bằng địa chỉ giả và bị chặn ở lần thứ 11.
2. Ngay sau khi nâng cấp, thời gian trả lời cho biết email nào có tài khoản (143 ms so với 938 ms). Nay hai trường hợp tốn công như nhau.
3. Bấm đăng xuất lúc đang đổi mật khẩu thì phiên mới vẫn nằm lại trong trình duyệt. Nay phiên đó bị huỷ.
4. Người khác đăng nhập ở tab bên cạnh thì yêu cầu đang dở có thể được gửi lại dưới tên họ. Nay không gửi lại, và tab cũ chuyển theo người mới.
5. Danh sách tài khoản có nút đóng cho tài khoản demo nhưng bấm luôn báo lỗi. Nay không còn nút đó.

Còn một trường hợp hiếm: nếu một yêu cầu khác bị từ chối đúng lúc đang đổi mật khẩu, trang có thể báo hết phiên dù đã đổi xong. Người dùng đăng nhập lại bằng mật khẩu mới là được.

## 5. Cần làm khi nâng cấp từ bản 2.2

1. Sao lưu cơ sở dữ liệu rồi khởi động bản 2.3.
2. Mọi người đăng nhập lại một lần. Mật khẩu giữ nguyên.
3. Nếu có reverse proxy phía trước, đặt `TRUSTED_PROXY` trong `.env` là địa chỉ của nó và chặn truy cập thẳng vào cổng API. Nếu không, mọi người bị tính chung một địa chỉ và có thể cùng bị khoá.
4. Vào tab **Account** xem có tài khoản nào của người đã nghỉ và đóng lại.

## 6. Chưa làm

- **Quên mật khẩu thì chưa đặt lại được.** Tạm thời chủ nhà đóng tài khoản cũ rồi mời lại bằng địa chỉ email khác.
- Chưa có lớp xác thực thứ hai. Kẻ dò mật khẩu từ rất nhiều địa chỉ khác nhau chỉ bị cản bởi độ dài mật khẩu.
- Token vẫn nằm trong `localStorage`. Nếu trang bị chèn mã độc thì token lấy được, nhưng nay thu hồi được.
- **Vẫn chỉ nên dùng cho một chủ nhà** (SEC-03): kế toán và chủ nhà nào cũng thấy mọi toà nhà.
- Không sửa được hợp đồng sau khi tạo. Chi tiết bậc điện vẫn có thể lệch vài đồng do làm tròn (BUG-13).
- Webhook dùng định dạng riêng. Chưa cổng báo có nào gửi thẳng vào được, và mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
