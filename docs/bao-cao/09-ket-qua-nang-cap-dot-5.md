# RentLedger — Kết quả nâng cấp đợt 5

- **Ngày:** 2026-12-28
- **Nền:** `main` tại `e83e269` (bản 2.4.0). Bản mới: 2.5.0
- **Phạm vi:** N2-01 (SEC-03): nhiều chủ nhà dùng chung một máy chủ mà không thấy dữ liệu và không đụng tới tiền của nhau. Quyết định thiết kế: ADR-18 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đợt này, mọi kế toán và chủ nhà đều thấy mọi toà nhà, mọi khoản tiền chờ khớp và toàn bộ nhật ký. Muốn có chủ nhà thứ hai thì phải cài một máy chủ khác. Nay mỗi chủ nhà có toà nhà, người dùng, tiền chờ khớp và nhật ký riêng. Tiền về được chia theo số tài khoản nhận.

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Mọi chủ nhà và kế toán thấy tất cả | Mỗi người chỉ thấy dữ liệu của chủ nhà mình. Hỏi tới dữ liệu của người khác thì nhận 404, như thể không tồn tại |
| Mã chuyển khoản đúng là hoá đơn được trả, tiền vào tài khoản nào cũng được | Tiền phải vào tài khoản của chính chủ nhà đó. Người thuê không thể tự chuyển cho mình với mã của chủ nhà khác |
| Hai toà nhà của hai chủ có thể ghi cùng số tài khoản | Số tài khoản thuộc về người nhập trước, kể cả sau khi họ đổi sang số khác |
| Tiền vào tài khoản lạ không có dấu hiệu gì | Có mã đúng thì vào hàng đợi của chủ nhà đó kèm cảnh báo. Không có mã thì ghi log, và tự hiện ra khi có chủ nhà nhập số tài khoản ấy |
| Đổi `ADMIN_EMAIL` tạo thêm chủ nhà cho cùng các toà nhà | Tạo chủ nhà mới với dữ liệu riêng, bắt đầu từ trống |
| Bật demo trên cơ sở dữ liệu thật thì tài khoản có mật khẩu công khai hoạt động | API từ chối khởi động, nói rõ lý do và không đụng vào cơ sở dữ liệu |
| Ai tự mời mình vào lúc demo thì vẫn vào được sau khi chuyển sang dùng thật | Khi chủ nhà thật tiếp quản dữ liệu demo, mọi tài khoản khác bị đóng và mã mời cũ hết hạn |

## 3. Quy tắc cần biết

- Khi có từ hai chủ nhà, webhook **phải gửi `accountNo`** (số tài khoản nhận tiền). Thiếu nó thì chỉ còn mã trong nội dung chuyển khoản để dựa vào.
- Người vận hành máy chủ giữ `WEBHOOK_HMAC_SECRET`. Chủ nhà nào biết khoá này có thể ghi tiền cho người khác.
- Không ai phải chứng minh tài khoản ngân hàng là của mình. Nếu ai đó nhập nhầm số tài khoản của người khác, người vận hành chuyển lại cả số tài khoản lẫn tiền bằng SQL có trong README.
- Có từ hai chủ nhà thì tiền không mã vào tài khoản lạ không hiện cho ai, kể cả khi mới có một người lập toà nhà, vì tiền có thể là của người kia.
- Người thuê chuyển sang chủ nhà khác thì giữ tài khoản. Mọi phiên đăng nhập khác và mã đặt lại mật khẩu cũ hết hiệu lực. Nếu chủ nhà cũ từng tạo mã đặt lại, nên đổi mật khẩu.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 16/16, 23/23, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 78/78 (76 tích hợp, 2 tải đồng thời) |
| Các lớp test (trừ phiên đăng nhập) chạy chung một cơ sở dữ liệu, xuôi và ngược thứ tự | Đạt cả hai |
| Mọi endpoint nhận mã bản ghi | Test tự lấy danh sách 20 endpoint từ ứng dụng đang chạy và gọi bằng dữ liệu của chủ nhà khác: đều 404. Thêm endpoint mới mà quên kiểm tra thì test đỏ |
| Cài mới bằng compose rồi chạy E2E trên image | 7/7 hành trình, lặp lại trên cơ sở dữ liệu trống |
| Nâng cấp dữ liệu do bản 2.0 đến 2.4 thật tạo ra | Sửa cả 7 hợp đồng ở mỗi bản: đối chiếu vẫn bằng 0. Chuyển sang dùng thật thì tài khoản demo hết vào được; chủ nhà thứ hai không thấy gì của người thứ nhất; bật lại demo thì bị từ chối |
| Test có bắt được lỗi không | Phá 17 chỗ khác nhau, cả 17 đều bị bắt; bản đối chứng đạt |

Bản đánh giá độc lập chạy hai lượt. Lượt đầu nêu 12 điểm, trong đó hai điểm nghiêm trọng: giao dịch giả lập của demo có thể chiếm mã của giao dịch thật, và tài khoản demo có thể nằm chung với chủ nhà thật. Lượt hai xác nhận các điểm đó đã đóng và nêu thêm sáu điểm:

1. **Nặng nhất:** người lạ tự mời mình vào lúc demo vẫn đọc được dữ liệu sau khi chuyển sang dùng thật. Nay các tài khoản đó bị đóng khi chủ nhà thật tiếp quản.
2. Tiền của chủ nhà chưa lập toà nhà bị ghi vào sổ của người kia. Nay chờ tới khi có người nhập số tài khoản.
3. Bản mới từ chối khởi động nhưng đã kịp đổi cơ sở dữ liệu, nên không quay về bản cũ được. Nay kiểm tra trước khi đổi.
4. Nhập nhầm số tài khoản thì chặn luôn chủ thật. Nay có cách chuyển lại, và cách đó có test.
5. Tiền về đúng lúc chủ nhà đang nhập số tài khoản có thể không hiện cho ai. Nay hai việc chờ nhau.
6. Gỡ khoản ghép của tiền vào tài khoản lạ thì tiền vẫn nằm trong sổ. Giữ nguyên cách ghi, thêm hướng dẫn ngay ở nút gỡ.

Trong lúc chạy lặp, E2E hỏng hai lần. Một lần do bài test đếm hàng đợi trước khi trang tải lại xong; đã sửa bài test. Lần kia là hết giờ chờ ở hành trình 2 khi máy đang tải nặng, chưa rõ nguyên nhân và không gặp lại.

Các sửa đổi cho sáu điểm trên có test và được phá thử, nhưng chưa qua lượt đánh giá thứ ba.

## 5. Cần làm khi nâng cấp từ bản 2.4

Sao lưu cơ sở dữ liệu rồi khởi động bản 2.5. Không ai phải đăng nhập lại, và mọi dữ liệu đang có thuộc về một chủ nhà.

- Nên bắt đầu dùng thật bằng cơ sở dữ liệu trống, không dùng tiếp dữ liệu demo.
- Đang chạy `DEMO=true` cùng chủ nhà thật hoặc cùng `ADMIN_EMAIL` thì phải đặt `DEMO=false`, nếu không API không khởi động.
- Chương trình gọi API: id không tồn tại nay trả 404, trước đây có chỗ trả 400 hoặc danh sách rỗng.

## 6. Chưa làm

- Một email chỉ dùng được cho một chủ nhà. Kế toán làm cho hai chủ cần hai email. Một toà nhà có hai chủ thì dùng chung một tài khoản chủ nhà.
- Webhook không cho biết ngân hàng nhận, nên hai chủ nhà không thể có cùng số tài khoản ở hai ngân hàng khác nhau.
- Việc tách dữ liệu do ứng dụng kiểm tra, chưa có thêm lớp chặn trong cơ sở dữ liệu (row-level security).
- Cả máy chủ dùng chung một khoá webhook.
- Chưa có lớp xác thực thứ hai. Chi tiết bậc điện vẫn có thể lệch vài đồng do làm tròn (BUG-13).
- Webhook dùng định dạng riêng. Chưa cổng báo có nào gửi thẳng vào được, và mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
