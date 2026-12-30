# RentLedger v2.9

**FinTech Apartment Billing, 8-Account Double-Entry Accounting & VietQR Auto-Reconciliation Engine — Java 21 + Spring Boot 3.4 + PostgreSQL 16 + Vue 3 / Pinia.**

RentLedger automates residential apartment billing in Vietnam using an immutable 8-account double-entry general ledger (`SUM(DR) == SUM(CR)`), **progressive electricity at the state prices of each month with VAT**, mid-month occupancy proration, **spec-compliant EMVCo/NAPAS 247 VietQR generation (CRC-16/CCITT-FALSE)**, **advisory-lock idempotent HMAC-SHA256 bank webhook reconciliation**, **manual reconciliation queues** for unmatched transfers, **automatic Account `2100` advance credit offsetting**, **immutable invoice void reversals**, and **Account `2200` security deposit move-out settlements**.

---

## Key Engineering Highlights

- **Roles & Invitations (`PBKDF2WithHmacSHA256` + HS256 JWT):** Role hierarchy `TENANT < ACCOUNTANT < LANDLORD`. Nobody registers without an invitation: the landlord creates a code that works once, for seven days, for one lease or for an accountant. A tenant sees **only that lease** and its invoices, not those of earlier tenants of the same unit. Several landlords can share one server, and each sees only their own buildings, people, transfers and audit trail (ADR-18).
- **Sessions That End (`SessionStore.java`, `SignInLimiter.java`):** Every request checks its session in the database, so signing out, a new password or an account that the landlord closes counts at once. Refresh tokens work once, and a copied one ends the session. Ten wrong passwords per account and address block sign-in for 15 minutes (ADR-14).
- **8-Account Immutable Double-Entry General Ledger (`LedgerService.java`):** Enforces `SUM(Debits) == SUM(Credits)` on every transaction across `1100 Bank Cash`, `1200 Accounts Receivable`, `2100 Tenant Advance Credit`, `2190 Unidentified Transfers`, `2200 Security Deposit Liability`, `4100 Rental Revenue`, `4200 Utility & Service Revenue`, and `4300 Late Fee & Damage Recovery Revenue`, with live Trial Balance verification and RFC-4180 CSV General Ledger export. PostgreSQL refuses unbalanced entries and changes of posted ones, and an **integrity check** compares the ledger with the open invoices, tenant credit, waiting transfers and deposits.
- **Advisory-Lock + Pessimistic-Write Bank Reconciliation (`ReconciliationService.java`):** Takes signed transfers from **SePay**, with a key per landlord (ADR-20), or from a gateway of your own. Verifies constant-time **HMAC-SHA256**, acquires `pg_advisory_xact_lock(hashtext(externalTxId))` to serialize simultaneous duplicate replays cleanly without 500 errors, locks `UnitLease` and then `Invoice` with `PESSIMISTIC_WRITE` (the same order everywhere, see ADR-08), regenerates VietQR after partial payments, pays other open invoices of the same tenant with what is left (ADR-22) and credits the rest to Account `2100`, finds the code although banks stick words to it or split it (ADR-21), and routes transfers without a code to the **Manual Reconciliation Queue**, which suggests who may have paid. That money is in the ledger from the first moment, on Account `2190` (ADR-11). A wrong match can be undone, also an automatic one (ADR-15).
- **Automatic Credit Offset (`2100`), Immutable Void Reversals & Move-Out Deposit Settlement (`2200`):**
  - Issuing next month's invoice automatically offsets `UnitLease.creditBalanceVnd` (`DR 2100 / CR 1200`) and recalculates the net VietQR.
  - Voiding an unpaid invoice never deletes history — it posts an offsetting **Credit Memo Reversal** (`DR 4100/4200/4300 / CR 1200`) and rolls back meter readings cleanly.
  - Move-out settlement (`POST /v1/leases/{id}/settle-deposit`) atomically releases Account `2200` Deposit + Account `2100` Credit, deducts open AR + damage fees, and posts exact tenant cash refund (`CR 1100`) in one balanced entry. Damage beyond the deposit becomes an invoice with its own VietQR.
  - Credit that goes back to a tenant, for example a transfer that came after the settlement, is booked with `DR 2100 / CR 1100`.
- **Electricity at the Prices of the Month (`ElectricityPricing.java`):** Every bill takes the retail prices that counted on its days, from the four decisions since November 2023 (six tiers, five since November 2026), and shows the VAT as a line of its own. The lease says how much of the cheap tiers counts: a household, a quarter for each person who shares, or none if nobody registered them. The quota shrinks with the days somebody lived there, and all lines add up to the đồng (ADR-19).
- **Proration + Late Fee Engine (`BillingEngine.java`):** Mid-month rent rounded to 1,000 VND, and late fees that start after the due date of the invoice (`1%/day` capped at `10%`, `50k VND` floor, never above the debt, no fee on a fee, see ADR-12).
- **Vue 3 + Pinia 7-Tab FinTech Workbench:** Canvas VietQR rendering, electricity breakdown, Unmatched Reconciliation Queue, Lease/Deposit Settlement calculator with live refund preview, building, bank account and SePay connection, own password and the people with an account, 8-account Trial Balance & Audit Trail, and, in demo mode, a 1-click Bank Webhook Simulator.

---

## Architecture

```mermaid
flowchart LR
    Vue["Vue 3 + Pinia Workbench<br/>(7 Tabs · RBAC · Canvas VietQR · Queue)"] -->|"JWT Bearer REST"| API["Java 21 + Spring Boot 3.4<br/>(RBAC · Billing · Double-Entry · VietQR)"]
    SePay["SePay, one webhook per landlord"] -->|"HMAC-SHA256 POST /v1/webhooks/sepay/{id}"| API
    Bank["Gateway of your own"] -->|"HMAC-SHA256 POST /v1/webhooks/bank"| API
    API -->|"pg_advisory_xact_lock (externalTxId)<br/>PESSIMISTIC_WRITE (Lease, then Invoice)<br/>SUM(DR) == SUM(CR)"| PG[("PostgreSQL 16<br/>Accounts 1100..4300")]
    API -->|"CSV GL Export & Audit Trail"| GL["Trial Balance & General Ledger"]
```

FinTech Architectural Decision Records (ADR-01 → ADR-22) live in [docs/architecture.md](docs/architecture.md).

---

## Quickstart

```bash
make up
```

`make up` creates `.env` with two random secrets (`make env`), builds the images and starts them. The API does not start without secrets of at least 32 characters.

- **Vue 3 Billing & Ledger Dashboard:** http://localhost:5174
- **Java 21 Spring Boot Swagger UI (demo mode only):** http://localhost:8081/docs
- **Health Diagnostics:** http://localhost:8081/health

`make down` stops everything and keeps the data. `make reset` **deletes the database**.

### Real use

Set `DEMO=false`, `ADMIN_EMAIL` and `ADMIN_PASSWORD` (12 characters or more) in `.env` before the first start. The landlord signs in, sets up the building, adds the leases and sends every tenant an invitation code. In this mode the demo accounts cannot sign in, not even in a database that was a demo before, and simulated transfers and `/docs` do not exist.

Better start with an empty database than with that of a demo. If you keep it, every other account there is closed and open invitations expire, because anybody could have made them. The same goes for its SePay connection. Let in whom you know under **Account**. A real transfer with the id of a simulated one counts as a repetition.

Limits to know about:

- **One account belongs to one landlord.** An accountant who works for two of them needs two email addresses, and somebody whose account was closed needs another address for the next landlord, or has to be let in again by the old one. A building with two owners has one landlord account.
- A tenant who moves to another landlord on the same server keeps the account with a new invitation code. They should change the password if the landlord before ever made a reset code for them.
- **SePay is built from its documentation and not yet tried with a real SePay account.** Before you rely on it, use its “Test send”, then transfer a small amount.
- **RentLedger books money and never sends it.** Pay a tenant back in your banking app, then record it here.
- After a change of the bank account, a tenant who saved an older QR picture still pays to the old account.
- The rates of the late fee are the same for every building. Only the days to pay can be set. Check that your contracts agree to them.
- **The electricity of your tenants together must not cost more than the bill of the power company** (Circular 60/2025/TT-BCT, article 12). RentLedger does not know that bill, so compare them. They can differ, for example if the company counts another number of households for your address, or if its reading day is not the end of the month.
- Water is one price per m³ with everything in it, and electricity in a building with a flat price as well.
- With several buildings, a transfer without a code counts for the building with that `accountNo`, or else for the oldest one of the landlord, until somebody matches it.
- Put HTTPS in front before anybody signs in over a network. Behind a reverse proxy also set `TRUSTED_PROXY` in `.env` to its address, and close `API_PORT` to everybody else. Otherwise the sign-in limit takes all people for one address.
- **RentLedger sends no email.** Somebody who forgot the password asks the landlord for a reset code (tab Account) and enters it under "Forgot the password?".
- A landlord who forgot the password puts the address into `RESET_CODE_FOR` in `.env`, runs `docker compose up -d`, and finds a code with `docker compose logs api | grep "Reset code"`. Every start writes a new one, so empty the setting afterwards.
- The unit code of a lease cannot be changed. When a meter is replaced, bill what the old one still showed yourself: the next invoice starts at the new one.
- What is left of a transfer pays the other open invoices of the same lease: those that its text names, then the oldest month. If the text also names an open invoice of another tenant, the rest stays credit, and somebody decides. RentLedger cannot split a transfer over two tenants.
- A match cannot be undone after the credit from it was used for a later invoice or paid back. A landlord can take credit back from an invoice first, with "Take Credit Back". Money that was paid back stays paid back.

### Transfers from the bank: SePay

[SePay](https://sepay.vn) reads the incoming transfers of a bank account and reports them. RentLedger needs a public address for that, best with HTTPS, and `VITE_API_URL` in `.env` has to be this address. Each landlord connects their own account:

1. Under **Building**, choose **Connect SePay**. It shows a URL and, only this once, a Secret Key.
2. At SePay, add a webhook with this URL: money in (“Có tiền vào”), JSON, and every bank account that your buildings have, but no other. Turn on “Tự động gửi lại khi server trả lỗi”.
3. As security choose **HMAC-SHA256** and enter the Secret Key.
4. Choose “Test send” in the ⋮ menu of the webhook. **Check again** in RentLedger shows when the last message arrived. A test with the id 0 books nothing.

What to know:

- The account number under **Building** has to be the one that SePay reports: the bank account, or the virtual account if tenants pay to that. A transfer to any other account waits in the queue with a warning and is in no ledger until somebody matches it.
- **SePay tries for about half an hour.** If RentLedger was down longer, send the failed messages again from the webhook log at SePay. What arrives twice counts once.
- **Do not report the same account through SePay and `/v1/webhooks/bank`.** They number transfers differently, so each would count twice.
- A new `WEBHOOK_HMAC_SECRET` changes the key of every connection. Each landlord then has to choose **New key** and enter it at SePay.

Other gateways can send `externalTxId`, `bankCode`, `amountVnd`, `memo` and optionally `accountNo` to `POST /v1/webhooks/bank`, with `X-RentLedger-Signature: sha256=` and the HMAC-SHA256 of the body under `WEBHOOK_HMAC_SECRET`.

### Several landlords on one server

Put the address of the next landlord into `ADMIN_EMAIL` with a new `ADMIN_PASSWORD`, run `docker compose up -d`, and hand the password over. They change it under **Account** and start with an empty server of their own. The others stay as they are. Only if no landlord can sign in any more, as after a demo, the new one takes over the oldest data that is there.

Each landlord connects their own SePay, and what arrives there only pays their own invoices. Whoever runs the server keeps `WEBHOOK_HMAC_SECRET`: a landlord who knows it could book money for the others. For transfers through `/v1/webhooks/bank`:

- **Send `accountNo`, the account that received the money.** It decides whose transfer it is. Without it only the code in the message counts, and a tenant could pay the rent to somebody else.
- An account belongs to the first landlord who enters it, also after they changed to another one. Nobody else can enter it then.
- A transfer to an unknown account waits in the queue of the landlord whose code it has. Without a code nobody sees it, and the log says `names no invoice and no account`. It appears as soon as a landlord enters that account. To give it to somebody by hand:

```sql
UPDATE bank_webhook_events SET organization_id = (SELECT organization_id FROM app_users WHERE email = '...')
WHERE external_tx_id = '...' AND organization_id IS NULL;
```

If a landlord entered the account of another one by mistake, they correct it under **Building** and take the transfers that arrived there out of their queue with **Not for an invoice**. Then hand the account and those transfers to the right one, who finds them in the queue:

```sql
UPDATE bank_accounts SET organization_id = (SELECT organization_id FROM app_users WHERE email = '...') WHERE account_no = upper('...');
UPDATE bank_webhook_events SET outcome = 'UNMATCHED', building_id = NULL, manually_matched_by = NULL, matched_at = NULL,
  organization_id = (SELECT organization_id FROM app_users WHERE email = '...')
WHERE upper(account_no) = upper('...') AND outcome = 'RETURNED';
```

### When the price of electricity or the VAT changes

Prices are the same for every landlord on the server, so whoever runs it adds them, and no new release is needed. Bills that are out stay as they are. Enter the date of the decision, the prices before VAT, and above how many kWh each of them starts. The first one always starts at 0:

```sql
INSERT INTO electricity_prices (effective_from, decision, over_kwh, price_vnd) VALUES
  ('2027-..-..', '.../QĐ-BCT', 0, ...), ('2027-..-..', '.../QĐ-BCT', 100, ...), ...;
```

VAT is 8% until the end of 2026 and 10% from 2027-01-01, because the tax cut of Resolution 204/2025/QH15 ends then. If it is renewed: `UPDATE electricity_vat SET percent = 8 WHERE effective_from = '2027-01-01'`, and a row for the day after its new end.

### Upgrading from 2.8

Back up the database and start 2.9. Everybody stays signed in and nothing that is there changes. Credit that tenants have already stays credit: apply it to open invoices by hand if you want. From now on, what is left of a new transfer pays other open invoices of that tenant.

### Upgrading from 2.7

Back up the database and start 2.9. The points under "Upgrading from 2.8" apply as well. Everybody stays signed in, and reference codes and QR codes stay as they are. Transfers that already wait in the queue are not matched later, but they get a suggestion.

### Upgrading from 2.6

Back up the database and start 2.9. Everybody stays signed in, nothing that is there changes, and `/v1/webhooks/bank` works as before. If you already have a gateway there and want to change to SePay, stop the gateway first.

### Upgrading from 2.5

Back up the database and start 2.9. Everybody stays signed in, and invoices that are out do not change. **New invoices cost more for the same electricity**, so tell your tenants before you send them:

- 2.5 used the prices of November 2023 without VAT for every month. Since 2.6 a bill uses the prices of the month and adds VAT. 265 kWh in December 2026 were 578,000 VND and are 655,679 VND now.
- Every lease gets the quota of one household, as before. For students or workers who share a unit, choose **People who share** under **Change the lease**: each person counts for a quarter of a household.
- A tenant who did not live there the whole month gets that part of the quota.
- Electricity is no longer rounded to 1,000 VND, so amounts end in single đồng.

Months before December 2023 are refused, because their prices are not in the table.

API clients: `electricityQuota` of a lease is optional. A breakdown can have two lines of one tier if the price changed inside the month.

### Upgrading from 2.4

Back up the database and start 2.9. Everybody stays signed in, and everything that is there belongs to one landlord. The points under "Upgrading from 2.5" apply as well, and three more things are different:

- The API does not start with `DEMO=true` if a real landlord has an account in that database, or if `ADMIN_EMAIL` is set. Everybody knows the passwords of the demo accounts. Set `DEMO=false`. The database is unchanged until then.
- A new address in `ADMIN_EMAIL` is another landlord with data of their own. Before, it was a second one for the same buildings.
- API clients: an id that does not exist answers `404`, where some requests answered `400` or an empty list.

### Upgrading from 2.3

Back up the database and start 2.9. Everybody stays signed in. `/health` answers `503` until the first accounts exist. The points under "Upgrading from 2.4" apply as well.

### Upgrading from 2.2

Back up the database and start 2.9. Everybody has to sign in once more, because tokens of earlier releases belong to no session. Passwords stay the same. API clients: a refresh token works once now, so keep the new one from each answer.

### Upgrading from 2.1

Back up the database and start 2.9. Two things look different afterwards:

- Transfers that wait in the queue appear in the ledger, on Accounts `1100` and `2190`. Take those that are not rent out with a reason.
- Every invoice gets a due date, five days after it was issued. Open ones that are older count as overdue at once, but a fee is only charged when somebody presses the button. Set your own number of days under **Building**.

`POST /v1/invoices/{id}/apply-late-fee` ignores `daysOverdue` now, because the server counts the days. The points under "Upgrading from 2.2" apply as well.

### Upgrading from 2.0

1. Back up the database, and set both secrets in `.env`. The published ones are refused, and new ones sign everybody out.
2. Start 2.9. It takes over the existing tables (Flyway) and adds rules. If records break them, for example two invoices for one month, the API stops with a list of them and has changed nothing.
3. Damage beyond a deposit gets the invoice that 2.0 did not create. If the header still says that the ledger differs from the invoices, payments were lost in 2.0: compare with your bank statement.
4. Open invoices of units with more than 8 letters and digits keep a code that transfers are not recognised by. Match those by hand.
5. Tenants chose their unit themselves in 2.0, so their accounts are closed and have no lease after the upgrade. Let in those you know under **Account** and send each of them a new invitation code, which they enter after signing in.
6. The points under "Upgrading from 2.1" apply as well.

### Demo accounts (`DEMO=true`)

| Role | Email | Password | Permissions |
|---|---|---|---|
| **Landlord** | `landlord@rentledger.dev` | `rentledger123` | Full access: Leases, Deposit Settlements (`2200`), Repayments, Void Reversals, Batch Billing, Building & Bank Account, Audit Logs |
| **Accountant** | `accountant@rentledger.dev` | `rentledger123` | Issue Bills, Apply Credit (`2100`), Late Fees, Manual Reconciliation Queue, GL CSV Export |
| **Tenant (P302)** | `tenant@rentledger.dev` | `rentledger123` | Read-only portal for the current lease of `P302` & live VietQR |

Demo building **`Sunrise Residence Hung Yen`** (6 leases with Account `2200` security deposits, paid/partial/prorated invoices, one that is overdue, and 1 seeded `UNMATCHED` bank transfer ready in the Reconciliation Queue) auto-seeds with a balanced Trial Balance on startup.

---

## Tests

| Layer | Scope | Command | Tests |
|---|---|---|---|
| **1: Unit** | Billing, electricity prices, VietQR, texts of transfers, tokens, CSV, settings (JUnit 5, JaCoCo) | `make test-java` | 69 |
| **2: Component** | Sign-in, sessions, accounts, invitations, building, lease form and changes, reset codes, manual match and undo, repayments, settlement, electricity breakdown, SePay connection, suggestions (Vitest) | `make test-web` | 26 |
| **3: Integration** | Access, separation of landlords on every endpoint, sessions, sign-in limit, reset codes, input, ledger rules of the database, late fees, undo, what is left of transfers, lease changes, electricity, SePay, texts of transfers, races, upgrade of earlier databases (Spring Boot + PostgreSQL 16) | `make test-java-all` | 114 |
| **4: Stress** | 20 replays of one transfer, 12 partial payments at once | in `make test-java-all` | 2 |
| **5: Browser** | Docker images + Chromium, from the demo tenant to a forgotten password and a transfer in the format of SePay | `make up`, then `make test-e2e` | 8 journeys |

CI runs all of them, and checks that the API refuses to start without secrets.

---

## API Reference

What belongs to another landlord answers `404`, like something that does not exist.

| Method & Path | Role / Guard | Purpose |
|---|---|---|
| `GET /health` | Public | Health check including the database, and whether this is a demo |
| `POST /v1/auth/login` | Public, limited | Starts a session; `429` with `Retry-After` after too many attempts |
| `POST /v1/auth/refresh`, `/logout` | Refresh token | A new pair of tokens (each refresh token works once), or the end of the session |
| `POST /v1/auth/logout-everywhere`, `/password` | Tenant+ | End all own sessions; change the password, which ends them too and answers with new tokens |
| `POST /v1/auth/reset-password` | Reset code | Set a new password with a code; ends every session and answers with new tokens |
| `POST /v1/accounts/{id}/reset-code` | Landlord | A code for a tenant or accountant who forgot the password (once, 24 hours) |
| `GET /v1/accounts`, `POST /v1/accounts/{id}/close`, `/reopen` | Landlord | Who of their people has an account, and who may sign in |
| `POST /v1/auth/register` | Invitation code | New tenant or accountant |
| `POST /v1/auth/redeem` | Tenant | Attach an existing account to a lease |
| `POST /v1/invitations` | Landlord | Create a code for a lease or an accountant |
| `GET /v1/auth/me` | Tenant+ | Current account & lease |
| `GET /v1/buildings`, `/v1/buildings/{id}/overview` | Tenant+ (Scoped) | Role-aware building overview (Tenants see only their own lease) |
| `POST /v1/buildings`, `PUT /v1/buildings/{id}` | Landlord | Set up a building, or change it. A new bank account changes the VietQR of every open invoice |
| `GET /v1/invoices/{id}` | Tenant+ (Lease Check) | Fetch invoice details (`403` for invoices of other leases) |
| `POST /v1/invoices` | Accountant+ | Issue a monthly invoice + auto-apply Account `2100` credit |
| `POST /v1/buildings/{id}/batch-bill` | Landlord | Batch issue invoices across multiple active leases |
| `POST /v1/invoices/{id}/apply-credit` | Accountant+ | Offset invoice AR using Tenant Advance Credit (`DR 2100 / CR 1200`) |
| `POST /v1/invoices/{id}/release-credit` | Landlord | Take that credit back from the invoice, for example to void it (`DR 1200 / CR 2100`) |
| `POST /v1/invoices/{id}/apply-late-fee` | Accountant+ | Late fee for the days since the due date (`DR 1200 / CR 4300`), or `customFeeVnd` up to the cap; `409` while the invoice is not late |
| `POST /v1/invoices/{id}/void` | Landlord | Immutable Credit Memo Reversal (`DR 4100/4200/4300 / CR 1200`) |
| `POST /v1/leases`, `POST /v1/leases/{id}/settle-deposit` | Landlord | Onboard lease + Security Deposit (`2200`) & move-out settlement |
| `PUT /v1/leases/{id}` | Landlord | Change tenant, people, electricity quota, rent, deposit (books the difference) or meters of an active lease |
| `POST /v1/leases/{id}/repay-credit` | Landlord | Book credit that was paid back (`DR 2100 / CR 1100`) |
| `POST /v1/webhooks/sepay/{id}` | HMAC-SHA256 with the key of this connection | Bank transfers in the format of SePay |
| `GET`, `POST`, `DELETE /v1/sepay-connection` | Landlord | The own SePay connection; a new URL and key, which end the ones before; the end of it |
| `POST /v1/webhooks/bank` | HMAC-SHA256 | Bank transfers in a format of our own; `5xx` means send again |
| `POST /v1/webhooks/simulate` | Accountant+ (demo mode only) | Books a transfer that no bank sent, with an audit record |
| `GET /v1/webhooks/unmatched`, `POST /v1/webhooks/{id}/manual-match` | Accountant+ | Waiting transfers with suggestions for open invoices, and matching one (`DR 2190`) |
| `POST /v1/webhooks/{id}/return` | Landlord | Take a waiting transfer that is not rent out of the ledger, with a reason (`DR 2190 / CR 1100`) |
| `POST /v1/webhooks/{id}/undo-match` | Landlord | Put a matched transfer back in the queue, with a reason (`DR 1200, 2100 / CR 2190`) |
| `GET /v1/invoices/{id}/transfers` | Accountant+ | The bank transfers that paid an invoice, and what was left of them for or from other invoices |
| `GET /v1/buildings/{id}/trial-balance`, `/ledger.csv` | Accountant+ | Live 8-account Trial Balance proof & RFC-4180 CSV General Ledger |
| `GET /v1/buildings/{id}/ledger-integrity` | Accountant+ | Ledger minus invoices, credit, deposits and waiting transfers: four zeros when all is well |
| `GET /v1/audit-logs` | Accountant+ | Governance audit trail |

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend & FinTech Core | Java 21, Spring Boot 3.4, Spring Data JPA, Flyway, SpringDoc OpenAPI, JUnit 5, JaCoCo |
| Frontend | Vue 3 (`<script setup>`), Pinia, Vite 6, TypeScript, Tailwind CSS v4, `qrcode` |
| Data & Infra | PostgreSQL 16 (`pg_advisory_xact_lock` + `PESSIMISTIC_WRITE`), Docker Compose, GitHub Actions (5-Layer CI) |
