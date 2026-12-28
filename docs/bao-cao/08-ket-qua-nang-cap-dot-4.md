# RentLedger — Kết quả nâng cấp đợt 4

- **Ngày:** 2026-12-28
- **Nền:** `main` tại `515c97a` (bản 2.3.0). Bản mới: 2.4.0
- **Phạm vi:** hai việc mà [đợt 3](07-ket-qua-nang-cap-dot-3.md) để lại: đặt lại mật khẩu khi quên và sửa hợp đồng. Quyết định thiết kế: ADR-16, 17 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đợt này, người quên mật khẩu phải bỏ tài khoản cũ, chủ nhà quên thì không còn đường vào. Tăng giá thuê, thêm người ở, thay công tơ hay gõ nhầm tiền cọc đều phải tất toán rồi lập hợp đồng mới. Nay cả hai việc làm được trên giao diện.

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Quên mật khẩu thì phải đóng tài khoản và mời lại bằng email khác | Chủ nhà bấm **Forgot the password** trong tab **Account**, gửi mã cho người đó. Mã dùng một lần, trong 24 giờ |
| Chủ nhà quên mật khẩu thì mất quyền vào | Đặt `RESET_CODE_FOR` trong `.env`, khởi động lại rồi đọc mã trong log |
| Hợp đồng không sửa được gì | Nút **Change the lease** sửa tên, điện thoại, số người, giá thuê, tiền cọc và chỉ số công tơ |
| Huỷ hoá đơn sau khi công tơ bị đổi thì lần lập sau có thể tính sai | Việc huỷ bị từ chối, kèm chỉ số cần đặt lại |
| Cài mới xong, `/health` báo ổn khi tài khoản đầu tiên chưa tạo xong | Trả về 503 cho tới khi đăng nhập được |
| Bấm nút ở toà nhà nhiều phòng thì form và thông báo hiện ngoài màn hình | Trang tự cuộn tới chỗ vừa mở hoặc vừa trả lời |

## 3. Quy tắc cần biết

- Giá thuê và số người mới tính từ hoá đơn kế tiếp. Hoá đơn đã phát hành giữ nguyên.
- Đổi tiền cọc là có tiền ra hoặc vào, nên phần chênh lệch được ghi sổ (1100/2200). Đổi tiền cọc hoặc công tơ phải ghi lý do.
- Nếu có khoản thanh toán hay hoá đơn mới trong lúc form đang mở, hệ thống yêu cầu mở lại form.
- Số ghi sai nằm trên hoá đơn thì huỷ hoá đơn đó, công tơ tự quay về. Không sửa công tơ trước.
- Đặt lại mật khẩu làm mọi thiết bị bị đăng xuất. Ai cầm mã thì vào được tài khoản, nên chỉ gửi cho đúng người.
- Trên web không tạo được mã cho tài khoản chủ nhà, để người ngồi vào máy đang mở không chiếm được tài khoản.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 15/15, 22/22, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 63/63 (61 tích hợp, 2 tải đồng thời) |
| Cài mới bằng compose rồi chạy E2E trên image | 7/7 hành trình |
| Nâng cấp dữ liệu do bản 2.0, 2.1, 2.2 và 2.3 thật tạo ra | Sửa giá thuê và tiền cọc cả 7 hợp đồng ở mỗi bản: đối chiếu vẫn bằng 0. Phiên đăng nhập của bản 2.3 vẫn dùng được |
| Test có bắt được lỗi không | Phá 10 chỗ khác nhau. Lần đầu bỏ sót 1 (mã còn hiệu lực sau khi đóng tài khoản), nên đã viết lại test. Nay cả 10 đều bị bắt; bản đối chứng đạt |
| Màn hình rộng 390 px | Không tràn ngang |

Bản đánh giá độc lập chạy thêm 25 vòng sửa cọc, chuyển khoản, lập hoá đơn và tất toán cùng lúc: không lệch sổ, không deadlock. Bản này nêu 5 điểm, cả 5 đã sửa:

1. **Nặng nhất:** khi bật demo, ai cũng có thể dùng tài khoản chủ nhà demo để tạo mã và chiếm tài khoản chủ nhà thật. Nay không tạo được mã cho chủ nhà qua web.
2. Sửa công tơ rồi huỷ hoá đơn làm mất phần điện nước của tháng đó mà không báo. Nay bị từ chối kèm hướng dẫn.
3. Ô mật khẩu mới giữ lại mật khẩu vừa gõ sai. Nay được xoá khi chuyển form.
4. Test "đóng tài khoản thì mã hết hiệu lực" không thật sự kiểm tra gì. Đã viết lại.
5. Đổi sang toà nhà khác mà form hợp đồng của toà cũ vẫn mở. Nay form đóng lại.

## 5. Cần làm khi nâng cấp từ bản 2.3

Sao lưu cơ sở dữ liệu rồi khởi động bản 2.4. Không ai phải đăng nhập lại.

## 6. Chưa làm

- Không đổi được mã phòng của hợp đồng, vì hoá đơn và mã chuyển khoản mang theo nó.
- Thay công tơ giữa tháng thì phần còn lại trên công tơ cũ phải tự tính.
- **Vẫn chỉ nên dùng cho một chủ nhà** (SEC-03).
- Chưa có lớp xác thực thứ hai. Chi tiết bậc điện vẫn có thể lệch vài đồng do làm tròn (BUG-13).
- Webhook dùng định dạng riêng. Chưa cổng báo có nào gửi thẳng vào được, và mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
