# 02 — Báo cáo kiến trúc RentLedger

> Phân tích tại commit `c998e21`, ngày 2026-12-26. Tiền tố `apps/api/src/main/java/dev/rentledger/` được viết tắt là `…/`.

## 1. Sơ đồ ngữ cảnh

```mermaid
flowchart LR
    LL["Chủ nhà / Kế toán"] -->|"trình duyệt"| WEB["SPA Vue 3 (nginx, cổng 5174)"]
    TN["Người thuê"] -->|"trình duyệt"| WEB
    TN -->|"quét VietQR bằng app ngân hàng"| BANK["Ngân hàng / cổng báo có"]
    WEB -->|"REST JSON + JWT Bearer"| API["API Spring Boot (cổng 8081)"]
    BANK -->|"POST /v1/webhooks/bank + HMAC"| API
    API -->|"JDBC"| PG[("PostgreSQL 16")]
    REDIS[("Redis 7")]
    API -.->|"khai báo phụ thuộc trong compose, mã không dùng"| REDIS
```

Hệ thống không gọi ra dịch vụ ngoài nào. Tích hợp duy nhất là chiều vào: webhook báo có. Mã QR được sinh tại backend (chuỗi) và vẽ tại trình duyệt (thư viện `qrcode`), không gọi API tạo ảnh bên thứ ba.

## 2. Sơ đồ thành phần

```mermaid
flowchart TB
    subgraph WEBAPP["apps/web"]
        APPVUE["App.vue (5 tab)"]
        COMP["AuthGate / ReconciliationQueue / LeasesDepositView"]
        STORE["Pinia: rentStore"]
        APITS["api.ts (fetch + refresh token)"]
        APPVUE --> COMP
        APPVUE --> STORE
        COMP --> APITS
        STORE --> APITS
    end
    subgraph APIAPP["apps/api"]
        INT["AuthInterceptor + @RequireRole"]
        CTRL["RentLedgerController / AuthController"]
        SVC["BillingService / LeaseService / ReconciliationService / LedgerService / AuthService"]
        DOM["domain: BillingEngine / VietQrGenerator / CsvExportEngine"]
        REPO["7 Spring Data repository"]
        SEED["DemoSeeder (ApplicationRunner)"]
        INT --> CTRL
        CTRL --> SVC
        CTRL --> REPO
        SVC --> DOM
        SVC --> REPO
        SEED --> SVC
    end
    APITS -->|"HTTP"| INT
    REPO --> DB[("PostgreSQL")]
```

Điểm đáng chú ý: `RentLedgerController` gọi thẳng repository (mũi tên `CTRL --> REPO`) để dựng trang overview và tính KPI (`…/web/RentLedgerController.java:100-168`), bỏ qua tầng service.

## 3. Cấu trúc thư mục

```
rentledger/
├── .env.example                 # 13 biến; 3 biến không được đọc ở đâu (mục 10.2)
├── .github/workflows/ci.yml     # 3 job: Java verify, web test+build, E2E
├── Makefile                     # chạy Maven qua docker run (không có mvnw)
├── docker-compose.yml           # postgres, redis, api, web
├── docs/architecture.md         # ADR-01 … ADR-07
└── apps/
    ├── api/
    │   ├── Dockerfile           # multi-stage; tên JAR sai phiên bản (BUG-01)
    │   ├── pom.xml              # Spring Boot 3.4.2, Java 21
    │   └── src/
    │       ├── main/resources/application.yml
    │       ├── main/java/dev/rentledger/
    │       │   ├── RentLedgerApplication.java
    │       │   ├── domain/      # logic thuần, không phụ thuộc Spring (trừ CsvExportEngine dùng kiểu của entity/service)
    │       │   ├── entity/      # 8 entity JPA
    │       │   ├── repo/        # 7 interface JpaRepository
    │       │   ├── security/    # JWT, PBKDF2, interceptor, AuthController, AuthService
    │       │   ├── service/     # nghiệp vụ có transaction + DemoSeeder
    │       │   └── web/         # RentLedgerController, CorsConfig
    │       └── test/java/dev/rentledger/
    │           ├── domain/, security/          # 4 lớp unit test (12 test)
    │           ├── RentLedgerIntegrationIT.java  # 2 test, cần Postgres thật
    │           └── RentLedgerStressIT.java       # 2 test tương tranh
    └── web/
        ├── Dockerfile, nginx.conf
        ├── package.json, vite.config.ts, vitest.config.ts, tsconfig.json
        ├── src/
        │   ├── main.ts, style.css
        │   ├── api.ts                 # kiểu dữ liệu + client HTTP
        │   ├── stores/rentStore.ts    # store Pinia duy nhất
        │   ├── App.vue                # 811 dòng, chứa 3/5 tab
        │   └── components/            # AuthGate, ReconciliationQueue, LeasesDepositView
        └── tests/
            ├── components.test.ts     # 3 test Vitest
            └── rentledger.e2e.ts      # kịch bản Playwright chạy bằng tsx
```

### Trách nhiệm từng file chính

| File | Dòng | Trách nhiệm |
|---|---|---|
| `…/domain/BillingEngine.java` | 131 | Biểu giá điện, tính tiền phòng theo ngày, phí trễ hạn, tổng hoá đơn. Hàm tĩnh thuần |
| `…/domain/VietQrGenerator.java` | 124 | Sinh chuỗi VietQR, CRC-16, trích mã tham chiếu, HMAC-SHA256 (ba việc khác nhau gộp chung một lớp) |
| `…/domain/CsvExportEngine.java` | 45 | Xuất sổ cái ra CSV |
| `…/service/LedgerService.java` | 84 | Hằng số mã tài khoản, kiểm tra bút toán cân, tính bảng cân đối thử |
| `…/service/BillingService.java` | 385 | Lập hoá đơn, lập hàng loạt, cấn trừ tín dụng, phí trễ hạn, huỷ |
| `…/service/ReconciliationService.java` | 253 | Webhook, khử trùng lặp, phân bổ tiền, ghép tay |
| `…/service/LeaseService.java` | 205 | Tạo hợp đồng, tất toán cọc |
| `…/service/DemoSeeder.java` | 117 | Tạo tài khoản demo và dữ liệu mẫu khi khởi động |
| `…/security/AuthCrypto.java` | 138 | PBKDF2, ký/kiểm JWT HS256, so sánh cấp vai trò |
| `…/security/AuthService.java` | 121 | Đăng ký, đăng nhập, refresh, ghi audit log |
| `…/security/AuthInterceptor.java` | 63 | Chặn request theo `@RequireRole`, gắn `AuthPrincipal` |
| `…/web/RentLedgerController.java` | 355 | 17 endpoint (16 nghiệp vụ + `/health`), dựng overview, ánh xạ ngoại lệ sang mã HTTP |
| `…/web/CorsConfig.java` | 30 | CORS mở và đăng ký interceptor cho `/v1/**` |

## 4. Mô hình dữ liệu vật lý

**Lưu ý phương pháp:** dự án không có file migration hay script SQL. Lược đồ được Hibernate tự sinh lúc khởi động (`spring.jpa.hibernate.ddl-auto: update`, `apps/api/src/main/resources/application.yml:13`). Các bảng dưới đây được suy ra từ annotation JPA và quy tắc ánh xạ mặc định của Hibernate 6.6 với PostgreSQL (`String` → `varchar(255)`, `long` → `bigint`, `int` → `integer`, `UUID` → `uuid`, `Instant` → `timestamp with time zone`). Tôi **chưa đối chiếu với DDL thực tế trên một DB đang chạy**.

Áp dụng chung cho cả 8 bảng: khoá chính `id uuid`, sinh tại ứng dụng (`GenerationType.UUID`), không có giá trị mặc định phía DB; **không có extension, RLS/policy, trigger, sequence, ràng buộc CHECK**; giá trị mặc định chỉ tồn tại ở tầng Java.

### 4.1 `buildings` (`…/entity/Building.java`)

| Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|
| id | uuid | không | PK |
| name, address | varchar(255) | không | |
| bank_bin | varchar(255) | không | mặc định Java `970422` |
| bank_name | varchar(255) | không | mặc định Java `MB Bank` |
| bank_account_no, bank_account_name | varchar(255) | không | |
| use_evn_progressive | boolean | không | mặc định Java `true` |
| flat_elec_price_vnd | bigint | không | mặc định Java 3.800 |
| water_price_vnd | bigint | không | mặc định Java 25.000 |
| service_fee_per_person_vnd | bigint | không | mặc định Java 150.000 |
| created_at | timestamptz | không | |

Không có cột chủ sở hữu. Không có chỉ mục ngoài PK.

### 4.2 `unit_leases` (`…/entity/UnitLease.java`)

| Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|
| id | uuid | không | PK |
| building_id | uuid | không | không có FK |
| unit_code | varchar(255) | không | |
| tenant_name | varchar(255) | không | |
| tenant_phone | varchar(255) | có | |
| occupants | integer | không | |
| monthly_rent_vnd, security_deposit_vnd, credit_balance_vnd | bigint | không | |
| last_elec_meter, last_water_meter | integer | không | |
| active | boolean | không | |
| status | varchar(255) | không | `ACTIVE` / `SETTLED`, chuỗi tự do |
| settled_at | timestamptz | có | |
| created_at | timestamptz | không | |

Không có chỉ mục, không có ràng buộc duy nhất `(building_id, unit_code)` cho hợp đồng đang hiệu lực.

### 4.3 `invoices` (`…/entity/Invoice.java`)

| Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|
| id | uuid | không | PK |
| building_id, lease_id | uuid | không | không có FK |
| unit_code, tenant_name | varchar(255) | không | bản chụp tại thời điểm lập |
| billing_period | varchar(255) | không | `YYYY-MM`, không kiểm tra định dạng |
| reference_code | varchar(255) | không | UNIQUE |
| days_occupied, days_in_month | integer | không | |
| rent_amount_vnd | bigint | không | |
| prev_elec_meter, prev_water_meter, elec_kwh, water_m3 | integer | không | |
| elec_amount_vnd, water_amount_vnd, service_fee_vnd | bigint | không | |
| elec_breakdown_json | text | không | JSON dạng chuỗi |
| late_fee_vnd, credit_applied_vnd, total_amount_vnd, paid_amount_vnd | bigint | không | |
| status | varchar(255) | không | `UNPAID` / `PARTIALLY_PAID` / `PAID` / `VOIDED` |
| vietqr_payload | text | không | |
| issued_at | timestamptz | không | |
| paid_at, voided_at | timestamptz | có | |
| void_reason | varchar(255) | có | nhận chuỗi tự do từ người dùng, không giới hạn độ dài ở tầng ứng dụng |

Chỉ mục: `idx_invoices_ref_code` UNIQUE (reference_code); `idx_invoices_building_period` (building_id, billing_period) (`:8-11`). **Thiếu chỉ mục trên `lease_id`** dù có hai truy vấn lọc theo cột này (`…/repo/InvoiceRepository.java:18,20`). **Không có ràng buộc duy nhất `(lease_id, billing_period)`**; quy tắc BR-01 chỉ được ép bằng truy vấn kiểm tra trong ứng dụng. "Số còn nợ" không phải cột mà là giá trị tính (`:98-101`).

### 4.4 `journal_entries` và `journal_lines`

| Bảng | Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|---|
| journal_entries | id | uuid | không | PK |
| | building_id | uuid | không | không có FK |
| | invoice_id | uuid | có | không có FK |
| | event_type | varchar(255) | không | chuỗi tự do |
| | description | varchar(255) | không | ghép từ ghi chú người dùng, có thể vượt 255 ký tự |
| | external_ref | varchar(255) | có | |
| | posted_at | timestamptz | không | |
| journal_lines | id | uuid | không | PK |
| | entry_id | uuid | không | **FK duy nhất của toàn hệ thống** → journal_entries(id) |
| | account_code | varchar(255) | không | chuỗi tự do, không tham chiếu danh mục |
| | account_name | varchar(255) | không | lặp lại trên từng dòng |
| | debit_vnd, credit_vnd | bigint | không | không có CHECK ≥ 0, không có CHECK "chỉ một trong hai khác 0" |

Không bảng nào trong hai bảng có chỉ mục ngoài PK. Truy vấn sổ cái lọc theo `building_id` và sắp theo `posted_at` (`…/repo/JournalEntryRepository.java:9`); tải dòng theo `entry_id`. Dòng bút toán không gắn `lease_id`, nên không dựng được sổ chi tiết theo từng người thuê.

Quan hệ được khai báo `cascade = ALL, orphanRemoval = true, fetch = EAGER` (`…/entity/JournalEntry.java:34-35`). Về mặt ánh xạ, xoá một phần tử khỏi `lines` rồi lưu sẽ xoá dòng trong DB; tính "bất biến" của sổ cái chỉ dựa vào việc không có đoạn mã nào làm vậy.

### 4.5 `bank_webhook_events` (`…/entity/BankWebhookEvent.java`)

| Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|
| id | uuid | không | PK |
| external_tx_id | varchar(255) | không | UNIQUE (`idx_webhook_external_tx`) |
| bank_code | varchar(255) | không | mặc định `MB` nếu payload không gửi |
| amount_vnd, overpayment_vnd | bigint | không | |
| raw_memo | varchar(255) | không | nội dung chuyển khoản dài hơn 255 ký tự sẽ làm INSERT thất bại |
| extracted_ref_code | varchar(255) | có | |
| matched_invoice_id | uuid | có | không có FK |
| outcome | varchar(255) | không | chuỗi tự do |
| manually_matched_by | varchar(255) | có | |
| matched_at | timestamptz | có | |
| received_at | timestamptz | không | |

Không có cột toà nhà hay tài khoản thụ hưởng; không có chỉ mục trên `outcome` dù hàng đợi lọc theo cột này.

### 4.6 `app_users` và `audit_logs`

| Bảng | Cột | Kiểu | Null | Ghi chú |
|---|---|---|---|---|
| app_users | id | uuid | không | PK |
| | email | varchar(255) | không | UNIQUE (`idx_app_users_email`) |
| | name | varchar(255) | không | |
| | password_hash | varchar(255) | không | `pbkdf2$<salt hex>$<hash hex>` |
| | role | varchar(255) | không | chuỗi tự do |
| | unit_code | varchar(255) | có | phạm vi của TENANT; không gắn toà nhà hay hợp đồng |
| | created_at | timestamptz | không | |
| audit_logs | id | uuid | không | PK |
| | actor_email, action, resource_type, resource_id | varchar(255) | không | |
| | detail | text | không | |
| | created_at | timestamptz | không | không có chỉ mục dù truy vấn sắp theo cột này |

Ba cột `email`, `reference_code`, `external_tx_id` khai báo tính duy nhất hai lần (cả `@Column(unique = true)` lẫn `@Index(unique = true)`), nhiều khả năng tạo ra hai ràng buộc/chỉ mục trùng nhau trên mỗi cột. Cần kiểm chứng bằng `\d+` trên DB thật.

## 5. Danh mục API

Quy ước lỗi dùng chung: thân lỗi là `{"error": "<thông điệp>"}`. `IllegalArgumentException` → 400, `IllegalStateException` → 409 (ánh xạ lặp lại bằng `try/catch` trong từng hàm controller, không có `@ControllerAdvice`). Thiếu hoặc sai token → 401; thiếu quyền → 403 (`…/security/AuthInterceptor.java:45-58`). Mọi ngoại lệ khác rơi về trang lỗi mặc định của Spring với mã 500.

### 5.1 Xác thực (`…/security/AuthController.java`)

| Method | Path | Quyền | Request | Response | Lỗi |
|---|---|---|---|---|---|
| POST | `/v1/auth/register` | công khai | `{name, email, password, unitCode?}` | 201 `{accessToken, refreshToken, user}` | 400 thiếu trường hoặc mật khẩu < 6 ký tự; 409 email đã tồn tại |
| POST | `/v1/auth/login` | công khai | `{email, password}` | 200 `{accessToken, refreshToken, user}` | 400 thiếu trường; 401 sai thông tin |
| POST | `/v1/auth/refresh` | công khai | `{refreshToken}` | 200 bộ token mới | 401 token sai/hết hạn/không phải loại refresh |
| GET | `/v1/auth/me` | TENANT+ | — | 200 `{user: {id, email, name, role, unitCode}}` (đọc từ token, không truy vấn DB) | 401 |
| GET | `/v1/audit-logs` | ACCOUNTANT+ | — | 200 `{logs: [...]}`, 50 bản ghi mới nhất toàn hệ thống | 401, 403 |

### 5.2 Nghiệp vụ (`…/web/RentLedgerController.java`)

| Method | Path | Quyền | Request | Response | Lỗi |
|---|---|---|---|---|---|
| GET | `/health` | công khai | — | `{status, version, service, javaVersion, buildings, invoices, timestamp}` | — |
| GET | `/v1/buildings` | TENANT+ | — | `{buildings: [Building]}` toàn bộ, đủ mọi trường | 401 |
| GET | `/v1/buildings/{id}/overview` | TENANT+ | — | `{building, kpi, leases, invoices, trialBalance, journal, webhooks, unmatchedWebhooks}`. Với TENANT: chỉ `leases`/`invoices` trùng `unitCode`, bốn phần còn lại rỗng | 401; 404 không có toà nhà |
| GET | `/v1/invoices/{id}` | TENANT+ | — | `{invoice}` | 401; 403 TENANT khác phòng; 404 |
| POST | `/v1/invoices` | ACCOUNTANT+ | `{leaseId, billingPeriod, daysOccupied, daysInMonth, newElecMeter, newWaterMeter, autoApplyCredit?}` | 201 `{invoice}` | 400 không có lease, lease đã đóng, chỉ số lùi; 409 trùng kỳ; **500 nếu thiếu `billingPeriod`** |
| POST | `/v1/buildings/{id}/batch-bill` | LANDLORD | `{billingPeriod, daysInMonth, autoApplyCredit?, entries: [{leaseId, daysOccupied, newElecMeter, newWaterMeter}]}` | 201 `{invoices, count}` | 400 danh sách rỗng, lease khác toà nhà; 409 trùng kỳ; cả lô bị huỷ khi một dòng lỗi |
| POST | `/v1/invoices/{id}/apply-credit` | ACCOUNTANT+ | — | 200 `{invoice}` | 400 không tìm thấy; 409 hoá đơn đã PAID/VOIDED hoặc không còn tín dụng |
| POST | `/v1/invoices/{id}/apply-late-fee` | ACCOUNTANT+ | `{daysOverdue, customFeeVnd?}` | 200 `{invoice}` | 400; 409 hoá đơn đã PAID/VOIDED |
| POST | `/v1/invoices/{id}/void` | LANDLORD | `{reason?}` (thân có thể bỏ trống) | 200 `{invoice}` | 400; 409 không phải UNPAID hoặc đã có tiền |
| POST | `/v1/leases` | LANDLORD | `{buildingId, unitCode, tenantName, tenantPhone?, occupants, monthlyRentVnd, securityDepositVnd, initialElecMeter, initialWaterMeter}` | 201 `{lease}` | 400 |
| POST | `/v1/leases/{id}/settle-deposit` | LANDLORD | `{damageFeeVnd, note?}` | 200 `{leaseId, unitCode, depositReleasedVnd, creditReleasedVnd, unpaidArDeductedVnd, damageFeeDeductedVnd, cashRefundedToTenantVnd, remainingBalanceOwedByTenantVnd}` | 400 không tìm thấy; 409 đã tất toán |
| GET | `/v1/buildings/{id}/trial-balance` | ACCOUNTANT+ | — | `{accounts: [{accountCode, accountName, totalDebits, totalCredits, netBalance}], totalDebits, totalCredits, balanced}` | 401, 403. Toà nhà không tồn tại vẫn trả 200 với danh sách rỗng |
| GET | `/v1/buildings/{id}/ledger.csv` | ACCOUNTANT+ (nhận cả `?token=`) | — | `text/csv`, tên file `rentledger-gl.csv` | 401, 403 |
| GET | `/v1/webhooks/unmatched` | ACCOUNTANT+ | — | `{events: [...]}` toàn hệ thống | 401, 403 |
| POST | `/v1/webhooks/{id}/manual-match` | ACCOUNTANT+ | `{invoiceId}` | 200 `ReconciliationResult` | 400 thiếu `invoiceId`, không tìm thấy, hoá đơn VOIDED; 409 sự kiện đã được ghép |
| POST | `/v1/webhooks/bank` | chữ ký HMAC | thân thô `{externalTxId, bankCode?, amountVnd, memo?}` + header `X-RentLedger-Signature` | 200 `{deduplicated, outcome, externalTxId, extractedRefCode, invoiceId, invoiceStatus, appliedToInvoiceVnd, overpaymentCreditedVnd, remainingDueVnd}` | 401 sai chữ ký; **400 cho mọi ngoại lệ khác**, kể cả lỗi DB tạm thời |
| POST | `/v1/webhooks/simulate` | ACCOUNTANT+ | giống thân webhook, không cần chữ ký | 200 `ReconciliationResult` | 400 |

Ngoài ra springdoc phục vụ `GET /docs` (Swagger UI) và `GET /openapi.json` (`application.yml:19-23`); cả hai nằm ngoài `/v1/**` nên công khai. Đặc tả OpenAPI không khai báo security scheme nào.

Entity JPA được trả thẳng ra JSON; không có lớp DTO cho response (trừ `UserDto`, `AuthTokens`, `ReconciliationResult`, `DepositSettlementResult`, `TrialBalance`).

## 6. Các luồng kỹ thuật then chốt

### 6.1 Xác thực và phân quyền

```mermaid
sequenceDiagram
    participant B as Trình duyệt (api.ts)
    participant I as AuthInterceptor
    participant A as AuthService / AuthCrypto
    participant DB as PostgreSQL
    B->>A: POST /v1/auth/login
    A->>DB: Tìm app_users theo email (đã lowercase)
    A->>A: PBKDF2-HMAC-SHA256, 65.536 vòng, so sánh hằng thời gian
    A-->>B: accessToken (1 giờ) + refreshToken (7 ngày), lưu vào localStorage
    B->>I: Request kèm Authorization Bearer
    I->>I: Handler có @RequireRole?
    I->>A: verifyJwt: kiểm chữ ký HS256, hạn, kind = access
    alt token hợp lệ và đủ cấp vai trò
        I->>I: Gắn AuthPrincipal vào request, cho đi tiếp
    else không hợp lệ
        I-->>B: 401 hoặc 403
    end
    Note over B,A: Khi nhận 401, api.ts gọi /v1/auth/refresh một lần rồi thử lại request
    B->>A: POST /v1/auth/refresh
    A->>DB: Đọc lại app_users theo sub
    A-->>B: Bộ token mới (refresh token cũ vẫn dùng được tới khi hết hạn)
```

Vai trò và `unitCode` nằm trong payload JWT (`…/security/AuthService.java:58-68`); thay đổi vai trò trong DB chỉ có hiệu lực sau khi access token hết hạn. Không có danh sách thu hồi, không xoay vòng refresh token, không có endpoint đăng xuất phía server.

### 6.2 Giao dịch ghi quan trọng: webhook thu tiền

Sơ đồ nghiệp vụ nằm ở báo cáo 01 mục 4.3. Về mặt kỹ thuật, một transaction (`@Transactional`, mức cô lập mặc định) thực hiện tuần tự:

1. `SELECT pg_advisory_xact_lock(hashtext('tx:' || :externalTxId))` — khoá tư vấn mức transaction, tự nhả khi commit/rollback (`…/service/ReconciliationService.java:80-82`).
2. `SELECT` sự kiện theo `external_tx_id` — nếu có thì trả kết quả cũ.
3. `SELECT … FROM invoices WHERE reference_code = ? FOR UPDATE` (`…/repo/InvoiceRepository.java:28-30`).
4. Cập nhật hoá đơn; nếu trả thừa thì `SELECT … FROM unit_leases WHERE id = ? FOR UPDATE` rồi cộng tín dụng.
5. `INSERT` bút toán và các dòng; `INSERT` sự kiện.
6. Commit.

### 6.3 Giao dịch ghi quan trọng: tất toán cọc

```mermaid
sequenceDiagram
    participant C as Controller
    participant L as LeaseService
    participant DB as PostgreSQL
    C->>L: settleDeposit(leaseId, phí hư hại, ghi chú)
    L->>DB: SELECT unit_leases FOR UPDATE
    L->>DB: SELECT invoices của lease, status mở (KHÔNG khoá)
    L->>L: Tính phân bổ hư hại, công nợ, tiền hoàn
    L->>DB: UPDATE từng hoá đơn (khoá hàng lúc flush)
    L->>DB: INSERT bút toán DEPOSIT_SETTLEMENT
    L->>DB: UPDATE unit_leases thành SETTLED
    L->>DB: INSERT audit_logs
    L-->>C: DepositSettlementResult
```

Bước đọc hoá đơn không khoá là nguồn gốc của BUG-02 (mục 7.3).

### 6.4 Realtime, job nền, hàng đợi

**Không có.** Dự án không dùng SSE, WebSocket, `@Scheduled`, `@Async`, message queue hay Redis. Frontend chỉ làm mới dữ liệu khi người dùng thao tác hoặc bấm nút tải lại (`apps/web/src/App.vue:250`). Người thuê không được thông báo khi tiền đã về. Tác vụ duy nhất chạy ngoài request là `DemoSeeder` lúc khởi động.

## 7. Tính nhất quán và tương tranh

### 7.1 Ranh giới transaction và mức cô lập

- Tất cả hàm ghi của `BillingService`, `LeaseService`, `ReconciliationService` có `@Transactional` (10 vị trí). `LedgerService.postBalanced` và `AuthService.recordAudit` không tự mở transaction mà tham gia transaction của hàm gọi, nên **bút toán, thay đổi nghiệp vụ và audit log luôn commit hoặc rollback cùng nhau**. Đây là điểm làm đúng.
- Không chỗ nào đặt mức cô lập; hệ thống chạy ở mặc định của PostgreSQL là READ COMMITTED.
- `open-in-view: false` (`application.yml:14`). Các hàm đọc trong controller (overview, CSV) chạy ngoài transaction: mỗi truy vấn repository là một transaction riêng, nên bảng cân đối thử và danh sách bút toán trong cùng một response có thể thuộc hai thời điểm khác nhau (`…/web/RentLedgerController.java:139-140`, `:287-288`).
- Không entity nào có `@Version`; không có khoá lạc quan.

### 7.2 Bảng khoá theo thao tác

| Thao tác | Khoá lấy theo thứ tự | Nguồn |
|---|---|---|
| Lập hoá đơn | lease (FOR UPDATE) → chèn hoá đơn mới | `…/service/BillingService.java:90` |
| Cấn trừ tín dụng thủ công | hoá đơn → lease | `:237`, `:242` |
| Phí trễ hạn | hoá đơn | `:298` |
| Huỷ hoá đơn | hoá đơn → lease | `:341`, `:353` |
| Webhook thu tiền | advisory(externalTxId) → hoá đơn → lease (chỉ khi trả thừa) | `…/service/ReconciliationService.java:80`, `:113`, `:203` |
| Ghép tay | sự kiện → hoá đơn → lease (chỉ khi trả thừa) | `:142`, `:148`, `:203` |
| **Tất toán cọc** | **lease → hoá đơn (khoá ngầm lúc UPDATE, không FOR UPDATE)** | `…/service/LeaseService.java:117`, `:127`, `:152` |
| Lập hoá đơn hàng loạt | lease₁ → lease₂ → … theo thứ tự trong request | `…/service/BillingService.java:211-228` |

### 7.3 Đánh giá

**Làm đúng:**

- *Khử trùng lặp webhook.* Ở READ COMMITTED, câu `SELECT` ở bước 2 chạy sau khi lấy được advisory lock nên nhìn thấy bản ghi mà transaction trước vừa commit. Chỉ mục unique trên `external_tx_id` là lớp chặn cuối. Hash 32 bit của `hashtext` có thể trùng giữa hai mã khác nhau, nhưng hậu quả chỉ là xếp hàng thừa, không sai dữ liệu.
- *Nhiều khoản trả góp cùng lúc vào một hoá đơn.* Xếp hàng trên khoá hàng của hoá đơn, mỗi transaction đọc lại số còn nợ sau khi có khoá.
- *Hai yêu cầu lập hoá đơn cùng kỳ cho cùng hợp đồng.* Xếp hàng trên khoá hàng của lease; yêu cầu sau thấy hoá đơn đã có và nhận 409.
- *Ghép tay hai lần.* Khoá hàng trên sự kiện rồi kiểm tra `outcome`.

**Kẽ hở (phân tích từ mã, chưa tái hiện bằng chạy thật):**

| # | Kẽ hở | Diễn biến | Hậu quả |
|---|---|---|---|
| K1 | **Mất cập nhật giữa tất toán và webhook** | Tất toán đọc hoá đơn (đã trả 0) mà không khoá. Trước khi tất toán flush, webhook khoá hoá đơn, cộng 500.000, ghi bút toán, commit. Tất toán ghi đè `paid_amount_vnd` bằng giá trị tính từ bản đọc cũ (Hibernate cập nhật theo `id`, không có `@Version`) | Hoá đơn mất dấu khoản 500.000 trong khi sổ cái đã ghi Có 1200 hai lần; người thuê bị trừ cọc cho khoản đã trả |
| K2 | **Deadlock do thứ tự khoá ngược** | Webhook trả thừa giữ khoá hoá đơn và chờ khoá lease; tất toán giữ khoá lease và chờ khoá hoá đơn lúc flush | PostgreSQL huỷ một bên. Nếu là tất toán: ngoại lệ không được bắt → 500. Nếu là webhook: bị bắt chung → 400, cổng báo có có thể không gửi lại |
| K3 | **Kiểm tra trùng kỳ phụ thuộc chuỗi** | `2027-01`, `2027-1`, `202701` là ba kỳ khác nhau với truy vấn kiểm tra | Lập hai hoá đơn cho cùng tháng; DB không chặn |
| K4 | **Advisory lock giữ kết nối** | Mỗi request lặp chờ khoá trong khi đang giữ một kết nối từ pool (HikariCP mặc định 10) | Một đợt gửi lặp lớn hơn kích thước pool làm mọi endpoint khác chờ kết nối |
| K5 | **Phụ thuộc ngầm vào READ COMMITTED** | Nếu sau này nâng lên REPEATABLE READ, snapshot được chốt ngay tại câu lệnh lấy advisory lock, bước tra cứu sẽ không thấy bản ghi vừa commit | Quay lại lỗi vi phạm unique → 400 |
| K6 | **Khoá tư vấn dùng mã đã `trim`, tra cứu dùng mã nguyên bản** | `"FT1"` và `"FT1 "` chung khoá nhưng là hai sự kiện khác nhau (`…/service/ReconciliationService.java:81`, `:85`) | Cùng một giao dịch có thể bị ghi hai lần nếu cổng báo có gửi lệch khoảng trắng |
| K7 | **Idempotency không so nội dung** | Gửi lại cùng `externalTxId` với số tiền khác vẫn trả kết quả cũ, không cảnh báo | Che giấu lỗi phía cổng báo có |
| K8 | **Lập hàng loạt khoá lease theo thứ tự request** | Hai lô chồng nhau với thứ tự ngược | Có thể deadlock (xác suất thấp vì chỉ LANDLORD gọi) |

### 7.4 Bất biến sổ cái được ép ở đâu

| Bất biến | Tầng Java | Tầng DB |
|---|---|---|
| ΣNợ = ΣCó cho mỗi bút toán | Có: `LedgerService.assertBalanced` (`…/service/LedgerService.java:34-42`) | **Không** |
| Số tiền không âm; mỗi dòng chỉ Nợ hoặc Có | Không kiểm tra tường minh; dựa vào các `if (x > 0)` ở nơi gọi | **Không** |
| Bút toán không bị sửa/xoá | Không có đoạn mã nào sửa/xoá | **Không** (không trigger, không thu hồi quyền UPDATE/DELETE) |
| Mã tài khoản hợp lệ | Dùng hằng số | **Không** |
| Số dư 1200 = tổng còn nợ của hoá đơn; 2100 = tổng tín dụng; 2200 = tổng cọc | **Không** | **Không** |
| `paid_amount_vnd ≤ total_amount_vnd` | Có, qua `Math.min` ở mọi nơi cộng tiền | **Không** |

Kết luận: không có bất biến tài chính nào được cơ sở dữ liệu bảo vệ. Một lệnh SQL chạy tay, một lỗi lập trình ở service mới, hay kẽ hở K1 đều có thể làm lệch sổ mà hệ thống không phát hiện, vì bảng cân đối thử chỉ cộng lại các dòng vốn đã cân từng bút toán.

## 8. Bảo mật

### 8.1 Xác thực

| Hạng mục | Hiện trạng | Nguồn |
|---|---|---|
| Băm mật khẩu | PBKDF2WithHmacSHA256, 65.536 vòng, salt 16 byte, khoá 256 bit, so sánh hằng thời gian. Số vòng không nằm trong chuỗi băm nên không nâng dần được | `…/security/AuthCrypto.java:27-28`, `:56-81` |
| JWT | HS256 tự cài đặt bằng `javax.crypto` + Jackson. Luôn kiểm chữ ký bằng HMAC nên không dính lỗi `alg: none`. Kiểm `exp` và `kind` | `…/security/AuthCrypto.java:93-137`, `…/security/AuthService.java:93-106` |
| Secret | Có giá trị dự phòng công khai ở ba nơi: `application.yml:26-27`, `@Value` trong `AuthService.java:30` và `RentLedgerController.java:55`, `docker-compose.yml:47-48`. Không kiểm tra lúc khởi động | |
| Tài khoản demo | Ba tài khoản mật khẩu `rentledger123` được tạo mỗi lần khởi động khi `auto-seed` bật; mặc định là bật, và compose ghi cứng `"true"` | `…/security/AuthService.java:41-45`, `…/service/DemoSeeder.java:45`, `docker-compose.yml:49` |
| Token qua query string | Interceptor nhận `?token=` cho **mọi** endpoint `/v1/**`, không riêng CSV | `…/security/AuthInterceptor.java:39-42` |
| Lưu token phía trình duyệt | `localStorage` | `apps/web/src/api.ts:33-46` |
| Giới hạn tần suất, khoá tài khoản | Không có | |

### 8.2 Phân quyền

- Kiểm tra vai trò tập trung tại `AuthInterceptor`, mô hình "mặc định mở": handler quên gắn `@RequireRole` sẽ công khai. Hiện tại mọi endpoint nghiệp vụ đều đã gắn, trừ webhook ngân hàng (cố ý).
- **Không có phân quyền theo đối tượng ngoài `unitCode`.** Không kiểm tra người dùng có thuộc toà nhà trong URL hay không; `GET /v1/buildings` trả mọi toà nhà cho cả TENANT; hàng đợi webhook và audit log là toàn cục (`…/web/RentLedgerController.java:86-90`, `:141-142`).
- Phạm vi TENANT là chuỗi `unitCode` tự khai lúc đăng ký (`…/security/AuthService.java:79`). Người thuê mới của một phòng thấy cả hợp đồng và hoá đơn của người thuê cũ, vì truy vấn lọc theo mã phòng chứ không theo hợp đồng (`…/web/RentLedgerController.java:108-109`).
- `POST /v1/webhooks/simulate` cho ACCOUNTANT tạo giao dịch thu tiền không cần chữ ký và **không ghi audit log** (`:345-354`).

### 8.3 Kiểm tra dữ liệu vào

- `spring-boot-starter-validation` có trong `pom.xml:31-34` nhưng không có annotation `@Valid`, `@NotNull`… nào trong mã. Mọi kiểm tra là `if` viết tay, và thiếu ở nhiều chỗ: `billingPeriod` (null → 500), độ dài `unitCode`, `note`, `reason`, giới hạn trên của số tiền, `customFeeVnd`.
- Truy vấn DB đều qua JPA có tham số; câu native duy nhất cũng dùng tham số (`…/service/ReconciliationService.java:80-82`). Không thấy nguy cơ SQL injection.
- CSV: ô được bọc ngoặc kép đúng quy tắc, nhưng không vô hiệu hoá ký tự đầu `=`, `+`, `-`, `@`. Ghi chú tất toán và lý do huỷ do người dùng nhập đi thẳng vào cột Description (`…/domain/CsvExportEngine.java:16-22`), tạo nguy cơ chèn công thức khi mở bằng Excel.

### 8.4 Bề mặt tấn công khác

| Hạng mục | Hiện trạng |
|---|---|
| CORS | `allowedOriginPatterns("*")`, mọi method, mọi header (`…/web/CorsConfig.java:19-23`). Không bật credentials nên rủi ro chủ yếu đến từ việc token nằm trong `localStorage` |
| Webhook | Chữ ký tính trên thân thô, so sánh hằng thời gian. Không có dấu thời gian chống phát lại (được bù bằng idempotency). Thông điệp ngoại lệ nội bộ trả thẳng cho bên gọi (`…/web/RentLedgerController.java:337-339`) |
| Điểm công khai | `/health` lộ phiên bản Java và số lượng bản ghi; `/docs`, `/openapi.json` lộ toàn bộ bề mặt API |
| HTTPS, security header | Không cấu hình; nginx chỉ phục vụ file tĩnh (`apps/web/nginx.conf`) |
| Dữ liệu cá nhân | Tên, số điện thoại người thuê, số tài khoản ngân hàng lưu dạng rõ và trả nguyên entity ra API |

## 9. Kiến trúc frontend

- **Khởi động:** `main.ts` tạo app, gắn Pinia, mount `App.vue`. Không có vue-router; điều hướng là biến `activeTab` (`apps/web/src/App.vue:31`).
- **Thành phần:** `App.vue` (811 dòng) chứa khung, thanh KPI và trực tiếp ba tab (hoá đơn + VietQR + giả lập webhook, sổ cái + audit, lập hoá đơn). Hai tab còn lại tách thành `ReconciliationQueue.vue` (131 dòng) và `LeasesDepositView.vue` (272 dòng). `AuthGate.vue` (203 dòng) là màn hình đăng nhập/đăng ký với ba nút đăng nhập demo.
- **State:** một store `rentledger` (`apps/web/src/stores/rentStore.ts`) giữ người dùng, danh sách toà nhà, toàn bộ overview, audit log, hoá đơn đang chọn, kết quả đối soát gần nhất. Mọi thao tác ghi đều kết thúc bằng tải lại toàn bộ overview (`:92-114`). Toà nhà đang chọn luôn là toà đầu tiên; giao diện không có chỗ đổi toà nhà (`:79-81`).
- **Gọi API:** `api.ts` bọc `fetch`, tự gắn Bearer, tự refresh một lần khi gặp 401 (`:211-246`). Kiểu dữ liệu TypeScript khai báo tay, không sinh từ OpenAPI. Không có hàm gọi `batch-bill`, `GET /v1/invoices/{id}`, `trial-balance`, `webhooks/unmatched`: bốn endpoint này không được giao diện dùng.
- **Xử lý lỗi:** hàm `req` ném `Error` với trường `error` của response; từng component tự bắt và hiển thị trong hộp thông báo cục bộ. Khi refresh thất bại, token bị xoá nhưng `store.user` vẫn còn, nên người dùng ở lại màn hình chính với các lỗi 401 thay vì quay về màn đăng nhập. Lời gọi `store.refreshOverview()` từ nút tải lại không có `catch`.
- **VietQR:** theo dõi `vietqrPayload` của hoá đơn đang chọn, dùng `QRCode.toDataURL` tạo ảnh PNG gắn vào thẻ `<img>` (`apps/web/src/App.vue:65-79`, `:498`).
- **Giá trị ghi cứng trong giao diện:** `daysInMonth: 30` (`App.vue:181`); gợi ý chỉ số mới = cũ + 245 kWh và + 9 m³ (`:96-97`); số ngày trễ 5 (`:146`); form tạo hợp đồng chỉ có 4 ô nhập, bốn trường còn lại (số người 2, điện thoại `0909123456`, chỉ số đầu 100 / 10) gửi giá trị mặc định ẩn (`apps/web/src/components/LeasesDepositView.vue:18-25`, `:245-262`); email và mật khẩu demo điền sẵn (`apps/web/src/components/AuthGate.vue:10-11`).
- **Ngôn ngữ:** toàn bộ giao diện bằng tiếng Anh, trừ chữ "Bậc" trong bảng điện.

## 10. Triển khai và vận hành

### 10.1 Docker Compose

| Service | Image / build | Cổng máy chủ | Healthcheck | Ghi chú |
|---|---|---|---|---|
| postgres | `postgres:16-alpine` | 5436 → 5432 | `pg_isready` | volume `rentledger_pgdata` |
| redis | `redis:7-alpine` | 6382 → 6379 | `redis-cli ping` | API chờ service này khoẻ rồi mới chạy, nhưng mã không kết nối tới Redis |
| api | build `apps/api/Dockerfile` | 8081 | không có | `RENTLEDGER_AUTO_SEED` ghi cứng `"true"` |
| web | build `apps/web/Dockerfile` | 5174 → 80 | không có | `VITE_API_URL` được nướng vào bundle lúc build |

`apps/api/Dockerfile:11` copy `target/rentledger-api-1.0.0.jar` trong khi Maven tạo ra `rentledger-api-2.0.0.jar` (theo `pom.xml:15`; file này cũng đang nằm trong `apps/api/target/`). Bước build image API vì vậy sẽ thất bại. Tôi không chạy Docker để xác nhận, nhưng đây là hệ quả tất định của lệnh `COPY` với đường dẫn không tồn tại.

`apps/web/Dockerfile:5-6` không copy `package-lock.json` trước khi `npm install`, nên phiên bản thư viện trong image không được ghim.

### 10.2 Biến môi trường

Xem bảng đầy đủ ở báo cáo 03 mục 6. Tóm tắt: `.env.example` có 13 biến; `DATABASE_URL`, `REDIS_HOST`, `AUTO_SEED` không được file nào đọc.

### 10.3 Quan sát và vận hành

- **Health check:** `/health` tự viết, thực hiện hai câu `COUNT(*)` mỗi lần gọi (`…/web/RentLedgerController.java:73-84`). Không có Spring Boot Actuator.
- **Logging:** không có dòng log ứng dụng nào (không khai báo logger trong toàn bộ `src/main`). Webhook sai chữ ký, đăng nhập thất bại, bút toán bị từ chối đều không để lại dấu vết ngoài response.
- **Metric, tracing:** không có.
- **Sao lưu, migration:** không có; lược đồ tiến hoá bằng `ddl-auto: update`, vốn không xoá/đổi kiểu cột và không thêm được ràng buộc cho dữ liệu cũ.
- **CI:** ba job (chi tiết ở báo cáo 03). CI không build Docker image.

## 11. Các quyết định kiến trúc và đánh đổi

### 11.1 ADR có sẵn (`docs/architecture.md`)

| ADR | Quyết định | Đánh giá |
|---|---|---|
| 01 | Sổ cái kép 7 tài khoản, không sửa số dư trực tiếp | Hướng đúng. Thực tế hệ thống vẫn lưu song song số dư biến đổi (`paid_amount_vnd`, `credit_balance_vnd`, `security_deposit_vnd`) và đọc từ đó; sổ cái là bản ghi phụ, không phải nguồn sự thật. Hai nguồn không được đối chiếu với nhau. Từ "immutable" chỉ đúng theo quy ước mã |
| 02 | Advisory lock + khoá hàng cho webhook | Đúng và đủ cho riêng luồng webhook. ADR không nói tới thứ tự khoá toàn cục, nên luồng tất toán thêm sau đã phá quy ước (K1, K2) |
| 03 | Tự cấn trừ tín dụng 2100 và sinh lại QR | Hợp lý. Đánh đổi: hoá đơn đã cấn trừ thì không huỷ được, và không có thao tác gỡ cấn trừ |
| 04 | Hàng đợi ghép tay, không đoán | Thận trọng đúng mức. Thiếu: tiền chưa khớp không vào sổ; hàng đợi không theo toà nhà; không có gợi ý ứng viên |
| 05 | Cọc là nợ phải trả, tất toán một bút toán | Mô hình kế toán đúng. Thiếu chứng từ tiền thật ở cả hai đầu và công nợ hư hại không có hoá đơn |
| 06 | Tự sinh VietQR, không gọi API ngoài | Tốt về riêng tư và độc lập. Chưa kiểm tra đầu vào (BIN 6 số, độ dài tài khoản); `tlv()` dùng `%02d` nên giá trị dài từ 100 byte trở lên tạo chuỗi sai định dạng (`…/domain/VietQrGenerator.java:24-27`) |
| 07 | Tự viết JWT/PBKDF2, không dùng Spring Security | Giảm phụ thuộc, dễ đọc, hợp với demo. Đổi lại mất toàn bộ phần đã được kiểm chứng của framework: mô hình mặc định đóng, CSRF/CORS chuẩn, giới hạn đăng nhập, thu hồi token. "Zero-dependency" chưa hoàn toàn đúng vì payload JWT dùng Jackson |

### 11.2 Quyết định ngầm (không có ADR)

| Quyết định | Lợi | Hại |
|---|---|---|
| Tiền là `long` VND | Chính xác tuyệt đối, đơn giản, hợp với đồng tiền không có đơn vị lẻ | Không mở rộng sang ngoại tệ; không kiểm tra tràn số |
| `ddl-auto: update` thay cho migration | Khởi động nhanh | Không kiểm soát được lược đồ; không thêm được ràng buộc; không tái lập được môi trường |
| Trả entity JPA thẳng ra JSON | Ít mã | Lộ mọi cột mới thêm; khoá cứng hợp đồng API vào lược đồ DB |
| Trạng thái, vai trò, loại sự kiện là chuỗi | Dễ thêm giá trị | Sai chính tả không bị trình biên dịch hay DB bắt |
| Một endpoint overview trả toàn bộ dữ liệu toà nhà | Frontend đơn giản | Không phân trang; mỗi thao tác tải lại toàn bộ hoá đơn + toàn bộ sổ cái; `lines` tải EAGER gây truy vấn N+1; bảng cân đối thử cộng lại từ đầu trong bộ nhớ mỗi lần gọi |
| Dùng chung một DB cho dev, integration test và E2E | Không cần Testcontainers | Dữ liệu test tích tụ; E2E không chạy lại được trên cùng DB |
| Một tổ chức, một toà nhà | Đủ cho demo | Muốn phục vụ nhiều chủ nhà phải thêm chiều sở hữu vào gần như mọi bảng và mọi truy vấn |
