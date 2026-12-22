# RentLedger

**FinTech Apartment Billing & VietQR Auto-Reconciliation Engine — Java 21 + Spring Boot 3.4 + Vue 3 + Double-Entry Accounting Ledger.**

RentLedger automates residential apartment billing in Vietnam using an immutable double-entry ledger, official **EVN 6-tier progressive electricity calculations**, mid-month move-in/move-out proration, **spec-compliant EMVCo/NAPAS 247 VietQR generation (CRC-16/CCITT-FALSE)**, and **idempotent HMAC-verified bank webhook auto-reconciliation** handling exact, partial, overpayment, duplicate replay, and unmatched transfers.

---

## Key Engineering Highlights

- **Vietnam EVN 6-Tier Progressive Tariff + Proration Engine (`BillingEngine.java`):** Computes exact `BigDecimal` progressive electricity tiers (`0–50`, `51–100`, `101–200`, `201–300`, `301–400`, `401+ kWh`), mid-month rent proration rounded to nearest 1,000 VND, water usage, and per-occupant building service fees.
- **EMVCo / NAPAS 247 VietQR Payload & CRC-16/CCITT-FALSE (`VietQrGenerator.java`):** Serializes valid dynamic TLV QR strings (`000201010212...5303704...6304<CRC>`) embedding bank BIN, account number, exact amount due, and canonical reference code (`RL202612P302A4F1`). Automatically regenerates the QR payload with the remaining balance after partial payments.
- **Immutable Double-Entry Accounting Ledger (`LedgerService.java`):** Enforces `SUM(debits) == SUM(credits)` before every database commit across Chart of Accounts (`1100 Bank Cash`, `1200 Accounts Receivable`, `2100 Tenant Advance Credit Liability`, `4100 Rental Revenue`, `4200 Utility & Service Revenue`), with a live Trial Balance proof.
- **Idempotent Bank/SePay Webhook Reconciliation (`ReconciliationService.java`):** Verifies constant-time **HMAC-SHA256** (`X-RentLedger-Signature`), deduplicates replays by unique `externalTxId`, extracts reference codes from messy bank memos via regex, acquires a PostgreSQL **`PESSIMISTIC_WRITE` row lock** on the target invoice, and handles **Exact**, **Partial**, **Overpayment → Account 2100 Tenant Credit**, and **Unmatched** transfers cleanly.
- **Vue 3 + Pinia Interactive Reconciliation Workbench:** Renders scannable VietQR codes directly in canvas, inspects EVN 6-tier breakdowns, audits the live Trial Balance & Journal Entries, and simulates exact/partial/overpayment/duplicate bank webhooks in 1 click.

---

## Architecture

```mermaid
flowchart LR
    Vue["Vue 3 + Pinia Dashboard<br/>(Canvas VietQR + Ledger Audit)"] -->|"REST API"| API["Java 21 + Spring Boot 3.4<br/>(Billing + Double-Entry + VietQR)"]
    Bank["Bank / SePay Webhook"] -->|"HMAC-SHA256 POST /v1/webhooks/bank"| API
    API -->|"PESSIMISTIC_WRITE Lock<br/>Idempotent externalTxId<br/>Balanced Journal Postings"| PG[("PostgreSQL 16")]
    API -->|"Cache / Rate Guard"| Redis[("Redis 7")]
```

Design notes & ADRs live in [docs/architecture.md](docs/architecture.md).

---

## Quickstart (1 Command)

```bash
cp .env.example .env
docker compose up --build
```

- **Vue 3 Billing & Ledger Dashboard:** http://localhost:5174
- **Java 21 Spring Boot Swagger UI:** http://localhost:8081/docs
- **Health Diagnostics:** http://localhost:8081/health

Demo building **`Sunrise Residence Hung Yen`** (6 apartments spanning paid, partial, mid-month prorated 18/30d, and EVN Tier-6 430 kWh invoices) auto-seeds with a balanced Trial Balance on startup.

---

## Testing & Verification

```bash
# Java 21 JUnit 5 tests (EVN 6-tier math, proration, EMVCo VietQR CRC-16, memo regex, HMAC)
docker run --rm -v $(pwd)/apps/api:/src -w /src maven:3.9.9-eclipse-temurin-21-alpine mvn test

# Vue 3 strict typecheck & production build
cd apps/web && npm install && npm run typecheck && npm run build
```

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend & FinTech Core | Java 21, Spring Boot 3.4, Spring Data JPA, SpringDoc OpenAPI, JUnit 5 |
| Frontend | Vue 3 (`<script setup>`), Pinia, Vite 6, TypeScript, Tailwind CSS v4, `qrcode` |
| Data & Infra | PostgreSQL 16, Redis 7, Docker Compose, GitHub Actions CI |
