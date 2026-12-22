# RentLedger Architecture & FinTech ADRs

---

## ADR-01: Immutable Double-Entry Accounting Over Mutable Balance Columns

**Context:** Storing only `invoice.paid_amount` loses financial auditability when tenants make partial transfers, overpay across billing cycles, or bank webhooks arrive out of order.

**Decision:**
- Persist every monetary state change as a balanced `JournalEntry` + `JournalLine[]` pair validated by `LedgerService.postBalanced()` (`totalDebits == totalCredits && totalDebits > 0`).
- Separate asset accounts (`1100 Bank Operating Cash`, `1200 Accounts Receivable`) from liability (`2100 Tenant Advance Credit`) and revenue (`4100 Rental Revenue`, `4200 Utility & Service Revenue`), surfacing a live Trial Balance verification on every overview request.

---

## ADR-02: Pessimistic Row Locking & `externalTxId` Idempotency on Bank Webhooks

**Context:** Bank/SePay webhook providers guarantee *at-least-once* delivery and frequently retry identical notifications during network jitter; two partial transfers for the same room can also arrive simultaneously.

**Decision:**
- Enforce a unique DB index on `bank_webhook_events.external_tx_id`. Replayed webhooks return `200 OK` with `deduplicated: true` without creating duplicate journal lines.
- Lock the matched invoice via JPA `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) before calculating `appliedToInvoice` vs `overpayment` and regenerating the VietQR payload for any remaining balance.

---

## ADR-03: Spec-Compliant Local EMVCo VietQR Generation (CRC-16/CCITT-FALSE)

**Context:** Calling third-party QR image URLs leaks invoice amounts/references externally and breaks offline environments.

**Decision:**
- Serialize NAPAS 247 EMVCo TLV fields (`00`, `01`, `38/A000000727/QRIBFTTA`, `53=704`, `54=amount`, `58=VN`, `62/08=refCode`, `63=CRC16`) directly in Java (`VietQrGenerator`) and render scannable QR canvases locally in Vue 3 via `qrcode`.
