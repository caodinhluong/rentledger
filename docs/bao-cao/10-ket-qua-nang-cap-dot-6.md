# RentLedger — Kết quả nâng cấp đợt 6

- **Ngày:** 2026-12-29
- **Nền:** `main` tại `88e58ec` (bản 2.5.0). Bản mới: 2.6.0
- **Phạm vi:** N2-02 (biểu giá điện theo thời điểm, thuế, định mức) và BUG-13 (chi tiết bậc điện không cộng ra số trên hoá đơn). Quyết định thiết kế: ADR-19 trong [architecture.md](../architecture.md).

## 1. Tóm tắt

Bản 2.5 tính mọi tháng theo giá điện của tháng 11/2023 và không có thuế. Từ đó đến nay giá đã đổi ba lần, lần gần nhất ngày 01/11/2026 chuyển từ 6 bậc sang 5 bậc. Nay mỗi hoá đơn dùng đúng giá của tháng đó, có dòng thuế riêng, và các dòng cộng lại đúng từng đồng.

Ví dụ 265 kWh của tháng 12/2026: bản cũ thu 578.000 đ, bản mới 655.679 đ (607.110 đ tiền điện và 48.569 đ thuế 8%).

## 2. Những gì đã đổi

| Trước | Sau |
| :-- | :-- |
| Sáu mức giá nằm trong mã, đổi giá phải sửa mã | Giá nằm trong cơ sở dữ liệu theo ngày hiệu lực. Có giá mới thì người vận hành thêm vài dòng bằng lệnh SQL có trong README |
| Không có thuế GTGT | Dòng thuế riêng: 8% đến hết 2026, 10% từ 01/01/2027 |
| Phòng nào cũng được định mức của một hộ | Hợp đồng ghi rõ một trong ba cách: một hộ gia đình; người ở ghép, mỗi người ¼ định mức; hoặc chưa kê khai được số người, tính hết theo giá bậc 101–200 kWh |
| Ở 18 ngày vẫn hưởng đủ định mức cả tháng | Định mức chia theo số ngày ở |
| Tháng có đổi giá không xử lý được | Chia lượng điện và định mức theo số ngày trước và sau khi đổi giá |
| Làm tròn tới 1.000 đ nên lệch vài trăm đồng không giải thích | Không làm tròn. Hoá đơn cũ hiện thêm dòng "Rounding" để người thuê đối chiếu được |

## 3. Nguồn của các con số

| Nội dung | Nguồn đã đọc | Mức chắc chắn |
| :-- | :-- | :-- |
| Giá từ 01/11/2026 (2892/QĐ-BCT) | Toàn văn quyết định trên LuatVietnam, đối chiếu VTV và CafeF | Chắc |
| Giá từ 10/05/2025 (1279/QĐ-BCT) | Bản chép quyết định trên một trang điện mặt trời; sáu mức giá khớp với CafeF | Khá chắc |
| Giá từ 11/10/2024 (2699/QĐ-BCT) và 09/11/2023 (2941/QĐ-BCT) | Phụ lục quyết định trên caselaw.vn và LuatVietnam | Chắc, mỗi quyết định đọc một nguồn |
| Định mức cho người thuê, chia theo ngày | Bản quét có chữ ký của Thông tư 60/2025/TT-BCT, Điều 12 khoản 5, 8, 11 | Chắc |
| Thuế 8% đến hết 2026, rồi 10% | Tin về Nghị quyết 204/2025/QH15 và công văn 21279/BTC-CST | Thời hạn thì chắc. Chỉ một nguồn không chính thức nêu đích danh điện ở mức 8% |

**Nên làm trước khi dùng thật:** so dòng thuế với một hoá đơn tiền điện thật của bạn. Nếu khác, sửa một dòng trong bảng `electricity_vat`.

Thông tư không nói cách làm tròn định mức khi chia theo ngày, cũng không nêu trường hợp trên bốn người. Bản này làm tròn tới kWh gần nhất và tính năm người là 1¼ định mức.

## 4. Bằng chứng

| Kiểm tra | Kết quả |
| :-- | :-- |
| Test đơn vị Java, test web, typecheck | 23/23, 24/24, đạt |
| Tích hợp và tải đồng thời trên PostgreSQL 16 thật | 84/84 (82 tích hợp, 2 tải đồng thời) |
| Các lớp test (trừ phiên đăng nhập) chạy chung một cơ sở dữ liệu, xuôi và ngược thứ tự | Đạt cả hai |
| E2E trên image dựng lại, cơ sở dữ liệu trống | 7/7 hành trình, hai lần. Sau đó chỉ chỉnh khoảng cách trong bảng chi tiết điện, kiểm lại bằng test web và ảnh chụp |
| Nâng cấp dữ liệu do bản 2.0 đến 2.5 thật tạo ra | Ở cả sáu bản, hoá đơn cũ giữ nguyên số tiền, chi tiết và mã QR; hoá đơn mới có thuế; đối chiếu sổ cái khớp |
| Tính lại độc lập | Người đánh giá viết một mô hình khác và so 200.000 hoá đơn ngẫu nhiên: không lệch |
| Test có bắt được lỗi không | Phá 14 chỗ khác nhau, cả 14 đều bị bắt |

Bản đánh giá độc lập không nêu lỗi nặng, chỉ có bốn điểm nhẹ, đều đã sửa:

1. Huỷ rồi lập lại hoá đơn của một tháng cũ có đổi giá thì tính nhầm ngày ở, vì đã có hoá đơn của tháng sau.
2. Gõ nhầm một dòng trong biểu giá năm sau làm hỏng cả việc lập hoá đơn hôm nay.
3. Chưa có test phân biệt thuế của ngày cuối với ngày đầu.
4. Bậc chỉ rộng 1 kWh hiện là "2 - 2 kWh".

Các sửa đổi này có test và được phá thử, trừ điểm 4 chỉ có test. Chưa có lượt đánh giá thứ hai.

## 5. Cần làm khi nâng cấp từ bản 2.5

Sao lưu cơ sở dữ liệu rồi khởi động bản 2.6. Không ai phải đăng nhập lại, hoá đơn đã phát hành không đổi.

- **Hoá đơn mới sẽ cao hơn với cùng số điện.** Nên báo người thuê trước.
- Hợp đồng đang có vẫn tính một hộ. Phòng ở ghép thì vào **Change the lease** chọn **People who share**.
- Tháng trước 12/2023 bị từ chối, vì không có giá trong bảng.

## 6. Chưa làm

- Tổng tiền điện thu của người thuê không được vượt hoá đơn của điện lực (Thông tư 60/2025, Điều 12). Phần mềm không biết hoá đơn đó nên **chưa tự so được**, chủ nhà phải tự đối chiếu.
- Khi ở không trọn tháng, phần mềm chỉ hỏi số ngày chứ không hỏi từ ngày nào. Điều này chỉ ảnh hưởng ở tháng có đổi giá.
- Toà nhà dùng giá điện cố định vẫn tính như cũ, và giao diện chưa có chỗ chọn cách này.
- Mức phí trễ hạn vẫn giống nhau cho mọi toà nhà.
- Webhook vẫn dùng định dạng riêng, chưa cổng báo có nào gửi thẳng vào được. Mã QR chưa được quét thử bằng ứng dụng ngân hàng thật.
