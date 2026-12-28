# 01 — Báo cáo nghiệp vụ RentLedger

> Phân tích tại commit `c998e21`, ngày 2026-12-26. Đường dẫn trong báo cáo tính từ gốc dự án. Để gọn, tiền tố `apps/api/src/main/java/dev/rentledger/` được viết tắt là `…/` (ví dụ `…/service/BillingService.java:98`).

## 1. Bối cảnh và bài toán

Chủ nhà trọ, chung cư mini ở Việt Nam thường thu tiền hằng tháng gồm bốn khoản: tiền phòng, tiền điện theo công tơ phụ, tiền nước, và phí dịch vụ tính theo đầu người. Người thuê trả bằng chuyển khoản. Ba việc tốn công nhất là:

1. Tính tiền điện theo biểu giá bậc thang và tính tiền phòng cho tháng ở không trọn.
2. Biết khoản chuyển khoản nào là của phòng nào, tháng nào, đã đủ chưa.
3. Theo dõi tiền cọc, tiền trả thừa, và quyết toán khi người thuê trả phòng.

RentLedger giải ba việc đó bằng: bộ máy tính hoá đơn (`BillingEngine`), mã VietQR mang sẵn số tiền và mã tham chiếu để ngân hàng trả về trong nội dung chuyển khoản, webhook đối soát tự động, và một sổ cái kép 7 tài khoản ghi lại mọi biến động.

**Người dùng mục tiêu:** chủ nhà (LANDLORD), kế toán/quản lý (ACCOUNTANT), người thuê (TENANT).

**Giới hạn phạm vi thực tế trong mã:** hệ thống chỉ có dữ liệu do `DemoSeeder` tạo ra (`…/service/DemoSeeder.java:40-117`). Không có endpoint tạo/sửa toà nhà, tạo tài khoản kế toán hay chủ nhà, sửa hợp đồng, đổi giá thuê, đổi số người ở. Vì vậy hiện tại đây là bản trình diễn nghiệp vụ cho đúng một toà nhà.

## 2. Vai trò và ma trận quyền

Phân cấp vai trò được định nghĩa bằng số: TENANT = 1, ACCOUNTANT = 2, LANDLORD = 3 (`…/security/AuthCrypto.java:30-34`). `@RequireRole("X")` nghĩa là "X trở lên" (`…/security/AuthCrypto.java:49-54`, `…/security/AuthInterceptor.java:22-62`). Endpoint không gắn `@RequireRole` là công khai (`…/security/AuthInterceptor.java:34-36`).

Ký hiệu: ✔ được phép, ✖ bị chặn (403), — không cần đăng nhập.

| # | Hành động (endpoint) | Công khai | TENANT | ACCOUNTANT | LANDLORD | Nguồn |
|---|---|---|---|---|---|---|
| 1 | `GET /health` | — | ✔ | ✔ | ✔ | `…/web/RentLedgerController.java:73` |
| 2 | `POST /v1/auth/register` | — | ✔ | ✔ | ✔ | `…/security/AuthController.java:23` |
| 3 | `POST /v1/auth/login` | — | ✔ | ✔ | ✔ | `…/security/AuthController.java:35` |
| 4 | `POST /v1/auth/refresh` | — | ✔ | ✔ | ✔ | `…/security/AuthController.java:47` |
| 5 | `GET /v1/auth/me` | | ✔ | ✔ | ✔ | `…/security/AuthController.java:56-57` |
| 6 | `GET /v1/buildings` (mọi toà nhà, kèm số tài khoản ngân hàng) | | ✔ | ✔ | ✔ | `…/web/RentLedgerController.java:86-90` |
| 7 | `GET /v1/buildings/{id}/overview` | | ✔ (chỉ phòng trùng `unitCode`) | ✔ (toàn bộ) | ✔ (toàn bộ) | `:97-169` |
| 8 | `GET /v1/invoices/{id}` | | ✔ (chỉ phòng trùng `unitCode`) | ✔ | ✔ | `:171-184` |
| 9 | `POST /v1/invoices` — lập hoá đơn tháng | | ✖ | ✔ | ✔ | `:186-187` |
| 10 | `POST /v1/invoices/{id}/apply-credit` | | ✖ | ✔ | ✔ | `:212-213` |
| 11 | `POST /v1/invoices/{id}/apply-late-fee` | | ✖ | ✔ | ✔ | `:225-226` |
| 12 | `GET /v1/buildings/{id}/trial-balance` | | ✖ | ✔ | ✔ | `:278-279` |
| 13 | `GET /v1/buildings/{id}/ledger.csv` | | ✖ | ✔ | ✔ | `:284-285` |
| 14 | `GET /v1/webhooks/unmatched` | | ✖ | ✔ | ✔ | `:296-297` |
| 15 | `POST /v1/webhooks/{id}/manual-match` | | ✖ | ✔ | ✔ | `:302-303` |
| 16 | `POST /v1/webhooks/simulate` — giả lập báo có | | ✖ | ✔ | ✔ | `:345-346` |
| 17 | `GET /v1/audit-logs` | | ✖ | ✔ | ✔ | `…/security/AuthController.java:63-64` |
| 18 | `POST /v1/buildings/{id}/batch-bill` | | ✖ | ✖ | ✔ | `…/web/RentLedgerController.java:199-200` |
| 19 | `POST /v1/invoices/{id}/void` | | ✖ | ✖ | ✔ | `:238-239` |
| 20 | `POST /v1/leases` — tạo hợp đồng + nhận cọc | | ✖ | ✖ | ✔ | `:252-253` |
| 21 | `POST /v1/leases/{id}/settle-deposit` | | ✖ | ✖ | ✔ | `:263-264` |
| 22 | `POST /v1/webhooks/bank` | xác thực bằng chữ ký HMAC, không dùng JWT | | | | `:323-340` |

Ba điều cần lưu ý về ma trận này:

- **Không có chiều "toà nhà" trong phân quyền.** Mọi ACCOUNTANT/LANDLORD thao tác được trên mọi toà nhà; TENANT được lọc theo `unitCode` nhưng không theo toà nhà (`:107-109`), nên người thuê phòng `P302` thấy được `P302` của bất kỳ toà nào.
- **Vai trò TENANT tự cấp.** Đăng ký công khai luôn tạo TENANT và cho người đăng ký tự chọn `unitCode`, mặc định `P302` (`…/security/AuthService.java:78-79`). Xem SEC-01 ở báo cáo 04.
- **Giao diện chỉ ẩn nút, backend mới là nơi chặn.** Frontend dùng `canRole` (`apps/web/src/api.ts:11-14`) để ẩn tab; việc chặn thật nằm ở `AuthInterceptor`.

## 3. Mô hình miền

### 3.1 Thực thể

| Thực thể | Ý nghĩa nghiệp vụ | Thuộc tính đáng chú ý | Nguồn |
|---|---|---|---|
| `Building` | Toà nhà cho thuê; chứa tài khoản nhận tiền và bảng giá | `bankBin`, `bankAccountNo`, `useEvnProgressive`, `flatElecPriceVnd` (3.800), `waterPriceVnd` (25.000), `serviceFeePerPersonVnd` (150.000) | `…/entity/Building.java:20-42` |
| `UnitLease` | Hợp đồng thuê một phòng; đồng thời giữ số dư cọc và tín dụng của người thuê | `unitCode`, `occupants`, `monthlyRentVnd`, `securityDepositVnd`, `creditBalanceVnd`, `lastElecMeter`, `lastWaterMeter`, `active`, `status` | `…/entity/UnitLease.java:17-51` |
| `Invoice` | Hoá đơn tháng của một hợp đồng | `billingPeriod`, `referenceCode`, các khoản thành phần, `lateFeeVnd`, `creditAppliedVnd`, `totalAmountVnd`, `paidAmountVnd`, `status`, `vietqrPayload` | `…/entity/Invoice.java:17-96` |
| `JournalEntry` | Một bút toán (chứng từ) của sổ cái | `eventType`, `externalRef`, `invoiceId`, `postedAt` | `…/entity/JournalEntry.java:16-35` |
| `JournalLine` | Một dòng Nợ hoặc Có | `accountCode`, `accountName`, `debitVnd`, `creditVnd` | `…/entity/JournalLine.java:19-29` |
| `BankWebhookEvent` | Một giao dịch báo có từ ngân hàng | `externalTxId` (duy nhất), `amountVnd`, `rawMemo`, `extractedRefCode`, `matchedInvoiceId`, `outcome`, `overpaymentVnd` | `…/entity/BankWebhookEvent.java:16-47` |
| `AppUser` | Tài khoản đăng nhập | `email`, `role`, `unitCode` (phạm vi của TENANT) | `…/entity/AppUser.java:16-29` |
| `AuditLog` | Nhật ký thao tác của nhân sự | `actorEmail`, `action`, `resourceType`, `resourceId`, `detail` | `…/entity/AuditLog.java:14-30` |

Không có thực thể "phòng" (Unit) riêng: phòng chỉ là chuỗi `unitCode` nằm trên hợp đồng, hoá đơn và tài khoản người thuê. Không có thực thể "người thuê": tên và số điện thoại nằm thẳng trên `UnitLease`.

### 3.2 Sơ đồ quan hệ

Lưu ý: ngoại trừ `journal_lines.entry_id`, mọi quan hệ dưới đây chỉ là cột UUID trần, **không có khoá ngoại** trong ánh xạ JPA.

```mermaid
erDiagram
    BUILDING ||--o{ UNIT_LEASE : "building_id"
    BUILDING ||--o{ INVOICE : "building_id"
    BUILDING ||--o{ JOURNAL_ENTRY : "building_id"
    UNIT_LEASE ||--o{ INVOICE : "lease_id"
    INVOICE ||--o{ JOURNAL_ENTRY : "invoice_id (nullable)"
    JOURNAL_ENTRY ||--|{ JOURNAL_LINE : "entry_id (FK thật)"
    INVOICE ||--o{ BANK_WEBHOOK_EVENT : "matched_invoice_id (nullable)"
    APP_USER }o..o{ UNIT_LEASE : "khớp lỏng qua chuỗi unit_code"

    BUILDING {
        uuid id PK
        string name
        string bank_bin
        string bank_account_no
        boolean use_evn_progressive
        bigint water_price_vnd
        bigint service_fee_per_person_vnd
    }
    UNIT_LEASE {
        uuid id PK
        uuid building_id
        string unit_code
        string tenant_name
        int occupants
        bigint monthly_rent_vnd
        bigint security_deposit_vnd
        bigint credit_balance_vnd
        int last_elec_meter
        int last_water_meter
        string status
    }
    INVOICE {
        uuid id PK
        uuid lease_id
        string billing_period
        string reference_code UK
        bigint total_amount_vnd
        bigint paid_amount_vnd
        string status
    }
    JOURNAL_ENTRY {
        uuid id PK
        uuid building_id
        uuid invoice_id
        string event_type
        string external_ref
    }
    JOURNAL_LINE {
        uuid id PK
        uuid entry_id FK
        string account_code
        bigint debit_vnd
        bigint credit_vnd
    }
    BANK_WEBHOOK_EVENT {
        uuid id PK
        string external_tx_id UK
        bigint amount_vnd
        string outcome
        uuid matched_invoice_id
    }
    APP_USER {
        uuid id PK
        string email UK
        string role
        string unit_code
    }
```

### 3.3 Hệ thống tài khoản (7 tài khoản)

Định nghĩa tại `…/service/LedgerService.java:17-23`. Không có bảng danh mục tài khoản; mã và tên tài khoản được ghi lặp lại trên từng dòng bút toán.

| Mã | Tên trong mã | Loại | Số dư thông thường | Tương ứng gần nhất theo chế độ kế toán Việt Nam (tham khảo) |
|---|---|---|---|---|
| 1100 | Bank Operating Cash | Tài sản | Nợ | TK 112 — Tiền gửi ngân hàng |
| 1200 | Accounts Receivable | Tài sản | Nợ | TK 131 — Phải thu của khách hàng |
| 2100 | Tenant Advance Credit Liability | Nợ phải trả | Có | TK 131 dư Có / TK 3387 — Khách trả trước |
| 2200 | Tenant Security Deposit Liability | Nợ phải trả | Có | TK 344 — Nhận ký quỹ, ký cược |
| 4100 | Rental Revenue | Doanh thu | Có | TK 511 |
| 4200 | Utility & Service Revenue | Doanh thu | Có | TK 511 hoặc TK 3388 nếu là thu hộ |
| 4300 | Late Fee & Damage Recovery Revenue | Doanh thu | Có | TK 711 — Thu nhập khác |

### 3.4 Bảng định khoản theo sự kiện

Tôi đã cộng tay từng bút toán; tất cả đều cân theo đúng công thức ở cột cuối.

| `eventType` | Nợ | Có | Vì sao cân | Nguồn |
|---|---|---|---|---|
| `SECURITY_DEPOSIT_RECEIVED` | 1100: cọc | 2200: cọc | một số tiền hai vế | `…/service/LeaseService.java:92-100` |
| `INVOICE_ISSUED` | 1200: tổng hoá đơn | 4100: tiền phòng; 4200: điện + nước + dịch vụ | tổng = phòng + điện + nước + dịch vụ (`…/domain/BillingEngine.java:118`) | `…/service/BillingService.java:176-190` |
| `CREDIT_APPLIED` | 2100: số cấn trừ | 1200: số cấn trừ | một số tiền hai vế | `…/service/BillingService.java:279-287` |
| `LATE_FEE_ASSESSED` | 1200: phí | 4300: phí | một số tiền hai vế | `…/service/BillingService.java:320-328` |
| `INVOICE_VOIDED` | 4100: tiền phòng; 4200: điện + nước + dịch vụ; 4300: phí trễ đã cộng | 1200: `totalAmountVnd` | `totalAmountVnd` chỉ bị thay đổi bởi phí trễ hạn (`:311`) nên bằng đúng tổng ba dòng Nợ | `…/service/BillingService.java:363-380` |
| `PAYMENT_RECONCILED` / `OVERPAYMENT_CREDIT` / `MANUAL_RECONCILIATION` | 1100: số tiền chuyển | 1200: phần gạch nợ; 2100: phần thừa | thừa = số tiền − phần gạch nợ (`:176`) | `…/service/ReconciliationService.java:210-231` |
| `DEPOSIT_SETTLEMENT` | 2200: cọc; 2100: tín dụng; 1200: phần hư hại chưa thu được | 1200: phần công nợ được trừ; 4300: phí hư hại; 1100: tiền hoàn | Nợ = pool + (hư hại − phần hư hại trừ được); Có = công nợ trừ + hư hại + (pool − phần hư hại trừ được − công nợ trừ) = pool + hư hại − phần hư hại trừ được | `…/service/LeaseService.java:156-182` |

### 3.5 Thuật ngữ

| Thuật ngữ | Nghĩa trong dự án |
|---|---|
| Kỳ hoá đơn (`billingPeriod`) | Chuỗi `YYYY-MM`. Không được kiểm tra định dạng ở backend |
| Mã tham chiếu (`referenceCode`) | `RL` + `YYYYMM` + mã phòng (chỉ chữ số và chữ cái) + 4 ký tự hex ngẫu nhiên, ví dụ `RL202612P302A4F1` |
| Tín dụng trả trước (Advance Credit, TK 2100) | Tiền người thuê trả thừa, được giữ trên `UnitLease.creditBalanceVnd` để cấn trừ vào hoá đơn sau |
| Tiền cọc (Security Deposit, TK 2200) | Khoản ký cược, là nợ phải trả của chủ nhà cho đến khi tất toán |
| Pool tất toán | Cọc + tín dụng trả trước tại thời điểm trả phòng |
| Bút toán đảo (Credit Memo Reversal) | Bút toán ngược chiều với bút toán phát hành, dùng khi huỷ hoá đơn |
| UNMATCHED | Giao dịch báo có không tìm được hoá đơn, chờ kế toán ghép tay |
| Bảng cân đối thử (Trial Balance) | Tổng Nợ và tổng Có của mọi dòng bút toán theo toà nhà |
| EVN bậc thang | Biểu giá điện sinh hoạt luỹ tiến 6 bậc |

## 4. Quy trình nghiệp vụ

### 4.1 Tạo hợp đồng và nhận cọc

Chỉ LANDLORD. Các bước (`…/service/LeaseService.java:66-108`):

1. Kiểm tra toà nhà tồn tại; `unitCode`, `tenantName` không rỗng; `monthlyRentVnd > 0`.
2. Chuẩn hoá: `unitCode` viết hoa; `occupants` tối thiểu 1; cọc và chỉ số công tơ ban đầu không âm.
3. Lưu hợp đồng ở trạng thái `ACTIVE`.
4. Nếu cọc > 0, ghi bút toán Nợ 1100 / Có 2200. Hệ thống **giả định tiền cọc đã về tài khoản**; không có bước đối chiếu với giao dịch ngân hàng thật.
5. Ghi audit log (trừ khi tác nhân là `system`).

Không kiểm tra phòng đã có hợp đồng đang hiệu lực hay chưa.

### 4.2 Lập hoá đơn tháng

```mermaid
sequenceDiagram
    actor KT as Kế toán
    participant API as BillingService
    participant DB as PostgreSQL
    KT->>API: POST /v1/invoices (leaseId, kỳ, số ngày, chỉ số mới)
    API->>DB: SELECT unit_leases FOR UPDATE
    API->>API: Từ chối nếu lease không còn hiệu lực
    API->>DB: Đã có hoá đơn chưa huỷ cho (lease, kỳ)?
    DB-->>API: chưa có
    API->>API: Kiểm tra chỉ số mới >= chỉ số cũ
    API->>API: BillingEngine tính phòng, điện, nước, dịch vụ
    API->>API: Sinh mã RL và chuỗi VietQR
    API->>DB: INSERT invoices (UNPAID)
    API->>DB: UPDATE unit_leases (chỉ số công tơ mới)
    API->>DB: INSERT bút toán INVOICE_ISSUED
    opt autoApplyCredit và lease còn tín dụng
        API->>DB: Trừ credit, cộng paid, sinh lại QR
        API->>DB: INSERT bút toán CREDIT_APPLIED
    end
    API->>DB: INSERT audit_logs
    API-->>KT: 201 kèm hoá đơn
```

Nguồn: `…/service/BillingService.java:88-203`. Lập hàng loạt (`batchIssueInvoices`, `:205-230`) gọi lại đúng hàm này cho từng dòng trong cùng một transaction; một dòng lỗi làm hỏng cả lô.

### 4.3 Thu tiền qua webhook ngân hàng

```mermaid
sequenceDiagram
    participant NH as Ngân hàng / cổng báo có
    participant C as RentLedgerController
    participant R as ReconciliationService
    participant DB as PostgreSQL
    NH->>C: POST /v1/webhooks/bank + X-RentLedger-Signature
    C->>C: So khớp HMAC-SHA256 trên raw body
    alt chữ ký sai
        C-->>NH: 401
    else chữ ký đúng
        C->>R: reconcileBankTransfer(payload)
        R->>DB: pg_advisory_xact_lock(hashtext('tx:' + externalTxId))
        R->>DB: Tìm bank_webhook_events theo externalTxId
        alt đã có
            R-->>C: deduplicated = true, trả kết quả cũ
        else chưa có
            R->>R: Regex trích mã RL từ nội dung
            R->>DB: SELECT invoices theo mã FOR UPDATE
            alt không có hoá đơn hoặc đã VOIDED
                R->>DB: INSERT event outcome = UNMATCHED
            else có hoá đơn
                R->>DB: Cộng paid, đổi trạng thái, sinh lại QR nếu còn nợ
                opt trả thừa
                    R->>DB: SELECT unit_leases FOR UPDATE, cộng credit
                end
                R->>DB: INSERT bút toán Nợ 1100 / Có 1200 (+ Có 2100)
                R->>DB: INSERT event đã đối soát
            end
            R-->>C: kết quả
        end
        C-->>NH: 200
    end
```

Nguồn: `…/web/RentLedgerController.java:323-340`, `…/service/ReconciliationService.java:70-134`, `:169-252`.

### 4.4 Ghép tay giao dịch chưa khớp

1. Kế toán mở hàng đợi (`GET /v1/webhooks/unmatched` hoặc phần `unmatchedWebhooks` trong overview).
2. Chọn một hoá đơn đang mở và gọi `POST /v1/webhooks/{id}/manual-match`.
3. Hệ thống khoá sự kiện, kiểm tra còn `UNMATCHED`, khoá hoá đơn, từ chối nếu hoá đơn đã `VOIDED` (`…/service/ReconciliationService.java:140-152`).
4. Áp dụng tiền như luồng tự động, `eventType = MANUAL_RECONCILIATION`, `outcome = MANUALLY_RECONCILED`, ghi tên người ghép và audit log.

Hàng đợi là toàn cục, không lọc theo toà nhà (`:165-167`).

### 4.5 Phí trễ hạn

Kế toán bấm thủ công; không có ngày đến hạn trên hoá đơn và không có tác vụ nền nào tự tính. Hàm nhận số ngày trễ do người gọi cung cấp (giao diện luôn gửi 5, `apps/web/src/App.vue:146`). Có thể gọi nhiều lần trên cùng một hoá đơn; mỗi lần cộng dồn thêm phí (`…/service/BillingService.java:296-333`).

### 4.6 Huỷ hoá đơn

Chỉ LANDLORD, chỉ khi hoá đơn `UNPAID` và chưa nhận đồng nào (`…/service/BillingService.java:343`). Hệ thống đổi trạng thái sang `VOIDED`, hoàn chỉ số công tơ nếu hoá đơn này là lần đọc gần nhất (`:353-360`), và ghi bút toán đảo. Sau khi huỷ có thể lập lại hoá đơn cùng kỳ. Hoá đơn đã nhận tiền hoặc đã cấn trừ tín dụng thì không huỷ được và cũng không có luồng hoàn tiền/ghi giảm thay thế.

### 4.7 Tất toán cọc khi trả phòng

```mermaid
flowchart TD
    A["LANDLORD gọi settle-deposit với phí hư hại và ghi chú"] --> B["Khoá lease FOR UPDATE"]
    B --> C{"Lease còn ACTIVE?"}
    C -- "không" --> X["409: đã tất toán"]
    C -- "có" --> D["pool = cọc + tín dụng"]
    D --> E["Đọc các hoá đơn UNPAID / PARTIALLY_PAID, tính tổng còn nợ"]
    E --> F["Trừ phí hư hại trước: min(pool, hư hại)"]
    F --> G["Phần còn lại trừ công nợ hoá đơn"]
    G --> H["Phần dư cuối cùng = tiền mặt hoàn cho người thuê"]
    H --> I["Cập nhật paid và trạng thái từng hoá đơn"]
    I --> J["Ghi một bút toán DEPOSIT_SETTLEMENT"]
    J --> K["Lease: cọc = 0, tín dụng = 0, status = SETTLED"]
    K --> L["Ghi audit log, trả kết quả"]
```

Nguồn: `…/service/LeaseService.java:115-204`. Thứ tự ưu tiên là **hư hại trước, công nợ sau**. Nếu pool không đủ, phần hư hại thiếu được ghi Nợ 1200 nhưng không sinh hoá đơn nào tương ứng; phần công nợ thiếu vẫn nằm trên các hoá đơn mở của hợp đồng đã đóng.

## 5. Máy trạng thái

### 5.1 Hoá đơn

```mermaid
stateDiagram-v2
    [*] --> UNPAID: Lập hoá đơn
    UNPAID --> PARTIALLY_PAID: Thu một phần hoặc cấn trừ một phần
    UNPAID --> PAID: Thu đủ hoặc cấn trừ đủ
    UNPAID --> VOIDED: Huỷ khi chưa thu đồng nào
    PARTIALLY_PAID --> PARTIALLY_PAID: Thu thêm nhưng chưa đủ
    PARTIALLY_PAID --> PAID: Thu đủ phần còn lại
    PAID --> PAID: Tiền về thêm thành tín dụng 2100
    PAID --> [*]
    VOIDED --> [*]
```

Phí trễ hạn không đổi trạng thái (chỉ tăng `totalAmountVnd`), và bị chặn với `PAID`, `VOIDED`. Trạng thái là chuỗi tự do, không có enum hay ràng buộc CHECK (`…/entity/Invoice.java:80-81`).

### 5.2 Hợp đồng

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: Tạo hợp đồng
    ACTIVE --> SETTLED: Tất toán cọc
    SETTLED --> [*]
```

Hai trường `active` và `status` cùng mô tả một điều (`…/entity/UnitLease.java:44-48`) và luôn được đặt cùng nhau.

### 5.3 Giao dịch ngân hàng

```mermaid
stateDiagram-v2
    [*] --> RECONCILED_FULL: Khớp mã, trả vừa đủ
    [*] --> RECONCILED_PARTIAL: Khớp mã, trả thiếu
    [*] --> RECONCILED_OVERPAID: Khớp mã, trả thừa
    [*] --> UNMATCHED: Không trích được mã hoặc hoá đơn đã huỷ
    UNMATCHED --> MANUALLY_RECONCILED: Kế toán ghép tay
```

## 6. Danh mục quy tắc nghiệp vụ và bất biến

Cột "Test" chỉ ghi test có thật trong repo. "IT" là `apps/api/src/test/java/dev/rentledger/RentLedgerIntegrationIT.java`, "Stress" là `RentLedgerStressIT.java`, "Unit" là các file trong `apps/api/src/test/java/dev/rentledger/domain/` và `security/`.

| Mã | Quy tắc | Công thức / ngưỡng | Nơi hiện thực | Test |
|---|---|---|---|---|
| BR-01 | Mỗi hợp đồng chỉ có một hoá đơn chưa huỷ cho mỗi kỳ | so khớp chuỗi `(leaseId, billingPeriod)`, bỏ qua `VOIDED` | `…/service/BillingService.java:98-100` | IT `:149-163` (409) |
| BR-02 | Không lập hoá đơn cho hợp đồng đã tất toán | `lease.active == false` → 400 | `…/service/BillingService.java:92-94` | Không có |
| BR-03 | Chỉ số công tơ không được lùi | `new < last` → 400, cho cả điện và nước | `…/service/BillingService.java:102-107` | Không có |
| BR-04 | Tiền phòng tính theo ngày ở | `rent × ngàyỞ / ngàyTháng`, làm tròn HALF_UP tới 1.000 đ; ở đủ hoặc vượt số ngày tháng thì tính nguyên | `…/domain/BillingEngine.java:62-73` | Unit `BillingEngineTest.java:19-25` |
| BR-05 | Giá trị mặc định của số ngày | `daysInMonth ≤ 0 → 30`; `daysOccupied ≤ 0 → daysInMonth` | `…/service/BillingService.java:113-114` | Không có |
| BR-06 | Điện bậc thang 6 bậc | 50/50/100/100/100/còn lại kWh với giá 1.806 / 1.866 / 2.167 / 2.729 / 3.050 / 3.151 đ | `…/domain/BillingEngine.java:34-57` | Unit `:9-17` |
| BR-07 | Làm tròn tiền điện | Bậc thang: làm tròn tới 1.000 đ; giá cố định: không làm tròn | `…/domain/BillingEngine.java:106-114` | Unit `:27-49` |
| BR-08 | Tiền nước | `m³ × waterPriceVnd` của toà nhà | `…/domain/BillingEngine.java:116` | Unit `:27-49` (gián tiếp) |
| BR-09 | Phí dịch vụ theo đầu người | `max(1, occupants) × serviceFeePerPersonVnd` | `…/domain/BillingEngine.java:117` | Unit `:27-49` (gián tiếp) |
| BR-10 | Cấu trúc mã tham chiếu | `RL` + kỳ bỏ dấu gạch + mã phòng lọc `[A-Za-z0-9]` + 4 hex; phía đọc dùng regex `\b(RL\d{6}[A-Z0-9]{4,12})\b` | `…/service/BillingService.java:129-132`, `…/domain/VietQrGenerator.java:20` | Unit `VietQrGeneratorTest.java:26-33` (chỉ phía đọc) |
| BR-11 | Phát hành hoá đơn ghi nhận doanh thu ngay | Nợ 1200 / Có 4100, Có 4200 | `…/service/BillingService.java:176-190` | IT (chỉ kiểm tra tổng Nợ = Có) |
| BR-12 | Tự cấn trừ tín dụng khi lập hoá đơn | `min(cònNợ, credit)`; bật khi `autoApplyCredit` là `null` hoặc `true` | `…/service/BillingService.java:193-196`, `:256-290` | IT `:195-215` |
| BR-13 | Cấn trừ tín dụng thủ công | Chỉ khi hoá đơn chưa `PAID`/`VOIDED` và `credit > 0`, ngược lại 409 | `…/service/BillingService.java:235-254` | Không có |
| BR-14 | Mức phí trễ hạn | `1% × min(ngàyTrễ, 10)` trên số còn nợ, làm tròn 1.000 đ, **sàn 50.000 đ**; `ngàyTrễ < 1` bị ép thành 1; có thể truyền `customFeeVnd` thay thế | `…/domain/BillingEngine.java:78-88`, `…/service/BillingService.java:303-305` | Unit `:51-57`; IT `:279-286` (chỉ kiểm tra > 0) |
| BR-15 | Phí trễ hạn cộng vào hoá đơn | tăng `lateFeeVnd`, `totalAmountVnd`; sinh lại QR; Nợ 1200 / Có 4300 | `…/service/BillingService.java:310-328` | IT `:279-286` |
| BR-16 | Điều kiện huỷ hoá đơn | `status == UNPAID` và `paidAmountVnd == 0`; ghi bút toán đảo; hoàn công tơ có điều kiện | `…/service/BillingService.java:343-380` | IT `:288-295` |
| BR-17 | Webhook phải có chữ ký hợp lệ | header `X-RentLedger-Signature: sha256=<hex HMAC-SHA256 của raw body>`, so sánh thời gian hằng | `…/web/RentLedgerController.java:328-331`, `…/domain/VietQrGenerator.java:103-123` | Unit `VietQrGeneratorTest.java:35-44`; IT `:165-176` |
| BR-18 | Dữ liệu webhook tối thiểu | `externalTxId` không rỗng, `amountVnd > 0` | `…/service/ReconciliationService.java:72-77` | Không có |
| BR-19 | Mỗi giao dịch ngân hàng xử lý đúng một lần | advisory lock theo `externalTxId` + tra cứu trước khi ghi + chỉ mục unique | `…/service/ReconciliationService.java:80-108`, `…/entity/BankWebhookEvent.java:9,16` | Stress `:47-125` |
| BR-20 | Không khớp thì không ghi sổ | Không trích được mã, không có hoá đơn, hoặc hoá đơn `VOIDED` → `UNMATCHED`, không có bút toán | `…/service/ReconciliationService.java:111-131` | IT `:217-230` |
| BR-21 | Phân bổ tiền về | `gạchNợ = min(cònNợ, sốTiền)`; `thừa = sốTiền − gạchNợ` cộng vào `creditBalanceVnd` | `…/service/ReconciliationService.java:174-207` | IT `:178-193`; Stress `:128-215` |
| BR-22 | Định khoản thu tiền | Nợ 1100 toàn bộ / Có 1200 phần gạch nợ / Có 2100 phần thừa | `…/service/ReconciliationService.java:210-231` | Stress (chỉ kiểm tra cân tổng) |
| BR-23 | Trả một phần thì sinh lại QR | QR mới mang số còn nợ, giữ nguyên mã tham chiếu | `…/service/ReconciliationService.java:190-198` | E2E `apps/web/tests/rentledger.e2e.ts:74-79` |
| BR-24 | Ghép tay chỉ một lần | sự kiện phải còn `UNMATCHED`; hoá đơn không `VOIDED`; lần hai trả 409 | `…/service/ReconciliationService.java:140-152` | IT `:244-260` |
| BR-25 | Điều kiện tạo hợp đồng | toà nhà tồn tại; `unitCode`, `tenantName` khác rỗng; `monthlyRentVnd > 0` | `…/service/LeaseService.java:68-76` | Không có (chỉ đường thành công) |
| BR-26 | Nhận cọc là nợ phải trả | Nợ 1100 / Có 2200 khi cọc > 0 | `…/service/LeaseService.java:92-101` | IT (gián tiếp) |
| BR-27 | Thứ tự trừ khi tất toán | hư hại → công nợ hoá đơn → hoàn tiền; chỉ tất toán một lần | `…/service/LeaseService.java:119-137` | IT `:297-308`; test component `apps/web/tests/components.test.ts:141-169` (chỉ phần xem trước) |
| BR-28 | Bút toán phải cân và khác 0 | `ΣNợ == ΣCó` và `ΣNợ > 0`, ngược lại ném `IllegalStateException` | `…/service/LedgerService.java:34-42` | Unit `LedgerInvariantTest.java:15-31` |
| BR-29 | Cách tính số dư tài khoản | mã bắt đầu bằng `1`: Nợ − Có; còn lại: Có − Nợ | `…/service/LedgerService.java:74` | Không có |
| BR-30 | Phân cấp vai trò và phạm vi người thuê | TENANT < ACCOUNTANT < LANDLORD; TENANT chỉ xem hoá đơn có `unitCode` trùng (không phân biệt hoa thường) | `…/security/AuthCrypto.java:30-54`, `…/web/RentLedgerController.java:106-109`, `:180` | Unit `AuthCryptoTest.java:54-62`; IT `:47-94` |
| BR-31 | Phiên đăng nhập | access token 3.600 giây; refresh token 7 ngày; mật khẩu đăng ký tối thiểu 6 ký tự | `…/security/AuthService.java:17-18`, `…/security/AuthController.java:25` | Unit `AuthCryptoTest.java:19-52` (chỉ ký và hết hạn) |

**Bất biến ngầm mà mã không kiểm tra:** số dư TK 1200 trên sổ cái phải bằng tổng số còn nợ của các hoá đơn; số dư TK 2100 phải bằng tổng `creditBalanceVnd`; số dư TK 2200 phải bằng tổng `securityDepositVnd`. Không có test hay endpoint nào đối chiếu sổ cái với các số dư này. Bảng cân đối thử chỉ chứng minh tổng Nợ bằng tổng Có, điều vốn đã đúng do BR-28.

## 7. Công thức và ví dụ tính tay

Các con số dưới đây tôi đã tự tính tay, sau đó đối chiếu bằng cách biên dịch lại `BillingEngine.java` và `VietQrGenerator.java` và chạy; kết quả trùng khớp.

### 7.1 Điện bậc thang — phòng P101 trong dữ liệu mẫu

Chỉ số cũ 1.200, mới 1.465 → tiêu thụ 265 kWh (`…/service/DemoSeeder.java:65`).

| Bậc | Khoảng | kWh tính | Đơn giá | Thành tiền |
|---|---|---|---|---|
| 1 | 0–50 | 50 | 1.806 | 90.300 |
| 2 | 51–100 | 50 | 1.866 | 93.300 |
| 3 | 101–200 | 100 | 2.167 | 216.700 |
| 4 | 201–300 | 65 | 2.729 | 177.385 |
| | | **265** | | **577.685** |

Làm tròn tới 1.000 đ: **578.000 đ**. Bảng chi tiết bậc lưu trong `elec_breakdown_json` vẫn cộng ra 577.685, lệch 315 đ so với số tiền ghi trên hoá đơn.

Trường hợp chạm bậc 6 (430 kWh, phòng P302): 90.300 + 93.300 + 216.700 + 272.900 + 305.000 + 30 × 3.151 (94.530) = 1.072.730 → **1.073.000 đ**.

### 7.2 Hoá đơn đầy đủ — P101, kỳ 2026-12

| Khoản | Cách tính | Số tiền |
|---|---|---|
| Tiền phòng | 4.200.000, ở đủ 30/30 ngày | 4.200.000 |
| Điện | mục 7.1 | 578.000 |
| Nước | (89 − 80) = 9 m³ × 25.000 | 225.000 |
| Dịch vụ | 2 người × 150.000 | 300.000 |
| **Tổng** | | **5.303.000** |

Bút toán: Nợ 1200 5.303.000 / Có 4100 4.200.000, Có 4200 1.103.000.

### 7.3 Tiền phòng tháng lẻ

- P301: 3.800.000 × 18 / 30 = 2.280.000 (chia hết).
- 4.000.000 × 11 / 31 = 1.419.354,84 → làm tròn tới 1.000 → **1.419.000**.

### 7.4 Phí trễ hạn

| Còn nợ | Ngày trễ | Tính | Kết quả |
|---|---|---|---|
| 5.000.000 | 5 | 5% = 250.000 | 250.000 |
| 5.000.000 | 25 | chặn ở 10% = 500.000 | 500.000 |
| 2.000.000 | 1 | 1% = 20.000, nhỏ hơn sàn | 50.000 |
| 30.000 | 1 | 1% = 300 → làm tròn 0, áp sàn | **50.000 (lớn hơn cả số nợ)** |

### 7.5 Phân bổ 12 khoản trả góp đồng thời

Hoá đơn 4.500.000; 12 giao dịch, mỗi giao dịch 500.000 (đúng kịch bản stress test). Chín giao dịch đầu gạch nợ đủ 4.500.000, ba giao dịch sau thành tín dụng 1.500.000. Thứ tự nào đến trước không quan trọng vì các giao dịch xếp hàng trên khoá hàng của hoá đơn.

### 7.6 Tất toán cọc

**Trường hợp đủ pool** (đúng số liệu của test component): cọc 5.000.000, tín dụng 300.000, hư hại 200.000, công nợ 1.698.000.

- pool = 5.300.000
- trừ hư hại 200.000 → còn 5.100.000
- trừ công nợ 1.698.000 → còn 3.402.000 = tiền hoàn
- Bút toán: Nợ 2200 5.000.000, Nợ 2100 300.000 / Có 4300 200.000, Có 1200 1.698.000, Có 1100 3.402.000. Hai vế đều 5.300.000.

**Trường hợp thiếu pool:** cọc 1.000.000, không có tín dụng, hư hại 1.500.000, công nợ 2.000.000.

- trừ hư hại được 1.000.000, pool hết
- hư hại còn thiếu 500.000; công nợ còn nguyên 2.000.000; tiền hoàn 0
- Bút toán: Nợ 2200 1.000.000, Nợ 1200 500.000 / Có 4300 1.500.000. Hai vế đều 1.500.000.
- Kết quả trả về `remainingBalanceOwedByTenantVnd` = 2.500.000. Khoản 500.000 trên TK 1200 không gắn với hoá đơn nào.

### 7.7 Chuỗi VietQR

Đầu vào: BIN `970422`, tài khoản `0988123456789`, số tiền 4.850.000, mã `RL202612P302A4F1`. Kết quả chạy thật:

```
00020101021238570010A00000072701270006970422011309881234567890208QRIBFTTA5303704540748500005802VN62200816RL202612P302A4F1630428CD
```

| Tag | Độ dài | Giá trị | Ý nghĩa |
|---|---|---|---|
| 00 | 02 | `01` | Phiên bản payload |
| 01 | 02 | `12` | QR động (dùng một lần) |
| 38 | 57 | (lồng) | Thông tin tài khoản thụ hưởng |
| 38 › 00 | 10 | `A000000727` | AID của NAPAS |
| 38 › 01 | 27 | (lồng) | Tổ chức thụ hưởng |
| 38 › 01 › 00 | 06 | `970422` | BIN ngân hàng |
| 38 › 01 › 01 | 13 | `0988123456789` | Số tài khoản |
| 38 › 02 | 08 | `QRIBFTTA` | Chuyển nhanh tới tài khoản |
| 53 | 03 | `704` | Mã tiền tệ VND |
| 54 | 07 | `4850000` | Số tiền |
| 58 | 02 | `VN` | Quốc gia |
| 62 | 20 | (lồng) | Dữ liệu bổ sung |
| 62 › 08 | 16 | `RL202612P302A4F1` | Nội dung chuyển khoản |
| 63 | 04 | `28CD` | CRC-16/CCITT-FALSE trên toàn bộ chuỗi tới hết `6304` |

Kiểm tra độ dài tag 38: 14 + (4 + 27) + 12 = 57. Kiểm tra thuật toán CRC (đa thức 0x1021, giá trị đầu 0xFFFF, không đảo bit) bằng vector chuẩn: chuỗi `123456789` cho `29B1`, đúng giá trị kiểm tra của CRC-16/CCITT-FALSE.

### 7.8 Bảng cân đối thử kỳ vọng ngay sau khi seed

Tính tay từ `DemoSeeder` (chưa chạy trên DB thật):

| TK | Nợ | Có | Diễn giải |
|---|---|---|---|
| 1100 | 37.305.000 | 0 | cọc 25.500.000 + thu P101 5.303.000 + P102 4.002.000 + P201 2.500.000 |
| 1200 | 30.611.000 | 11.805.000 | sáu hoá đơn; đã thu 11.805.000; còn 18.806.000 |
| 2200 | 0 | 25.500.000 | sáu khoản cọc |
| 4100 | 0 | 23.980.000 | tiền phòng (P301 tính 18/30 ngày) |
| 4200 | 0 | 6.631.000 | điện + nước + dịch vụ |
| **Tổng** | **67.916.000** | **67.916.000** | |

Khoản chuyển 1.200.000 đ `FT202612UNMATCHED01` không xuất hiện ở đâu trên sổ cái. TK 2100 và 4300 chưa có phát sinh.

## 8. Phần nghiệp vụ còn thiếu hoặc chưa đúng với thực tế

Các nhận xét về quy định pháp luật và giá điện dưới đây dựa trên hiểu biết của người phân tích, **chưa đối chiếu được với văn bản gốc trong phiên làm việc này** (không truy cập mạng); cần kiểm chứng trước khi sửa mã.

| # | Vấn đề | Vì sao quan trọng | Dẫn chứng |
|---|---|---|---|
| 1 | **Bảng giá điện cố định trong mã, không có ngày hiệu lực.** Sáu mức giá trong mã trùng với biểu giá bán lẻ điện sinh hoạt áp dụng từ tháng 11/2023. Theo hiểu biết của tôi, biểu giá đã được điều chỉnh ít nhất hai lần sau đó (tháng 10/2024 và tháng 5/2025), trong khi dữ liệu mẫu lập hoá đơn cho kỳ 2026-12 | Hoá đơn tính thiếu tiền điện; mỗi lần đổi giá phải sửa mã và build lại; không tính lại được hoá đơn cũ theo giá cũ | `…/domain/BillingEngine.java:34-41` |
| 2 | **Không có thuế GTGT trên tiền điện.** Giá EVN công bố là giá chưa thuế | Tổng thu hộ không khớp hoá đơn điện thực tế | `…/domain/BillingEngine.java:108-109` |
| 3 | **Không xử lý định mức theo hộ và theo số ngày.** Quy định về giá điện cho người thuê nhà có các trường hợp riêng (áp một mức giá cho toàn bộ sản lượng khi không kê khai được số người; cứ một số người thì tính một định mức hộ; định mức bậc thang chia theo số ngày khi kỳ ghi chỉ số không trọn tháng). Mã chỉ có "một công tơ = một hộ, trọn tháng" | Người thuê ở 18/30 ngày vẫn hưởng đủ 50 kWh bậc 1; phòng 4 người chịu giá bậc cao sớm hơn quy định | `…/domain/BillingEngine.java:45-57` |
| 4 | **Hoá đơn không có ngày đến hạn.** "Trễ hạn" hoàn toàn do người bấm tự khai | Không tự động nhắc nợ, không tính được tuổi nợ, phí trễ hạn có thể áp tuỳ tiện và áp nhiều lần | `…/entity/Invoice.java` (không có trường), `…/service/BillingService.java:296-333` |
| 5 | **Mức phí trễ hạn 1%/ngày và sàn 50.000 đ.** Tương đương 365%/năm nếu không có trần 10%; sàn có thể vượt cả số nợ gốc (mục 7.4) | Rủi ro pháp lý về mức phạt vi phạm; gây tranh chấp với người thuê. Cần tư vấn pháp lý và cho cấu hình theo hợp đồng | `…/domain/BillingEngine.java:78-88` |
| 6 | **Tiền về chưa khớp không được ghi sổ.** Tiền đã nằm trong tài khoản ngân hàng nhưng TK 1100 không tăng cho đến khi kế toán ghép tay | Số dư tiền trên sổ lệch so với sao kê; thông lệ là ghi vào tài khoản treo (tiền nhận chưa xác định) rồi phân loại lại | `…/service/ReconciliationService.java:123-131` |
| 7 | **Điện, nước ghi nhận là doanh thu.** Nếu chủ nhà chỉ thu hộ theo giá gốc thì đây là khoản phải trả cho bên cung cấp, không phải doanh thu; hệ thống cũng không có tài khoản chi phí hay công nợ nhà cung cấp | Báo cáo doanh thu bị thổi phồng, ảnh hưởng tính thuế khoán/thuế cho thuê tài sản | `…/service/BillingService.java:186-189` |
| 8 | **Nhận cọc và hoàn cọc là giả định.** Tạo hợp đồng là ghi Nợ 1100 ngay; tất toán là ghi Có 1100 ngay; không có giao dịch ngân hàng nào chứng minh | Sổ tiền có thể sai mà không ai biết; không có luồng "chờ hoàn tiền" | `…/service/LeaseService.java:92-100`, `:178-180` |
| 9 | **Không hoàn được tín dụng và không huỷ được hoá đơn đã thu tiền.** Tiền thừa chỉ có hai lối ra: cấn trừ hoá đơn sau hoặc đợi tất toán. Tiền thừa về sau khi hợp đồng đã tất toán thì kẹt vĩnh viễn | Phát sinh thực tế rất thường gặp (chuyển nhầm, chuyển hai lần) | `…/service/ReconciliationService.java:202-207`, `…/service/BillingService.java:343` |
| 10 | **Một phòng có thể có nhiều hợp đồng đang hiệu lực**; không có thực thể phòng, không có lịch sử thay đổi giá thuê, số người ở | Lập hoá đơn nhầm, phí dịch vụ sai khi thêm bớt người | `…/service/LeaseService.java:67-90` |
| 11 | **Khoản hư hại vượt cọc trở thành công nợ "mồ côi".** Ghi Nợ 1200 nhưng không có hoá đơn hay mã QR để người thuê trả | Không thu hồi được qua hệ thống; số dư 1200 lệch khỏi tổng hoá đơn | `…/service/LeaseService.java:169-171` |
| 12 | **Webhook không nhận diện tài khoản thụ hưởng và chiều giao dịch.** Payload chỉ có mã giao dịch, mã ngân hàng, số tiền, nội dung | Không phân biệt được tiền vào hay tiền ra, không biết tiền về tài khoản của toà nhà nào; định dạng và cách xác thực (header HMAC tự định nghĩa) không khớp với bất kỳ cổng báo có thực tế nào mà không có lớp chuyển đổi | `…/service/ReconciliationService.java:25-30` |
| 13 | **Không có kỳ kế toán, khoá sổ, số dư đầu kỳ, báo cáo lãi lỗ.** Bảng cân đối thử cộng toàn bộ lịch sử | Chưa dùng được làm sổ kế toán thật | `…/service/LedgerService.java:49-79` |
| 14 | **Số ngày trong tháng do người dùng nhập, giao diện cố định là 30.** Không suy ra từ `billingPeriod` | Tháng 31 ngày hoặc tháng 2 tính sai tỷ lệ | `apps/web/src/App.vue:181`, `…/service/BillingService.java:113` |
| 15 | **Thiếu các chức năng vận hành cơ bản:** quản lý toà nhà, quản lý người dùng, sửa/gia hạn hợp đồng, thông báo cho người thuê (Zalo/SMS/email), xuất hoá đơn PDF | Không dùng được ngoài kịch bản demo | Không có endpoint tương ứng trong `…/web/RentLedgerController.java` |
