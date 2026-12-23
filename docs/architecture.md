# RentLedger Architecture & FinTech ADRs

---

## ADR-01: Immutable 7-Account Double-Entry Accounting Over Mutable Balances

**Context:** Storing only `invoice.paid_amount` loses financial auditability when tenants make partial transfers, overpay across billing cycles, pay/refund security deposits, or void mistaken bills.

**Decision:**
- Persist every monetary state change as a balanced `JournalEntry` + `JournalLine[]` pair validated by `LedgerService.postBalanced()` (`totalDebits == totalCredits && totalDebits > 0`).
- Maintain a clean 7-account Chart of Accounts:
  - Assets (`1xxx`, debit-normal): `1100 Bank Operating Cash`, `1200 Accounts Receivable`
  - Liabilities (`2xxx`, credit-normal): `2100 Tenant Advance Credit`, `2200 Tenant Security Deposit`
  - Revenues (`4xxx`, credit-normal): `4100 Rental Revenue`, `4200 Utility & Service Revenue`, `4300 Late Fee & Damage Recovery Revenue`
- Never `DELETE` posted invoices — voiding an unpaid invoice posts an exact symmetric **Credit Memo Reversal** (`INVOICE_VOIDED`), preserving a tamper-evident audit trail and keeping `SUM(DR) == SUM(CR)` invariant at all times.

---

## ADR-02: Two-Layer Concurrency Safety on Bank Webhooks (`pg_advisory_xact_lock` + `PESSIMISTIC_WRITE`)

**Context:** Bank/SePay webhook providers guarantee *at-least-once* delivery and frequently fire burst retries with identical `externalTxId` within milliseconds. Checking `findByExternalTxId` alone allows race windows that fail with `DataIntegrityViolationException` (HTTP 500). Concurrently, multiple distinct partial transfers for the same apartment can race on `invoice.paidAmountVnd` and `lease.creditBalanceVnd`.

**Decision:**
- Acquire `SELECT pg_advisory_xact_lock(hashtext('tx:' || externalTxId))` at the entry of `reconcileBankTransfer()` so simultaneous identical replays serialize cleanly: transaction #1 processes and commits, while transactions #2..#20 observe the persisted `BankWebhookEvent` and return `200 OK` with `deduplicated: true`.
- Lock both the matched `Invoice` (`findByReferenceCodeForUpdate`) and `UnitLease` (`findByIdForUpdate`) via JPA `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) before applying partial payments and crediting overpayment surpluses to Account `2100`.
- Verified under Layer 4 Stress Testing: 20 simultaneous duplicate replays yield exactly `1` processed + `19` deduplicated (zero 500s), and 12 concurrent 500k partial payments onto a `4.5M` invoice split cleanly into `4.5M PAID` + `1.5M Account 2100` credit with `DR == CR`.

---

## ADR-03: Automatic Account `2100` Credit Offset & Dynamic VietQR Regeneration

**Context:** When a tenant overpays in Month 1, their surplus sits in Account `2100 Tenant Advance Credit Liability`. Requiring manual bank refunds creates operational friction in Vietnam apartment management.

**Decision:**
- Support `autoApplyCredit=true` during monthly billing (and explicit `POST /v1/invoices/{id}/apply-credit`), automatically consuming `min(creditBalanceVnd, amountDueVnd)` via `DR 2100 / CR 1200` and regenerating the dynamic EMVCo VietQR payload for the exact net remaining due.

---

## ADR-04: Manual Reconciliation Queue for Unmatched Bank Transfers

**Context:** Tenants frequently omit the `RL...` reference code in bank memos (`"em chuyen tien phong"`). Automatically guessing matches risks misallocating funds across units.

**Decision:**
- Store unparseable bank transfers as `outcome = UNMATCHED` (not posted to AR yet) and surface them in a dedicated **Reconciliation Queue**.
- Accountants match them explicitly via `POST /v1/webhooks/{id}/manual-match`, acquiring `PESSIMISTIC_WRITE` locks on both `BankWebhookEvent` and `Invoice` (rejecting double-matching with `409 Conflict`) and posting the balanced `MANUAL_RECONCILIATION` journal entry with actor audit logging.

---

## ADR-05: Security Deposit Liability (`2200`) & Atomic Move-Out Settlement

**Context:** Security deposits are tenant liabilities—not landlord revenue—until forfeited against unpaid rent or documented damages on move-out.

**Decision:**
- Onboarding a lease with a deposit posts `DR 1100 Bank Cash / CR 2200 Security Deposit Liability`.
- Move-out settlement (`POST /v1/leases/{id}/settle-deposit`) combines Account `2200` + Account `2100` into a tenant release pool, deducts damage fees (`CR 4300`) and open invoice AR (`CR 1200`), and posts the exact cash refund (`CR 1100`)—or records any remaining receivable shortfall—in a single balanced double-entry posting.

---

## ADR-06: Spec-Compliant Local EMVCo VietQR Generation (CRC-16/CCITT-FALSE)

**Context:** Calling third-party QR image APIs leaks invoice references/amounts externally and breaks offline verification.

**Decision:**
- Serialize NAPAS 247 EMVCo TLV fields (`00`, `01`, `38/A000000727/QRIBFTTA`, `53=704`, `54=amount`, `58=VN`, `62/08=refCode`, `63=CRC16`) directly in Java (`VietQrGenerator`) and render scannable QR canvases locally in Vue 3 via `qrcode`.

---

## ADR-07: Zero-Dependency JDK 21 RBAC & Tenant Unit Isolation

**Context:** Apartment billing contains private financial records; tenants must access only their own invoices and QR codes without seeing building-wide accounting ledgers or other tenants' balances.

**Decision:**
- Implement `PBKDF2WithHmacSHA256` password hashing (65,536 iterations, 16-byte random salt, constant-time verify) and HS256 JWT signing/verification with pure JDK 21 `javax.crypto` primitives.
- Enforce `TENANT < ACCOUNTANT < LANDLORD` via `AuthInterceptor` + `@RequireRole`, filtering `/v1/buildings/{id}/overview` by `principal.unitCode()` and returning `403 Forbidden` on cross-unit `GET /v1/invoices/{id}` attempts.
