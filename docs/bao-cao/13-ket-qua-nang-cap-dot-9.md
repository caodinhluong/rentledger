# RentLedger — Kết quả nâng cấp đợt 9

- **Ngày:** 2026-12-30
- **Nền:** `main` tại `892d831` (bản 2.8.0). Bản mới: 2.9.0
- **Phạm vi:** tiền dư của một khoản chuyển. Quyết định thiết kế: ADR-22 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Khách hay dùng lại mã QR của tháng trước, hoặc chuyển một lần cho hai tháng. Ở bản 2.8, phần dư nằm ở tiền trả trước, còn hoá đơn kia vẫn nợ, có thể quá hạn và bị tính phí dù tiền đã về.

Nay phần dư trả ngay các hoá đơn còn nợ của cùng hợp đồng. Còn thừa nữa mới thành tiền trả trước.

## 2. Những gì đã đổi

| Tình huống | Bản 2.8 | Bản 2.9 |
| :-- | :-- | :-- |
| Dùng lại mã của tháng đã trả | Thành tiền trả trước, tháng mới vẫn nợ | Tháng mới được trả |
| Một khoản đủ cho hai tháng | Một tháng được trả, phần còn lại thành tiền trả trước | Cả hai tháng được trả |
| Nội dung ghi mã của hai khách khác nhau | Phần dư thành tiền trả trước | Như cũ, vì không đoán được phần dư của ai |
| Hoá đơn sai đã được trả bằng tiền trả trước | Không huỷ được | Chủ nhà bấm "Take Credit Back" rồi huỷ |

- **Thứ tự trả:** hoá đơn được ghi mã trong nội dung, rồi tới tháng cũ nhất.
- **Tiền trả trước có từ trước không bị động tới**, vì chủ nhà có thể đã cố ý không dùng.
- **Bỏ khớp gỡ được hết:** mọi hoá đơn mà khoản đó đã trả đều mở lại.
- **Hiển thị:** trang hoá đơn cho biết phần dư đi đâu hoặc từ đâu tới.

## 3. Bằng chứng

Mã chương trình không đổi sau lượt kiểm tra này. Sau đó chỉ thêm một câu kiểm tra vào test có sẵn, và test đó đã chạy lại.

| Kiểm tra | Kết quả |
| :-- | :-- |
| Unit (Java) | 69 đạt |
| Tích hợp và tải đồng thời | 116 đạt (114 + 2; trước 104) |
| Giao diện web | 26 đạt, kiểm tra kiểu đạt |
| Hành trình trình duyệt thật | 8/8 đạt; hành trình SePay có thêm bước dùng lại mã đã trả và gỡ tiền trả trước |
| Nâng cấp từ bản 2.8 thật | Dữ liệu giữ nguyên, khoản cũ vẫn bỏ khớp được, sổ cái vẫn khớp |
| Cố ý làm hỏng mã 17 chỗ | Test bắt được cả 17. Lần đầu sót một chỗ (mã QR giữ số tiền cũ), đã thêm kiểm tra |

Đánh giá độc lập không thấy tiền bị mất hay tính hai lần, và nêu bốn điểm, đều đã sửa:

1. **Nặng:** hoá đơn sai đã được trả bằng tiền dư thì không huỷ được, khi phần tiền trả trước còn lại đã dùng hết. Nay chủ nhà lấy lại được tiền trả trước từ hoá đơn. Cách này cũng gỡ được trường hợp có từ trước, khi tiền trả trước tự trừ lúc phát hành hoá đơn.
2. Khi từ chối bỏ khớp, thông báo ghi sai số tiền.
3. Phần dư bỏ qua các mã khác ghi trong nội dung. Nay hoá đơn được ghi mã trả trước, và nếu nội dung có mã của khách khác thì phần dư chờ người quyết định.
4. Một test chấp nhận cả trường hợp khoản chuyển bị từ chối.

## 4. Cần làm khi nâng cấp từ bản 2.8

Sao lưu rồi khởi động bản 2.9. Cơ sở dữ liệu thêm một bảng `surplus_payments`, dữ liệu cũ giữ nguyên. Tiền trả trước đang có không tự trừ, nếu muốn thì bấm "Apply Credit" ở từng hoá đơn.

## 5. Chưa làm

- Một khoản chuyển không chia được cho hai khách khác nhau.
- Tiền trả trước đã hoàn bằng tiền mặt thì không bỏ khớp khoản gốc được nữa.
- Chưa thử với tài khoản SePay thật, và mã QR chưa được quét bằng ứng dụng ngân hàng thật.
