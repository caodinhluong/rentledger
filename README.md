# RentLedger v2.0

**FinTech Apartment Billing, 7-Account Double-Entry Accounting & VietQR Auto-Reconciliation Engine — Java 21 + Spring Boot 3.4 + PostgreSQL 16 + Vue 3 / Pinia.**

RentLedger automates residential apartment billing in Vietnam using an immutable 7-account double-entry general ledger (`SUM(DR) == SUM(CR)`), official **EVN 6-tier progressive electricity calculations**, mid-month occupancy proration, **spec-compliant EMVCo/NAPAS 247 VietQR generation (CRC-16/CCITT-FALSE)**, **advisory-lock idempotent HMAC-SHA256 bank webhook reconciliation**, **manual reconciliation queues** for unmatched transfers, **automatic Account `2100` advance credit offsetting**, **immutable invoice void reversals**, and **Account `2200` security deposit move-out settlements**.

---

## Key Engineering Highlights (v2.0)

- **3-Tier FinTech RBAC & Tenant Unit Isolation (`PBKDF2WithHmacSHA256` + HS256 JWT):** Zero-dependency JDK 21 cryptography with role hierarchy (`TENANT < ACCOUNTANT < LANDLORD`). Tenants see **only** their assigned apartment unit (`P302`) and dynamic VietQR (`403 Forbidden` on any other unit), while Accountants and Landlords operate billing, reconciliation, deposits, reversals, and audit logs.
- **7-Account Immutable Double-Entry General Ledger (`LedgerService.java`):** Enforces `SUM(Debits) == SUM(Credits)` on every transaction across `1100 Bank Cash`, `1200 Accounts Receivable`, `2100 Tenant Advance Credit`, `2200 Security Deposit Liability`, `4100 Rental Revenue`, `4200 Utility & Service Revenue`, and `4300 Late Fee & Damage Recovery Revenue`, with live Trial Balance verification and RFC-4180 CSV General Ledger export.
- **Advisory-Lock + Pessimistic-Write Bank Reconciliation (`ReconciliationService.java`):** Verifies constant-time **HMAC-SHA256** (`X-RentLedger-Signature`), acquires `pg_advisory_xact_lock(hashtext(externalTxId))` to serialize simultaneous duplicate replays cleanly without 500 errors, locks `Invoice` and `UnitLease` with `PESSIMISTIC_WRITE`, regenerates VietQR after partial payments, credits overpayments to Account `2100`, and routes missing-memo transfers to the **Manual Reconciliation Queue**.
- **Automatic Credit Offset (`2100`), Immutable Void Reversals & Move-Out Deposit Settlement (`2200`):**
  - Issuing next month's invoice automatically offsets `UnitLease.creditBalanceVnd` (`DR 2100 / CR 1200`) and recalculates the net VietQR.
  - Voiding an unpaid invoice never deletes history — it posts an offsetting **Credit Memo Reversal** (`DR 4100/4200/4300 / CR 1200`) and rolls back meter readings cleanly.
  - Move-out settlement (`POST /v1/leases/{id}/settle-deposit`) atomically releases Account `2200` Deposit + Account `2100` Credit, deducts open AR + damage fees, and posts exact tenant cash refund (`CR 1100`) in one balanced entry.
- **Vietnam EVN 6-Tier Progressive Tariff + Late Fee Engine (`BillingEngine.java`):** Exact `BigDecimal` math across all 6 EVN brackets (`0–50` to `401+ kWh`), mid-month proration rounded to 1,000 VND, and overdue late fees (`1%/day` capped at `10%`, `50k VND` floor).
- **Vue 3 + Pinia 5-Tab FinTech Workbench:** Canvas VietQR rendering, EVN breakdown inspector, Unmatched Reconciliation Queue, Lease/Deposit Settlement calculator with live refund preview, 7-account Trial Balance & Audit Trail, and 1-click Bank Webhook Simulator.

---

## Architecture

```mermaid
flowchart LR
    Vue["Vue 3 + Pinia Workbench<br/>(5 Tabs · RBAC · Canvas VietQR · Queue)"] -->|"JWT Bearer REST"| API["Java 21 + Spring Boot 3.4<br/>(RBAC · Billing · Double-Entry · VietQR)"]
    Bank["Bank / SePay Webhook"] -->|"HMAC-SHA256 POST /v1/webhooks/bank"| API
    API -->|"pg_advisory_xact_lock (externalTxId)<br/>PESSIMISTIC_WRITE (Invoice & Lease)<br/>SUM(DR) == SUM(CR)"| PG[("PostgreSQL 16<br/>Accounts 1100..4300")]
    API -->|"CSV GL Export & Audit Trail"| GL["Trial Balance & General Ledger"]
```

FinTech Architectural Decision Records (ADR-01 → ADR-07) live in [docs/architecture.md](docs/architecture.md).

---

## Quickstart (1 Command)

```bash
cp .env.example .env
docker compose up --build
```

- **Vue 3 Billing & Ledger Dashboard:** http://localhost:5174
- **Java 21 Spring Boot Swagger UI:** http://localhost:8081/docs
- **Health Diagnostics:** http://localhost:8081/health

### Seeded Demo RBAC Accounts (1-Click Sign-In on Login Screen)

| Role | Email | Password | Permissions |
|---|---|---|---|
| **Landlord** | `landlord@rentledger.dev` | `rentledger123` | Full access: Leases, Deposit Settlements (`2200`), Void Reversals, Batch Billing, Audit Logs |
| **Accountant** | `accountant@rentledger.dev` | `rentledger123` | Issue EVN Bills, Apply Credit (`2100`), Late Fees, Manual Reconciliation Queue, GL CSV Export |
| **Tenant (P302)** | `tenant@rentledger.dev` | `rentledger123` | Strictly isolated read-only portal for Unit `P302` invoices & live VietQR |

Demo building **`Sunrise Residence Hung Yen`** (6 leases with Account `2200` security deposits, paid/partial/prorated/EVN Tier-6 invoices, and 1 seeded `UNMATCHED` bank transfer ready in the Reconciliation Queue) auto-seeds with a balanced Trial Balance on startup.

---

## 5-Layer Testing Pyramid & Verified Results

| Layer | Scope & Stack | Command | Verified Result |
|---|---|---|---|
| **Layer 1: Unit** | Java 21 JUnit 5 + **JaCoCo Coverage** (`BillingEngine`, `VietQrGenerator`, `AuthCrypto`, `LedgerInvariant`, `CsvExportEngine`) | `make test-java` | **12/12 PASS** (`dev.rentledger.domain`: **98.0%** instruction coverage, `731/746`) |
| **Layer 2: Component** | Vue 3 + Pinia + `@vue/test-utils` + happy-dom (`AuthGate`, `ReconciliationQueue`, `LeasesDepositView`) | `make test-web` | **3/3 PASS** (JWT login, manual webhook match, move-out deposit settlement math & RBAC guard) |
| **Layer 3: Real Postgres Integration** | `@SpringBootTest` + Real PostgreSQL 16 (`RentLedgerIntegrationIT`) | `make test-java-all` | **2/2 PASS** (Tenant P302 isolation, Deposit `2200`, EVN + duplicate `409`, HMAC, Overpay → Auto-Credit `2100`, Unmatched → Manual Match `409`, Late Fee, Void Reversal, Move-Out Settlement, CSV, `DR == CR`) |
| **Layer 4: FinTech Concurrency Stress** | `@SpringBootTest` + Real PostgreSQL 16 (`RentLedgerStressIT`) | Included in `make test-java-all` | **2/2 PASS** (`0.947s`: **20 parallel duplicate replays** → exact `1` processed + `19` deduplicated; **12 concurrent 500k partial payments** on `4.5M` bill → exact `4.5M` PAID + `1.5M` Account `2100` credit + `DR == CR`) |
| **Layer 5: Real Browser E2E** | Full stack (Postgres 16 + Java 21 JAR + Vue 3 Preview) + Playwright Chromium | `make test-e2e` | **3/3 Journeys PASS** (Tenant P302 isolation → Landlord EVN bill, VietQR, Partial, Overpay `2100`, Replay Dedup → Unmatched Manual Match, Void Reversal JE, Balanced Trial Balance & CSV) |

---

## API Reference (v2.0)

| Method & Path | Role / Guard | Purpose |
|---|---|---|
| `GET /health` | Public | Health check (Java version, building & invoice counts) |
| `POST /v1/auth/login`, `/register`, `/refresh` | Public | PBKDF2 + HS256 JWT authentication |
| `GET /v1/auth/me` | Tenant+ | Current authenticated principal & unit scope |
| `GET /v1/buildings`, `/v1/buildings/{id}/overview` | Tenant+ (Scoped) | Role-aware building overview (Tenants see only their own unit) |
| `GET /v1/invoices/{id}` | Tenant+ (Unit Check) | Fetch invoice details (blocks cross-unit access with `403`) |
| `POST /v1/invoices` | Accountant+ | Issue EVN monthly invoice + auto-apply Account `2100` credit |
| `POST /v1/buildings/{id}/batch-bill` | Landlord | Batch issue invoices across multiple active leases |
| `POST /v1/invoices/{id}/apply-credit` | Accountant+ | Offset invoice AR using Tenant Advance Credit (`DR 2100 / CR 1200`) |
| `POST /v1/invoices/{id}/apply-late-fee` | Accountant+ | Assess overdue late fee (`DR 1200 / CR 4300`) & regenerate VietQR |
| `POST /v1/invoices/{id}/void` | Landlord | Immutable Credit Memo Reversal (`DR 4100/4200/4300 / CR 1200`) |
| `POST /v1/leases`, `POST /v1/leases/{id}/settle-deposit` | Landlord | Onboard lease + Security Deposit (`2200`) & move-out settlement |
| `POST /v1/webhooks/bank` | HMAC-SHA256 | Production bank/SePay auto-reconciliation endpoint |
| `GET /v1/webhooks/unmatched`, `POST /v1/webhooks/{id}/manual-match` | Accountant+ | Inspect & manually match missing-memo transfers |
| `GET /v1/buildings/{id}/trial-balance`, `/ledger.csv` | Accountant+ | Live 7-account Trial Balance proof & RFC-4180 CSV General Ledger |
| `GET /v1/audit-logs` | Accountant+ | Governance audit trail |

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend & FinTech Core | Java 21, Spring Boot 3.4, Spring Data JPA, SpringDoc OpenAPI, JUnit 5, JaCoCo |
| Frontend | Vue 3 (`<script setup>`), Pinia, Vite 6, TypeScript, Tailwind CSS v4, `qrcode` |
| Data & Infra | PostgreSQL 16 (`pg_advisory_xact_lock` + `PESSIMISTIC_WRITE`), Redis 7, Docker Compose, GitHub Actions (5-Layer CI) |
