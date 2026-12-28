# 03 — Báo cáo công nghệ RentLedger

> Phân tích tại commit `c998e21`, ngày 2026-12-26. Tiền tố `apps/api/src/main/java/dev/rentledger/` được viết tắt là `…/`.
>
> Quy ước về phiên bản: cột "Khai báo" lấy nguyên văn từ manifest. Cột "Thực tế" là phiên bản đã được phân giải, đọc từ `apps/web/package-lock.json` (frontend) hoặc từ danh sách thư viện đóng trong `apps/api/target/rentledger-api-2.0.0.jar` và classpath ghi trong báo cáo Surefire/Failsafe ngày 23/12 (backend). Báo cáo này không nhận định phiên bản nào là "mới nhất".

## 1. Bảng công nghệ theo tầng

### 1.1 Backend

| Công nghệ | Khai báo | Thực tế | Dùng để làm gì trong dự án | Dùng ở đâu |
|---|---|---|---|---|
| Java | `java.version` 21 (`apps/api/pom.xml:19`) | JAR build bằng JDK 21 (`Build-Jdk-Spec: 21`); lần test cũ chạy trên 21.0.7 | Ngôn ngữ chính. Dùng record, pattern matching cho `instanceof`, record cục bộ, `var`, `HexFormat` | toàn bộ `apps/api/src` |
| Spring Boot | parent 3.4.2 (`pom.xml:6-11`) | 3.4.2 | Khung ứng dụng, cấu hình tự động, đóng gói JAR chạy được | `RentLedgerApplication.java` |
| spring-boot-starter-web | theo parent | Spring MVC 6.2.2, Tomcat nhúng 10.1.34, Jackson 2.18.2 | REST controller, interceptor, CORS | `…/web/`, `…/security/AuthController.java`, `AuthInterceptor.java` |
| spring-boot-starter-data-jpa | theo parent | Spring Data JPA 3.4.2, Hibernate ORM 6.6.5.Final, HikariCP 5.1.0 | Entity, repository, `@Transactional`, khoá bi quan, sinh lược đồ | `…/entity/`, `…/repo/`, `…/service/` |
| spring-boot-starter-validation | theo parent | Hibernate Validator 8.0.2.Final | **Không dùng** (không có annotation ràng buộc nào) | — |
| springdoc-openapi-starter-webmvc-ui | 2.8.4 (`pom.xml:35-39`) | 2.8.4 (Swagger UI 5.18.2) | Sinh `/openapi.json` và giao diện `/docs` | cấu hình ở `application.yml:19-23` |
| PostgreSQL JDBC | theo parent, scope `runtime` | 42.7.5 | Kết nối DB | `application.yml:7-10` |
| JDK `javax.crypto` | — | — | PBKDF2, HMAC-SHA256 cho JWT và chữ ký webhook | `…/security/AuthCrypto.java`, `…/domain/VietQrGenerator.java:103-123` |
| spring-boot-starter-test | theo parent, scope `test` | JUnit Jupiter 5.11.4, AssertJ 3.26.3, spring-boot-test 3.4.2 (Mockito 5.14.2 có trên classpath nhưng không dùng) | Unit test, `@SpringBootTest`, `TestRestTemplate` | `apps/api/src/test` |
| maven-surefire-plugin | theo parent | — | Chạy `**/*Test.java` ở pha `test` (`pom.xml:58-66`) | |
| maven-failsafe-plugin | theo parent | — | Chạy `*IT.java` ở pha `integration-test`/`verify` (`pom.xml:67-78`) | |
| jacoco-maven-plugin | 0.8.12 (`pom.xml:79-97`) | 0.8.12 | Đo độ phủ; báo cáo sinh ở pha `test` | `apps/api/target/site/jacoco/` |

### 1.2 Frontend

| Công nghệ | Khai báo (`apps/web/package.json`) | Thực tế (lockfile) | Dùng để làm gì | Dùng ở đâu |
|---|---|---|---|---|
| Vue | `^3.5.13` | 3.5.48 | Khung giao diện, `<script setup>` + Composition API | `src/App.vue`, `src/components/*.vue` |
| Pinia | `^2.3.0` | 2.3.1 | Một store dạng setup | `src/stores/rentStore.ts` |
| qrcode | `^1.5.4` | 1.5.4 | Vẽ chuỗi VietQR thành ảnh PNG (data URL) | `src/App.vue:3`, `:72-76` |
| lucide-vue-next | `^0.469.0` | 0.469.0 | Biểu tượng | mọi file `.vue` |
| Vite | `^6.0.7` | 6.4.6 | Dev server (proxy `/v1`, `/health`, `/docs` sang 8081), build | `vite.config.ts` |
| @vitejs/plugin-vue | `^5.2.1` | 5.2.4 | Biên dịch SFC | `vite.config.ts`, `vitest.config.ts` |
| Tailwind CSS | `^4.0.0` | 4.3.5 | Toàn bộ kiểu dáng bằng lớp tiện ích | `src/style.css:1` (`@import "tailwindcss"`) |
| @tailwindcss/vite | `^4.0.0` | 4.3.5 | Tích hợp Tailwind v4 vào Vite | `vite.config.ts:3,6` |
| TypeScript | `^5.7.2` | 5.9.3 | Kiểu tĩnh, `strict: true` | `tsconfig.json` |
| vue-tsc | `^2.2.0` | 2.2.12 | Kiểm tra kiểu cho SFC | script `typecheck`, `build` |
| Vitest | `^2.1.9` | 2.1.9 | Chạy test component | `tests/components.test.ts` |
| @vue/test-utils | `^2.6.0` | 2.6.0 | `mount`, `flushPromises` | `tests/components.test.ts` |
| happy-dom | `^15.11.7` | 15.11.7 | DOM giả lập cho Vitest | `vitest.config.ts:7` |
| Playwright (thư viện) | `^1.66.1` | 1.66.1 | Điều khiển Chromium cho E2E | `tests/rentledger.e2e.ts` |
| tsx | `^4.23.16` | 4.23.16 | Chạy file E2E TypeScript như một script Node | script `test:e2e` |
| @types/node, @types/qrcode | `^22.10.2`, `^1.5.5` | 22.20.8, 1.5.6 | Khai báo kiểu | |

### 1.3 Hạ tầng

| Công nghệ | Phiên bản (tag) | Dùng để làm gì | Khai báo ở |
|---|---|---|---|
| PostgreSQL | `postgres:16-alpine` | CSDL duy nhất | `docker-compose.yml:3` |
| Redis | `redis:7-alpine` | **Không được mã nào dùng** | `docker-compose.yml:20` |
| Maven (image build) | `maven:3.9.9-eclipse-temurin-21-alpine` | Build JAR trong Docker; chạy test qua `make` | `apps/api/Dockerfile:1`, `Makefile:16,26` |
| JRE (image chạy) | `eclipse-temurin:21-jre-alpine` | Chạy API | `apps/api/Dockerfile:8` |
| Node (image build) | `node:22-alpine` | Build frontend | `apps/web/Dockerfile:1` |
| nginx | `nginx:1.27-alpine` | Phục vụ file tĩnh, fallback SPA | `apps/web/Dockerfile:10`, `apps/web/nginx.conf` |
| GitHub Actions | `actions/checkout@v4`, `actions/setup-java@v4` (Temurin 21), `actions/setup-node@v4` (Node 22) | CI | `.github/workflows/ci.yml` |

## 2. Đánh giá cách dùng từng công nghệ cốt lõi

### 2.1 Java 21

- **Dùng tốt:** record cho mọi DTO vào/ra và giá trị trả về của tầng domain; lớp tiện ích `final` với constructor riêng tư; tách logic thuần khỏi Spring (`BillingEngine`, phần lớn `VietQrGenerator`).
- **Chưa tận dụng:** trạng thái, vai trò, loại sự kiện, mã tài khoản đều là `String` thay vì `enum`/sealed type. Không có tính năng nào riêng của Java 21 được dùng (không virtual thread, không pattern matching cho `switch`); tôi đã biên dịch thành công `BillingEngine.java` và `VietQrGenerator.java` với `javac --release 17` (chưa thử toàn bộ mã nguồn).
- **Điểm lệch:** `BillingEngine` tuyên bố dùng `BigDecimal`, nhưng tiền điện bậc thang được làm tròn bằng `Math.round(elecTotal / 1000.0)` trên `double` (`…/domain/BillingEngine.java:109`). Với độ lớn tiền điện thực tế, phép chia này vẫn cho kết quả đúng, nhưng không nhất quán với hai hàm còn lại.

### 2.2 Spring Boot / Spring MVC

- **Dùng tốt:** tiêm phụ thuộc qua constructor ở mọi lớp; `open-in-view: false`; chữ ký webhook tính trên `@RequestBody String` thô trước khi parse.
- **Chưa idiomatic:**
  - Ánh xạ ngoại lệ sang HTTP bằng khối `try/catch` lặp lại ở 10 hàm của `RentLedgerController` (và 3 hàm của `AuthController`) thay cho một `@RestControllerAdvice`.
  - Controller truy cập repository trực tiếp và chứa logic tính KPI, với hai khối gần như giống hệt cho TENANT và nhân sự (`…/web/RentLedgerController.java:110-134` và `:144-168`).
  - Lớp tên `CorsConfig` kiêm luôn việc đăng ký interceptor xác thực.
  - `AuthController` chứa cả endpoint audit log.
  - Không dùng Spring Security; tự viết interceptor theo mô hình mặc định mở.
  - Không dùng Bean Validation dù đã khai báo starter.
  - Không có Actuator, không có logger.
- **Lựa chọn thay thế:** Spring Security với resource server JWT (hoặc ít nhất giữ interceptor nhưng đảo thành mặc định đóng); `@ControllerAdvice` + `ProblemDetail`; Actuator cho health/metrics.

### 2.3 Spring Data JPA / Hibernate

- **Dùng tốt:** `@Lock(PESSIMISTIC_WRITE)` trên truy vấn tường minh; câu native có tham số cho advisory lock; phương thức dẫn xuất rõ nghĩa.
- **Chưa tốt:**
  - `ddl-auto: update` làm cơ chế quản lý lược đồ duy nhất.
  - Quan hệ giữa các entity là UUID trần, không `@ManyToOne` (trừ `JournalLine.entry`), nên không có khoá ngoại.
  - `JournalEntry.lines` là `EAGER`: truy vấn danh sách bút toán sẽ phát sinh thêm một truy vấn cho mỗi bút toán (N+1). Chưa đo bằng log SQL.
  - Không có `@Version`.
  - `invoiceRepo.save(...)`/`leaseRepo.save(...)` trên entity đang được quản lý là thừa (vô hại).
  - Thời điểm tạo gán bằng `Instant.now()` trong khởi tạo trường, không dùng `@CreationTimestamp` hay đồng hồ tiêm vào, nên khó kiểm thử theo thời gian.
- **Lựa chọn thay thế:** Flyway hoặc Liquibase cho lược đồ; jOOQ hoặc truy vấn tổng hợp `SUM … GROUP BY account_code` cho bảng cân đối thử thay vì tải toàn bộ dòng vào bộ nhớ.

### 2.4 PostgreSQL

- **Dùng:** `pg_advisory_xact_lock`, `hashtext`, `SELECT … FOR UPDATE`, chỉ mục unique.
- **Không dùng:** ràng buộc CHECK, khoá ngoại, chỉ mục unique có điều kiện, trigger, RLS, kiểu `jsonb` (chi tiết bậc điện lưu dạng `text`), kiểu enum. Đây là khoảng trống lớn nhất về công nghệ: một hệ thống sổ cái đang không dùng năng lực bảo toàn dữ liệu của chính CSDL.

### 2.5 Vue 3 + Pinia

- **Dùng tốt:** `<script setup lang="ts">`, `defineProps`/`defineEmits` có kiểu, `computed` cho dữ liệu dẫn xuất, store dạng setup, `data-testid` phục vụ kiểm thử.
- **Chưa tốt:** `App.vue` 811 dòng ôm ba tab; không có router nên không có URL cho từng màn hình; kiểu dữ liệu API viết tay (dễ lệch với backend); mọi thao tác tải lại toàn bộ overview; component con gọi thẳng `api.*` rồi phát sự kiện để cha tải lại, thay vì đi qua action của store.
- **Lựa chọn thay thế:** vue-router; sinh client từ `/openapi.json`; TanStack Query (Vue Query) để quản lý cache và trạng thái tải.

### 2.6 Tailwind CSS v4

Dùng đúng cách của v4 (plugin Vite, `@import "tailwindcss"`, không có file cấu hình). Màu nền được viết lặp lại dưới dạng giá trị tuỳ ý `bg-[#070b13]` ở nhiều nơi thay vì khai báo token.

### 2.7 Tự cài đặt mật mã

| Thành phần | Nhận xét |
|---|---|
| PBKDF2 | Đúng thuật toán, salt ngẫu nhiên, so sánh hằng thời gian. 65.536 vòng thấp hơn đáng kể so với khuyến nghị hiện hành cho PBKDF2-HMAC-SHA256 mà tôi biết (cần đối chiếu tài liệu OWASP). Định dạng lưu không chứa số vòng |
| JWT HS256 | Ký và kiểm đúng; không đọc `alg` từ header nên an toàn trước tấn công đổi thuật toán. Thiếu `iss`, `aud`, `jti`; cùng một secret cho cả access và refresh |
| HMAC webhook | Đúng; so sánh hằng thời gian trên chuỗi hex |
| CRC-16/CCITT-FALSE | Đúng, khớp vector chuẩn `29B1` |

Lựa chọn thay thế hợp lý: Spring Security Crypto (`Argon2PasswordEncoder` hoặc `Pbkdf2PasswordEncoder`), Nimbus JOSE + JWT.

## 3. Dependency thừa và tuyên bố không có trong mã

| Hạng mục | Tình trạng | Dẫn chứng |
|---|---|---|
| `spring-boot-starter-validation` | Khai báo, không dùng | `apps/api/pom.xml:31-34`; tìm `@Valid`, `jakarta.validation`, `@NotNull`, `@NotBlank`, `@Min` trong `apps/api/src` không có kết quả |
| Redis 7 | README liệt kê trong Tech Stack; có container; API khai báo phụ thuộc và nhận biến `SPRING_DATA_REDIS_HOST/PORT`. `pom.xml` không có thư viện Redis nào và JAR đã build không chứa client Redis | `README.md:100`, `docker-compose.yml:19-28`, `:38-39`, `:45-46` |
| Mockito | Có trên classpath test qua starter, không được dùng | không có `import org.mockito` trong `apps/api/src/test` |
| `wget` trong image API | Cài nhưng không có healthcheck nào gọi | `apps/api/Dockerfile:10` |
| "Canvas VietQR rendering" | Giao diện dùng thẻ `<img>` với data URL, không có phần tử `<canvas>` trong template | `README.md:19`, `apps/web/src/App.vue:498` |
| "Exact `BigDecimal` math across all 6 EVN brackets" | Bậc thang tính bằng `long`, làm tròn bằng `double` | `README.md:18`, `…/domain/BillingEngine.java:52,109` |
| "Zero-dependency JDK 21 cryptography" | Không dùng thư viện JWT, nhưng payload được (de)serialize bằng Jackson | `…/security/AuthCrypto.java:24,107,129` |
| Biến `DATABASE_URL`, `REDIS_HOST`, `AUTO_SEED` | Có trong `.env.example`, không file nào đọc | `.env.example:6,10,18` |
| `POST /v1/webhooks/simulate` | Có trong mã, không có trong bảng API của README | `…/web/RentLedgerController.java:345-354` |

## 4. Chiến lược kiểm thử

### 4.1 Các tầng test và số lượng thực đếm

| Tầng | File | Số test | Cần gì để chạy |
|---|---|---|---|
| Unit Java | `domain/BillingEngineTest.java` | 4 | chỉ JDK + Maven |
| | `domain/VietQrGeneratorTest.java` | 3 | |
| | `domain/LedgerInvariantTest.java` | 2 | |
| | `security/AuthCryptoTest.java` | 3 | |
| Integration Java | `RentLedgerIntegrationIT.java` | 2 | PostgreSQL thật đang chạy + auto-seed bật |
| Stress Java | `RentLedgerStressIT.java` | 2 | như trên |
| Component Vue | `apps/web/tests/components.test.ts` | 3 | Node |
| E2E | `apps/web/tests/rentledger.e2e.ts` | 1 script, 3 chặng tuần tự | full stack + Chromium |
| **Tổng** | | **12 unit + 4 IT + 3 component + 1 script E2E** | |

Con số 12 / 2 / 2 / 3 / 3 trong README khớp với mã.

### 4.2 Kết quả chạy

| Lệnh | Ai chạy | Kết quả |
|---|---|---|
| `npm test` trong `apps/web` | **Tôi chạy, 2026-12-26** | 1 file, **3/3 đạt**, 11,5 giây |
| `npm run typecheck` | **Tôi chạy** | Thoát mã 0, không lỗi |
| `npx vite build --outDir <thư mục tạm>` | **Tôi chạy** (đổi thư mục xuất để không ghi đè `apps/web/dist`) | Thành công: 1.634 module, JS 162,99 kB (gzip 54,90 kB), CSS 29,70 kB |
| Harness tự viết trên bản sao `BillingEngine.java`, `VietQrGenerator.java` (JDK 17, ngoài thư mục dự án) | **Tôi chạy** | **23/23 phép so khớp đạt**: toàn bộ assertion của `BillingEngineTest`, các assertion về CRC/trích mã/HMAC của `VietQrGeneratorTest`, vector CRC chuẩn |
| `mvn test`, `mvn verify` | **Không chạy được** | Máy không có `mvn`; chỉ có JDK 17 trong khi dự án yêu cầu 21; thư viện Spring Boot 3.4.2 không có trong `~/.m2`; Makefile chạy Maven qua Docker, mà nhiệm vụ không cho dùng Docker |
| `npm run test:e2e` | **Không chạy** | Cần API + DB đang chạy |
| `docker compose up --build` | **Không chạy** | Không được dùng Docker |

Kết quả cũ còn lưu trong `apps/api/target/` (do chủ repo chạy ngày 2026-12-23 trong container, JDK 21.0.7): Surefire 12 test, 0 lỗi; Failsafe 4 test, 0 lỗi; `RentLedgerStressIT` 0,947 giây. Các số này khớp với README nhưng tôi không tái lập được.

### 4.3 Độ phủ

Đọc từ `apps/api/target/site/jacoco/jacoco.csv` (báo cáo ngày 23/12):

| Package | Instruction | Nhánh | Dòng |
|---|---|---|---|
| `dev.rentledger.domain` | 731 / 746 = **98,0%** | 42 / 58 | 117 / 120 |
| `dev.rentledger.security` | 285 / 968 = 29,4% | 18 / 80 | 48 / 173 |
| `dev.rentledger.entity` | 102 / 770 = 13,2% | 0 / 2 | 31 / 233 |
| `dev.rentledger.service` | 45 / 2.775 = **1,6%** | 3 / 198 | 6 / 517 |
| `dev.rentledger.web` | 0 / 856 = **0%** | 0 / 28 | 0 / 164 |
| **Toàn bộ** | 1.163 / 6.123 = **19,0%** | | |

Con số 98,0% (731/746) trong README là đúng nhưng chỉ cho package `domain`. Báo cáo JaCoCo được sinh ở pha `test` (`pom.xml:89-95`), tức trước khi integration test chạy, nên độ phủ do 4 IT mang lại cho `service` và `web` không được đo ở đâu cả. Frontend không cấu hình đo độ phủ.

### 4.4 Cái gì được phủ, cái gì không

**Được phủ có ý nghĩa:**

- Số học hoá đơn (bậc điện, tính theo ngày, phí trễ hạn) với giá trị cụ thể.
- Cấu trúc và CRC của VietQR; trích mã tham chiếu trong trường hợp thuận lợi.
- Ký/kiểm JWT, hết hạn, sai secret; thứ tự vai trò.
- Một vòng đời đầy đủ qua HTTP trên DB thật: tạo hợp đồng → hoá đơn → trùng kỳ 409 → HMAC sai 401 → trả thừa → tự cấn trừ → chưa khớp → ghép tay → ghép lần hai 409 → phí trễ hạn → huỷ → tất toán → bảng cân đối thử → CSV.
- Hai kịch bản tương tranh của webhook.

**Không được phủ:**

| Khoảng trống | Vì sao đáng lo |
|---|---|
| Giá trị từng tài khoản sau mỗi nghiệp vụ | Mọi kiểm tra sổ cái chỉ là "tổng Nợ = tổng Có", điều luôn đúng theo cấu trúc. Ghi nhầm tài khoản (ví dụ doanh thu vào 2100) vẫn qua test |
| Đối chiếu sổ cái với số dư hoá đơn/hợp đồng | Không phát hiện được kẽ hở mất cập nhật |
| Tất toán cọc khi thiếu pool; tất toán đồng thời với webhook | Nhánh ghi Nợ 1200 cho hư hại thiếu chưa từng chạy trong test |
| `batch-bill`, `apply-credit` thủ công, `refresh`, `register` | Bốn endpoint không có test nào gọi |
| Đăng ký với `unitCode` của người khác | Lỗ hổng SEC-01 không bị test nào chạm tới |
| Đầu vào xấu: thiếu `billingPeriod`, chỉ số lùi, mã phòng dài, nội dung dài | Không có test âm bản cho kiểm tra đầu vào |
| Mã tham chiếu dính liền chữ khác, có khoảng trắng chen giữa | Chỉ có một mẫu nội dung thuận lợi |
| Giá điện cố định qua luồng HTTP; `daysInMonth` khác 30 | |
| Logic store Pinia, `App.vue` | Test component chỉ mount ba component con |

**Vấn đề về thiết kế test:**

- IT và stress test dùng chung DB với môi trường dev và phụ thuộc dữ liệu seed (`buildings.get(0)`); mỗi lần chạy để lại hợp đồng `S101`, `S202`, `P9xx` mới. Không dùng Testcontainers, không dọn dẹp.
- E2E giả định DB vừa seed: đòi người thuê P302 thấy đúng 1 hoá đơn (`apps/web/tests/rentledger.e2e.ts:53-54`) và lập hoá đơn kỳ `2027-01` cho hợp đồng đầu tiên (`:70-71`); chạy lần hai trên cùng DB sẽ gặp 409.
- E2E là một script `tsx` dùng `node:assert`, không phải Playwright Test: không có báo cáo, không thử lại, không ảnh chụp khi lỗi.
- Test component thứ ba chỉ kiểm tra phép tính xem trước ở phía trình duyệt, không gọi API.

## 5. Build và CI/CD

### 5.1 Chạy cục bộ

| Mục tiêu | Lệnh | Ghi chú |
|---|---|---|
| Toàn bộ stack | `cp .env.example .env && docker compose up --build` | Theo đọc mã, hỏng ở bước build image API (BUG-01) |
| Hạ tầng | `make infra-up` | Khởi động cả Redis dù không dùng |
| Unit test Java | `make test-java` | Chạy Maven trong container với quyền root, nên `apps/api/target/` thuộc sở hữu root (đúng như hiện trạng trên máy) |
| Unit + IT + stress | `make test-java-all` | Cần Postgres ở cổng 5436 |
| Test frontend | `make test-web` | |
| Build frontend | `make build-web` | |
| E2E | `make test-e2e` | Người dùng phải tự chạy API và web trước; Makefile không làm việc đó |
| Dev frontend | `npm run dev` trong `apps/web` | Vite proxy sang `localhost:8081` |

Không có Maven Wrapper (`mvnw`); `.gitignore` còn bỏ qua thư mục `.mvn/`. Muốn chạy API ngoài Docker phải tự cài Maven và JDK 21.

### 5.2 Workflow `.github/workflows/ci.yml`

Kích hoạt khi push lên `main` và mọi pull request.

**Job 1 — `api-java21-unit-integration-stress`** (`:9-33`)

| Bước | Nội dung | Nhận xét |
|---|---|---|
| 1 | checkout, cài Temurin 21 với cache Maven | |
| 2 | `docker compose up -d --wait postgres` | Chỉ bật Postgres, đúng |
| 3 | `mvn -B verify` với biến DB và secret riêng cho CI | Chạy 12 unit + 4 IT; sinh JaCoCo nhưng không lưu artifact, không đặt ngưỡng |
| 4 | `docker compose down -v` (luôn chạy) | |

**Job 2 — `web-vue3-component-build`** (`:35-49`)

| Bước | Nội dung | Nhận xét |
|---|---|---|
| 1 | checkout, Node 22 | Không bật cache npm |
| 2 | `PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 npm install` | Dùng `npm install` thay vì `npm ci`, không bảo đảm đúng lockfile |
| 3 | `npm test`, `npm run typecheck`, `npm run build` | `build` chạy lại `vue-tsc` lần hai |

**Job 3 — `fullstack-e2e-chromium`** (`:51-101`), chạy sau khi hai job trên đạt

| Bước | Nội dung | Nhận xét |
|---|---|---|
| 1 | Đóng gói JAR (`-DskipTests`), build web, cài Chromium | |
| 2 | Bật Postgres | DB mới nên E2E chạy được |
| 3 | Chạy `java -jar apps/api/target/rentledger-api-2.0.0.jar` ở nền, chờ `/health` tối đa 20 giây; chạy `npm run preview`; chạy E2E | Dùng đúng tên JAR `2.0.0`; vòng chờ không báo lỗi nếu API không lên, việc phát hiện dồn về hàm `waitForHttp` 30 giây trong script E2E. Log API ghi vào `/tmp` nhưng không được tải lên khi thất bại |
| 4 | Tắt hạ tầng | |

**Thiếu trong CI:** build Docker image (vì thế BUG-01 lọt), lint/format (dự án không cấu hình ESLint, Prettier, Checkstyle hay Spotless), quét phụ thuộc, lưu báo cáo test/độ phủ, bất kỳ bước triển khai nào. Không có CD.

Tôi không kiểm tra được CI đã từng chạy trên GitHub hay chưa (không truy cập mạng).

## 6. Cấu hình và biến môi trường

| Biến trong `.env.example` | Giá trị mẫu | Được đọc ở đâu | Tác dụng |
|---|---|---|---|
| `POSTGRES_USER` | `rentledger` | `docker-compose.yml:6,14,43` | Tài khoản DB |
| `POSTGRES_PASSWORD` | `rentledger_dev` | `:7,44` | Mật khẩu DB |
| `POSTGRES_DB` | `rentledger` | `:8,14,42` | Tên DB |
| `POSTGRES_PORT` | `5436` | `:10` | Cổng Postgres phía máy chủ |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5436/rentledger` | **không đâu cả** | — |
| `REDIS_PORT` | `6382` | `:23` | Cổng Redis phía máy chủ |
| `REDIS_HOST` | `localhost` | **không đâu cả** | — |
| `API_PORT` | `8081` | `:51` | Cổng API phía máy chủ |
| `WEB_PORT` | `5174` | `:63` | Cổng web phía máy chủ |
| `VITE_API_URL` | `http://localhost:8081` | `:58` → build arg → `apps/web/src/api.ts:1` | Địa chỉ API nướng vào bundle |
| `WEBHOOK_HMAC_SECRET` | `rentledger-dev-webhook-secret` | `:47` → `RENTLEDGER_WEBHOOK_SECRET` | Khoá ký webhook |
| `JWT_SECRET` | `rentledger-dev-jwt-secret-change-me` | `:48` → `RENTLEDGER_JWT_SECRET` | Khoá ký JWT |
| `AUTO_SEED` | `true` | **không đâu cả** (compose ghi cứng `"true"` ở `:49`) | — |

Biến mà ứng dụng Spring thực sự đọc (`apps/api/src/main/resources/application.yml`):

| Biến | Mặc định trong mã | Dòng |
|---|---|---|
| `SERVER_PORT` | 8081 | 2 |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5436/rentledger` | 8 |
| `SPRING_DATASOURCE_USERNAME` / `PASSWORD` | `rentledger` / `rentledger_dev` | 9-10 |
| `RENTLEDGER_WEBHOOK_SECRET` | `rentledger-dev-webhook-secret` | 26 |
| `RENTLEDGER_JWT_SECRET` | `rentledger-dev-jwt-secret-change-me` | 27 |
| `RENTLEDGER_AUTO_SEED` | `true` | 28 |

Biến của E2E: `E2E_API_URL`, `E2E_WEB_URL`, `CHROMIUM_EXECUTABLE_PATH` (`apps/web/tests/rentledger.e2e.ts:5-17`).

Hằng số nghiệp vụ nằm trong mã, không cấu hình được: biểu giá điện, mức và sàn phí trễ hạn, thời hạn token, số vòng PBKDF2, mật khẩu demo.

## 7. Sai lệch phiên bản trong chính dự án

| Nơi | Giá trị |
|---|---|
| `apps/api/pom.xml:15` | 2.0.0 |
| `apps/api/Dockerfile:11` | tìm JAR 1.0.0 |
| `apps/web/package.json:3` | 1.0.0 |
| `…/web/RentLedgerController.java:77` (`/health`) | chuỗi `"2.0.0"` ghi cứng |
| `apps/web/src/App.vue:217`, `AuthGate.vue:86` | nhãn `v2.0` ghi cứng |
