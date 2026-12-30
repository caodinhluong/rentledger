# RentLedger — Kết quả nâng cấp đợt 7

- **Ngày:** 2026-12-30
- **Nền:** `main` tại `595afe6` (bản 2.6.0). Bản mới: 2.7.0
- **Phạm vi:** N2-03 (nối cổng báo có thật). Quyết định thiết kế: ADR-20 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Trước đây RentLedger chỉ nhận tin báo có theo định dạng tự đặt, không ngân hàng hay dịch vụ nào gửi được, nên muốn tự khớp tiền phải viết thêm một phần mềm trung gian. Nay chủ nhà nối thẳng tài khoản SePay của mình: khách chuyển khoản, SePay báo, hoá đơn tự thành đã trả.

**Phần này làm theo tài liệu của SePay và chưa chạy thử với tài khoản SePay thật.** Trước khi dùng, hãy bấm "Test send" ở SePay rồi chuyển thử một khoản nhỏ.

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Chỉ có định dạng riêng | Nhận đúng định dạng và chữ ký HMAC-SHA256 của SePay. Định dạng cũ vẫn dùng được |
| Một khoá chung cho cả máy chủ, chỉ người vận hành giữ | Mỗi chủ nhà có địa chỉ và khoá riêng, tự tạo, tự đổi, tự ngắt ở tab **Building** |
| Không biết cổng báo có còn hoạt động không | Hiện thời điểm nhận tin gần nhất từ SePay |

Cách xử lý từng loại tin:

| Tin từ SePay | Kết quả |
| :-- | :-- |
| Tiền vào đúng tài khoản, có mã hoá đơn | Trả hoá đơn |
| Tiền vào đúng tài khoản, không có mã | Vào hàng đợi chờ ghép, đã có trong sổ cái (TK 2190) |
| Tiền vào tài khoản không thuộc toà nhà nào của chủ nhà này | Vào hàng đợi kèm cảnh báo, chưa vào sổ cái |
| Cùng một giao dịch gửi lại | Chỉ tính một lần |
| Tiền ra, hoặc tin thử có số giao dịch 0 | Nhận nhưng không ghi sổ |

## 3. Hai quyết định đáng chú ý

- **Khoá của chủ nhà chỉ có giá trị với chính họ.** Ai giữ khoá đều có thể ký một tin giả, nên tin đó chỉ trả được hoá đơn của người giữ khoá, kể cả khi ghi số tài khoản hoặc mã hoá đơn của chủ nhà khác.
- **Không từ chối tin cũ hơn 5 phút**, khác với khuyến nghị của SePay. Tài liệu không nói tin gửi lại có được ký lại hay không; nếu không, kiểm tra này sẽ làm mất tiền về trễ. Gửi lại một tin cũ cũng vô hại vì mỗi giao dịch chỉ tính một lần.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 23/23, 25/25, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 93/93 (91 tích hợp, 2 tải đồng thời) |
| E2E trên image dựng lại, cơ sở dữ liệu trống | 8/8 hành trình. Hành trình mới: chủ nhà nối SePay rồi một tin đúng định dạng của SePay trả hết một hoá đơn |
| Nâng cấp dữ liệu do bản 2.6 thật tạo ra | Dữ liệu và phiên đăng nhập giữ nguyên, định dạng cũ vẫn chạy, tin SePay gửi hai lần chỉ tính một lần, đối chiếu sổ cái khớp |
| Test có bắt được lỗi không | Phá 14 chỗ khác nhau, cả 14 đều bị bắt |

Bản đánh giá độc lập tìm ra năm điểm, đều đã sửa:

1. **Nặng:** khoá SePay do người lạ tạo trong lúc chạy demo vẫn dùng được sau khi chủ nhà thật tiếp quản máy chủ, nên người đó có thể làm một hoá đơn thành đã trả mà không có tiền về. Nay kết nối của demo bị xoá khi tiếp quản.
2. Màn hình có thể hiện địa chỉ cũ cạnh khoá mới nếu mất mạng đúng lúc đổi khoá, hoặc đổi ở một tab khác.
3. Lời nhắc nói tin thử không bao giờ ghi sổ. Thực ra chỉ đúng với tin có số giao dịch 0.
4. Hướng dẫn chỉ nói chọn một tài khoản, thiếu trường hợp có nhiều toà nhà.
5. Tên ngân hàng dài hơn 50 ký tự làm khoản tiền bị từ chối.

Điểm 1, 5 có test và được phá thử. Điểm 2 có test cho trường hợp đổi ở tab khác, chưa có test cho trường hợp mất mạng. Chưa có lượt đánh giá thứ hai.

## 5. Cần làm khi nâng cấp từ bản 2.6

Sao lưu cơ sở dữ liệu rồi khởi động bản 2.7. Không ai phải đăng nhập lại, dữ liệu cũ không đổi. Cách nối SePay nằm trong README, mục "Transfers from the bank: SePay".

- Nếu chuyển từ demo sang dùng thật, kết nối SePay tạo trong demo bị xoá, phải tạo lại.
- Máy chủ phải có địa chỉ công khai, nên có HTTPS. SePay không gửi tới địa chỉ nội bộ.
- Nếu đang dùng một cổng khác cho cùng tài khoản thì tắt cổng đó trước, nếu không mỗi khoản tiền bị tính hai lần.

## 6. Chưa làm

- Chưa chạy thử với SePay thật. Tài liệu không nói rõ ba điều: khoá tự nhập được dài bao nhiêu, tin gửi lại có được ký lại không, và `accountNumber` chứa gì khi khách chuyển vào tài khoản ảo.
- SePay chỉ gửi lại trong khoảng nửa giờ. Máy chủ ngừng lâu hơn thì phải vào nhật ký webhook ở SePay để gửi lại bằng tay. RentLedger không tự phát hiện tin bị thiếu.
- Chưa lưu thời điểm giao dịch tại ngân hàng, chỉ có thời điểm tin tới RentLedger.
- Mã QR chưa được quét thử bằng ứng dụng ngân hàng thật. Việc đọc mã hoá đơn khi ngân hàng dính chữ hoặc chèn khoảng trắng (N2-04) vẫn như cũ: không đọc được thì tiền vào hàng đợi.
