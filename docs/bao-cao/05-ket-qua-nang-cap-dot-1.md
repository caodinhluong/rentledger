# RentLedger — Kết quả nâng cấp đợt 1

- **Ngày:** 2026-12-28
- **Nền:** `main` tại `c998e21`
- **Phạm vi:** N1-01 đến N1-07 trong [lộ trình](04-danh-gia-va-lo-trinh-nang-cap.md), cùng BUG-08, 14, 15 và phần tải CSV của N1-09. Quyết định thiết kế: ADR-08, 09, 10 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đợt này, lệnh cài đặt trong README không chạy được, người lạ đọc được dữ liệu của bất kỳ phòng nào, và tiền về đúng lúc tất toán cọc có thể làm sổ cái lệch khỏi hoá đơn mà màn hình vẫn báo cân. Cả ba đã được tái hiện bằng cách chạy thật, rồi mới sửa.

## 2. Lỗi đã tái hiện trên bản cũ

| Mã | Kết quả chạy thật |
| :-- | :-- |
| BUG-01 | `docker compose up --build` dừng vì sai tên file JAR |
| SEC-01 | Người lạ tự đăng ký với phòng `P101` thì đọc được tên, số điện thoại, tiền cọc và hoá đơn |
| SEC-02 | Đăng nhập được bằng tài khoản chủ nhà demo ở cấu hình mặc định |
| SEC-04 | Kế toán giả lập một khoản chuyển: hoá đơn thành đã trả, không để lại dấu vết |
| BUG-02 | 40 lần tất toán, mỗi lần có 5 khoản chuyển đến cùng lúc: **31 lần sổ lệch hoá đơn**, tổng 60,9 triệu đồng, trong khi bảng cân đối vẫn báo cân. Thêm 9 lần tất toán lỗi 500 và 54 khoản chuyển bị từ chối |
| BUG-03 | Kỳ `banana` được nhận. `2027-01` và `202701` thành hai hoá đơn cho cùng một tháng |
| BUG-09 | Một phòng có hai hợp đồng đang hiệu lực |

## 3. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Image API không dựng được, CI không phát hiện | `make up` chạy được; CI dựng image rồi chạy E2E trên chính image đó |
| Khoá bí mật có giá trị mặc định công khai | API không khởi động nếu thiếu khoá, khoá quá ngắn hoặc là khoá đã công khai |
| Tài khoản demo và nút giả lập tiền về luôn có | Chỉ có khi `DEMO=true`. Tắt demo thì tài khoản demo cũ trong cơ sở dữ liệu cũng không đăng nhập được |
| Ai cũng đăng ký được, tự chọn phòng | Cần mã mời của chủ nhà, dùng một lần, hết hạn sau 7 ngày |
| Người thuê mới thấy hoá đơn của người cũ cùng phòng | Chỉ thấy hợp đồng của mình |
| Tất toán và tiền về ghi đè nhau | Mọi thao tác khoá theo cùng thứ tự: giao dịch ngân hàng, hợp đồng, hoá đơn |
| Hư hại vượt tiền cọc chỉ là một con số nợ | Thành hoá đơn có mã QR để thu |
| Bảng cân đối không thấy sổ lệch hoá đơn | Có phép đối chiếu riêng, hiện ngay trên đầu trang |
| Cơ sở dữ liệu không có ràng buộc | Từ chối bút toán lệch, từ chối sửa hoặc xoá sổ cái, mỗi phòng một hợp đồng hiệu lực, mỗi tháng một hoá đơn |
| Luôn tính tháng 30 ngày | Số ngày lấy theo lịch |
| Dữ liệu sai gây lỗi 500 | Báo lỗi 400 kèm tên trường. Webhook chỉ trả 4xx khi gửi lại cũng vô ích |

Vì tắt demo thì không còn dữ liệu mẫu, đợt này thêm phần tối thiểu để bắt đầu từ số không: tài khoản chủ nhà đầu tiên lấy từ `.env`, và màn hình tạo toà nhà. Redis đã gỡ vì không có đoạn mã nào dùng.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 14/14, 7/7, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 29/29 |
| Tất toán cùng lúc với 5 khoản chuyển, phí trễ hạn và huỷ hoá đơn | 25 vòng: không khoản nào bị từ chối, sổ khớp hoá đơn ở mọi vòng |
| Cài mới bằng compose rồi chạy E2E trên image | 4/4 hành trình, có mời người thuê mới và tất toán |
| Nâng cấp dữ liệu do bản 2.0 thật tạo ra | Không mất bản ghi nào, đối chiếu bằng 0; khoản hư hại 700.000đ chưa có hoá đơn nay có mã QR |
| Nâng cấp dữ liệu có kỳ `banana` | API dừng, nêu đúng hoá đơn sai, không sửa gì |
| Khởi động thiếu khoá | API dừng trước khi đụng tới cơ sở dữ liệu |
| Test có bắt được lỗi không | Phá 7 chỗ khác nhau, lần nào test cũng hỏng; bản đối chứng đạt |

**Đánh giá độc lập** không tìm thấy đường nào làm mất hoặc nhân đôi tiền. Các điểm đáng kể, đều đã sửa trừ điểm 5:

1. `make test-java-all` dùng chung cơ sở dữ liệu với bản đang chạy, để lại một tài khoản chủ nhà có mật khẩu công khai. Nay test dùng cơ sở dữ liệu riêng.
2. Khoản hư hại vượt cọc của bản 2.0 không có hoá đơn, nên phép đối chiếu sẽ báo lệch mãi. Nay việc nâng cấp tạo hoá đơn cho chúng.
3. Người thuê đã trả phòng không có chỗ nhập mã cho hợp đồng mới.
4. `DEMO=1` bật demo nửa vời. Nay chỉ nhận `true` hoặc `false`.
5. Tiền về sau khi tất toán hiện là "phải trả lại", nhưng chưa có thao tác ghi sổ việc trả. Để lại cho đợt sau.

**CI trên GitHub:** cả 3 job đều đạt ở commit `34de4bd`, trước khi gộp vào `main` (`e2d996f`).

**Chưa kiểm tra:** `make test-java-all` chưa chạy nguyên lệnh (bộ test của nó đã chạy theo cách khác).

## 5. Cần làm khi nâng cấp từ bản 2.0

1. Sao lưu cơ sở dữ liệu, rồi đặt hai khoá trong `.env`. Đổi khoá thì mọi người phải đăng nhập lại.
2. Khởi động bản mới. Nếu dữ liệu cũ vi phạm ràng buộc, API dừng, liệt kê từng bản ghi và không sửa gì. Chủ nhà quyết định bản ghi nào đúng.
3. Xem dòng đối chiếu trên đầu trang. Nếu báo lệch thì nhiều khả năng lỗi BUG-02 đã xảy ra với dữ liệu thật: phải so với sao kê ngân hàng. Bản mới không tự sửa số cũ.
4. Hoá đơn còn nợ của phòng có mã dài hơn 8 ký tự vẫn mang mã cũ không tự khớp được, phải ghép tay.
5. Gửi mã mời cho từng người thuê. Tài khoản cũ vẫn đăng nhập được nhưng chưa gắn hợp đồng nào, vì phòng ngày trước là do họ tự khai.

## 6. Chưa làm

> Các mục về tiền chưa khớp, tiền trả lại, phí trễ hạn, biểu mẫu hợp đồng và sửa toà nhà đã xong ở [đợt 2](06-ket-qua-nang-cap-dot-2.md).

- **Chỉ nên dùng cho một chủ nhà** (SEC-03): kế toán và chủ nhà nào cũng thấy mọi toà nhà.
- Tiền về chưa khớp vẫn chưa vào sổ (BUG-06). Chưa ghi sổ được việc trả lại tiền về sau tất toán. Phí trễ hạn chưa có ngày đến hạn và trần tổng (BUG-07).
- Biểu mẫu tạo hợp đồng vẫn gửi ngầm 2 người ở, số điện thoại mẫu và chỉ số đầu 100 kWh / 10 m³ (BUG-10). Hợp đồng thật phải tạo qua API cho tới khi sửa xong. **Nên làm đầu tiên ở đợt sau.**
- Chưa sửa được thông tin toà nhà sau khi tạo, kể cả số tài khoản nhận tiền.
- Chưa giới hạn số lần đăng nhập sai (SEC-07), chưa thu hồi được phiên (SEC-06), xuất CSV chưa chặn công thức (SEC-08).
- Webhook dùng định dạng riêng. Chưa cổng báo có nào gửi thẳng vào được, và mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
- Ràng buộc sổ cái chặn nhầm lẫn, không chặn người có mật khẩu cơ sở dữ liệu.
