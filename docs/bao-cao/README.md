# RentLedger — Tóm tắt điều hành

> **Cập nhật 2026-12-28:** đợt 1 và đợt 2 đã xong, xem [05](05-ket-qua-nang-cap-dot-1.md) và [06](06-ket-qua-nang-cap-dot-2.md). Phần dưới mô tả dự án **trước** khi nâng cấp.

- **Ngày phân tích:** 2026-12-26
- **Commit đã phân tích:** `c998e21` (nhánh hiện tại, 2 commit trong lịch sử)
- **Phạm vi:** toàn bộ file được git theo dõi (trừ `package-lock.json`), khoảng 6.500 dòng: 32 file Java nguồn (2.838 dòng), 6 file test Java (765 dòng), frontend Vue (1.921 dòng), test frontend (316 dòng), hạ tầng và tài liệu.

## Dự án giải bài toán gì, cho ai

RentLedger là hệ thống tính tiền thuê và đối soát thanh toán cho nhà trọ/chung cư mini tại Việt Nam. Chủ nhà hoặc kế toán nhập chỉ số điện nước hằng tháng; hệ thống tính hoá đơn (tiền phòng theo ngày ở, điện bậc thang 6 bậc, nước, phí dịch vụ theo đầu người), sinh mã VietQR chứa đúng số tiền và mã tham chiếu `RL…`, nhận webhook báo có từ ngân hàng để tự gạch nợ, và ghi mọi biến động tiền vào sổ cái kép 7 tài khoản. Người thuê có cổng xem hoá đơn và mã QR của phòng mình.

Về bản chất đây là **bản demo một toà nhà, một tổ chức**: không có API tạo toà nhà, tạo tài khoản kế toán/chủ nhà, hay sửa hợp đồng; dữ liệu khởi tạo đến từ `DemoSeeder`.

## Trạng thái thực tế (đã kiểm chứng được gì)

| Hạng mục | Kết quả |
|---|---|
| `npm test` (Vitest, 3 test component) | **Đã chạy thật: 3/3 đạt** |
| `npm run typecheck` (`vue-tsc --noEmit`) | **Đã chạy thật: không lỗi** |
| `vite build` (xuất ra thư mục tạm ngoài dự án) | **Đã chạy thật: build thành công** (JS 162,99 kB) |
| Logic thuần `BillingEngine`, `VietQrGenerator` | **Đã biên dịch lại bằng JDK 17 và chạy harness riêng: 23/23 phép so khớp đạt** (gồm toàn bộ assertion của 2 file unit test tương ứng và vector chuẩn CRC `123456789 → 29B1`) |
| `mvn test` / `mvn verify` (12 unit + 4 integration/stress) | **Không chạy được:** máy không có Maven, chỉ có JDK 17 (dự án yêu cầu 21), không được dùng Docker. Báo cáo cũ ngày 23/12 trong `apps/api/target/` ghi 12/12 và 4/4 đạt, nhưng đó không phải lần chạy của tôi |
| `docker compose up --build` | **Không chạy.** Đọc mã cho thấy bước build image API sẽ hỏng (xem BUG-01) |
| E2E Playwright | **Không chạy** (cần full stack) |

## 5 điểm mạnh thật

1. **Bút toán luôn cân về mặt đại số.** Cả 7 loại bút toán đều đi qua `LedgerService.postBalanced` (`service/LedgerService.java:34-47`); tôi đã kiểm tra tay từng công thức, không có nhánh nào lệch Nợ/Có.
2. **Idempotency webhook làm đúng hai lớp.** `pg_advisory_xact_lock` theo `externalTxId` + chỉ mục unique + khoá hàng `SELECT … FOR UPDATE` trên hoá đơn (`service/ReconciliationService.java:80-113`), có stress test 20 luồng trùng và 12 luồng trả góp.
3. **VietQR sinh đúng cấu trúc EMVCo/NAPAS.** TLV lồng tag 38, CRC-16/CCITT-FALSE khớp vector chuẩn (`domain/VietQrGenerator.java:24-85`).
4. **Tiền tệ dùng `long` VND xuyên suốt** (cột `bigint`), không có `double`/`float` trong số dư; làm tròn 1.000 đồng có quy tắc rõ.
5. **Huỷ hoá đơn bằng bút toán đảo**, không xoá dữ liệu, có hoàn chỉ số công tơ (`service/BillingService.java:339-384`).

## 5 vấn đề lớn nhất

1. **SEC-01 — Ai cũng đăng ký được tài khoản TENANT với `unitCode` tuỳ chọn** (mặc định `P302`) và đọc hoá đơn, số điện thoại của phòng đó (`security/AuthService.java:79`). Tuyên bố "cô lập người thuê" bị vô hiệu.
2. **BUG-01 — Quickstart Docker hỏng:** `apps/api/Dockerfile:11` copy `rentledger-api-1.0.0.jar` trong khi `pom.xml:15` đặt version `2.0.0`. CI không build image nên không bắt được.
3. **SEC-02 — Secret mặc định và tài khoản demo luôn được tạo:** JWT/HMAC secret có giá trị dự phòng công khai, `auto-seed` mặc định `true`, tài khoản `landlord@rentledger.dev / rentledger123` có ở mọi bản triển khai (`application.yml:26-28`, `docker-compose.yml:49`).
4. **SEC-03 — Không có cô lập giữa các chủ nhà.** `Building` không có chủ sở hữu, `AppUser` không gắn toà nhà; hàng đợi webhook và audit log là toàn cục.
5. **BUG-02 — Tất toán cọc không khoá hoá đơn** và khoá ngược thứ tự so với webhook, dẫn tới mất cập nhật hoặc deadlock khi tiền về đúng lúc trả phòng (`service/LeaseService.java:127-153`). Bất biến sổ cái chỉ được ép ở tầng Java, DB không có ràng buộc nào.

## Mục lục

| File | Nội dung |
|---|---|
| [01-nghiep-vu.md](01-nghiep-vu.md) | Bài toán, vai trò và ma trận quyền, mô hình miền, quy trình, máy trạng thái, 31 quy tắc nghiệp vụ, công thức kèm ví dụ tính tay, phần nghiệp vụ còn thiếu |
| [02-kien-truc.md](02-kien-truc.md) | Sơ đồ thành phần, mô hình dữ liệu vật lý 8 bảng, danh mục 22 endpoint, luồng kỹ thuật, phân tích tương tranh, bảo mật, frontend, triển khai |
| [03-cong-nghe.md](03-cong-nghe.md) | Bảng công nghệ kèm phiên bản, đánh giá cách dùng, dependency thừa, chiến lược kiểm thử và kết quả chạy, CI/CD, biến môi trường |
| [04-danh-gia-va-lo-trinh-nang-cap.md](04-danh-gia-va-lo-trinh-nang-cap.md) | Đối chiếu README ↔ mã, danh sách lỗi và rủi ro có mã số, nợ kỹ thuật, lộ trình 3 đợt, top 5 việc làm trước |
| [05-ket-qua-nang-cap-dot-1.md](05-ket-qua-nang-cap-dot-1.md) | Kết quả đợt 1: cài đặt, mã mời, ràng buộc sổ cái, tất toán cọc, kiểm tra dữ liệu nhập; bằng chứng và phần chưa làm |
| [06-ket-qua-nang-cap-dot-2.md](06-ket-qua-nang-cap-dot-2.md) | Kết quả đợt 2: biểu mẫu hợp đồng, tiền chưa khớp và tiền trả lại, hạn trả và phí trễ hạn, sửa toà nhà |
| [07-ket-qua-nang-cap-dot-3.md](07-ket-qua-nang-cap-dot-3.md) | Kết quả đợt 3: phiên đăng nhập thu hồi được, giới hạn đăng nhập sai, đóng tài khoản, gỡ khoản tiền ghép nhầm |
| [08-ket-qua-nang-cap-dot-4.md](08-ket-qua-nang-cap-dot-4.md) | Kết quả đợt 4: đặt lại mật khẩu khi quên, sửa hợp đồng sau khi tạo |
| [09-ket-qua-nang-cap-dot-5.md](09-ket-qua-nang-cap-dot-5.md) | Kết quả đợt 5: nhiều chủ nhà trên một máy chủ, dữ liệu và tiền tách riêng |
| [10-ket-qua-nang-cap-dot-6.md](10-ket-qua-nang-cap-dot-6.md) | Kết quả đợt 6: giá điện đúng theo từng tháng, thuế GTGT, định mức theo hộ, số người và số ngày ở |
| [11-ket-qua-nang-cap-dot-7.md](11-ket-qua-nang-cap-dot-7.md) | Kết quả đợt 7: nhận tiền tự động qua SePay, mỗi chủ nhà một kết nối riêng |
| [12-ket-qua-nang-cap-dot-8.md](12-ket-qua-nang-cap-dot-8.md) | Kết quả đợt 8: đọc đúng mã hoá đơn trong nội dung chuyển khoản, gợi ý người trả tiền trong hàng đợi |
| [13-ket-qua-nang-cap-dot-9.md](13-ket-qua-nang-cap-dot-9.md) | Kết quả đợt 9: tiền dư của một khoản chuyển tự trả hoá đơn còn nợ của cùng khách |
