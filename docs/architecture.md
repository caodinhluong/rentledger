# RentLedger Architecture & FinTech ADRs

---

## ADR-01: Immutable 8-Account Double-Entry Accounting Over Mutable Balances

**Context:** Storing only `invoice.paid_amount` loses financial auditability when tenants make partial transfers, overpay across billing cycles, pay/refund security deposits, or void mistaken bills.

**Decision:**
- Persist every monetary state change as a balanced `JournalEntry` + `JournalLine[]` pair validated by `LedgerService.postBalanced()` (`totalDebits == totalCredits && totalDebits > 0`).
- Maintain a clean 8-account Chart of Accounts:
  - Assets (`1xxx`, debit-normal): `1100 Bank Operating Cash`, `1200 Accounts Receivable`
  - Liabilities (`2xxx`, credit-normal): `2100 Tenant Advance Credit`, `2190 Unidentified Transfers` (ADR-11), `2200 Tenant Security Deposit`
  - Revenues (`4xxx`, credit-normal): `4100 Rental Revenue`, `4200 Utility & Service Revenue`, `4300 Late Fee & Damage Recovery Revenue`
- Never `DELETE` posted invoices — voiding an unpaid invoice posts an exact symmetric **Credit Memo Reversal** (`INVOICE_VOIDED`), preserving a tamper-evident audit trail and keeping `SUM(DR) == SUM(CR)` invariant at all times.

---

## ADR-02: Two-Layer Concurrency Safety on Bank Webhooks (`pg_advisory_xact_lock` + `PESSIMISTIC_WRITE`)

**Context:** Bank/SePay webhook providers guarantee *at-least-once* delivery and frequently fire burst retries with identical `externalTxId` within milliseconds. Checking `findByExternalTxId` alone allows race windows that fail with `DataIntegrityViolationException` (HTTP 500). Concurrently, multiple distinct partial transfers for the same apartment can race on `invoice.paidAmountVnd` and `lease.creditBalanceVnd`.

**Decision:**
- Acquire `SELECT pg_advisory_xact_lock(hashtext('tx:' || externalTxId))` at the entry of `reconcileBankTransfer()` so simultaneous identical replays serialize cleanly: transaction #1 processes and commits, while transactions #2..#20 observe the persisted `BankWebhookEvent` and return `200 OK` with `deduplicated: true`.
- Lock the `UnitLease` and then the matched `Invoice` (order: ADR-08) via JPA `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) before applying partial payments and crediting overpayment surpluses to Account `2100`.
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
- Accountants match them explicitly via `POST /v1/webhooks/{id}/manual-match`, acquiring `PESSIMISTIC_WRITE` locks on `BankWebhookEvent`, `UnitLease` and `Invoice` (rejecting double-matching with `409 Conflict`) and posting the balanced `MANUAL_RECONCILIATION` journal entry with actor audit logging.

---

## ADR-05: Security Deposit Liability (`2200`) & Atomic Move-Out Settlement

**Context:** Security deposits are tenant liabilities—not landlord revenue—until forfeited against unpaid rent or documented damages on move-out.

**Decision:**
- Onboarding a lease with a deposit posts `DR 1100 Bank Cash / CR 2200 Security Deposit Liability`.
- Move-out settlement (`POST /v1/leases/{id}/settle-deposit`) combines Account `2200` + Account `2100` into a tenant release pool, deducts damage fees (`CR 4300`) and open invoice AR (`CR 1200`), and posts the exact cash refund (`CR 1100`)—in a single balanced double-entry posting.
- Damage that the pool does not cover becomes an invoice of kind `SETTLEMENT` with a reference code and VietQR. It used to be only a debit on `1200` that nobody could pay or see.
- Money that arrives after the settlement stays as credit (`2100`) on the settled lease, and the web app says that it has to go back to the tenant.

---

## ADR-06: Spec-Compliant Local EMVCo VietQR Generation (CRC-16/CCITT-FALSE)

**Context:** Calling third-party QR image APIs leaks invoice references/amounts externally and breaks offline verification.

**Decision:**
- Serialize NAPAS 247 EMVCo TLV fields (`00`, `01`, `38/A000000727/QRIBFTTA`, `53=704`, `54=amount`, `58=VN`, `62/08=refCode`, `63=CRC16`) directly in Java (`VietQrGenerator`) and render scannable QR canvases locally in Vue 3 via `qrcode`.

---

## ADR-07: Zero-Dependency JDK 21 RBAC & Tenant Unit Isolation

**Context:** Apartment billing contains private financial records; tenants must access only their own invoices and QR codes without seeing building-wide accounting ledgers or other tenants' balances.

**Decision:**
- Implement `PBKDF2WithHmacSHA256` password hashing (600,000 iterations as OWASP recommends, named in the hash, 16-byte random salt, constant-time verify) and HS256 JWT signing/verification with pure JDK 21 `javax.crypto` primitives.
- Enforce `TENANT < ACCOUNTANT < LANDLORD` via `AuthInterceptor` + `@RequireRole`, filtering by the lease of the account (ADR-09) and returning `403 Forbidden` for invoices of other leases. Session, role and lease are read from the database on every request, not from the token (ADR-14).

---

## ADR-08: One Lock Order — Bank Event, Lease, Invoices

**Context:** A settlement locked the lease and changed invoices without locking them. A payment locked the invoice and then the lease. With five payments during a settlement, 31 of 40 trials ended with a ledger that disagreed with the invoices while the trial balance still said "balanced", and others ended in deadlocks.

**Decision:**
- Everything that changes money of a lease goes through `LeaseLocks`: the bank event first, then the lease, then its invoices ordered by month and id.
- Finding out which lease an invoice belongs to reads only that column. Loading the invoice before the lock would make JPA return the older copy after it.
- `@Version` on both tables turns a forgotten lock into an error instead of a lost payment.
- Payments of one lease wait for each other. That is a few milliseconds for a handful of people.

---

## ADR-09: Tenants Come In by Invitation and See One Lease

**Context:** Registration was open and asked for the unit. Anybody could type `P101` and read name, phone number, deposit and invoices. A new tenant also saw those of the previous one.

**Decision:**
- An invitation belongs to a lease (or to the role of accountant), works once and expires after seven days. Only its SHA-256 is stored. The code has 80 random bits, so guessing is hopeless without rate limits.
- The scope of a tenant is `app_users.lease_id`. Tenants of earlier releases start without one, because the unit they once typed proves nothing.
- A tenant who moves redeems a second code and then sees the new lease. The old one is no longer visible to them.

---

## ADR-10: The Database Guards the Ledger, and the Ledger Is Compared With the Rest

**Context:** Hibernate created the tables, with one foreign key and no other rule. "Immutable" was a habit. The trial balance only proves that each entry is balanced, not that the entries match the invoices.

**Decision:**
- Flyway owns the schema. `V1` is what earlier releases created, `V2` adds the rules, `V3` creates the invoices that ADR-05 now asks for, `V4` books the transfers of ADR-11 and adds the due date of ADR-12, `V5` adds the sessions of ADR-14, `V6` the reset codes of ADR-16, `V7` the landlords and bank accounts of ADR-18, `V8` the electricity prices of ADR-19, `V9` the connections of ADR-20, and Hibernate only validates.
- Triggers refuse `UPDATE`, `DELETE` and `TRUNCATE` on entries, lines and the audit trail, entries whose debits and credits differ when the transaction ends, and lines added to an entry later. The application still connects as owner of the tables, so this stops mistakes, not somebody who has the database password.
- Partial unique indexes allow one active lease per unit and one monthly invoice per lease and month, also when two requests arrive at once.
- `GET /v1/buildings/{id}/ledger-integrity` compares `1200` with what invoices still ask for, `2100` with tenant credit, `2190` with the transfers that wait and `2200` with deposits, in one statement. The web app shows the result next to the trial balance.
- Settings are checked before the migration runs, so a release that refuses to start has not touched the database.

---

## ADR-11: Money Is in the Ledger From the Day It Arrives

**Context:** A transfer without a reference code was only a row in the queue. Account `1100` was lower than the bank statement until somebody matched it, and money that was not rent stayed in the queue for ever. Credit of a tenant who had left could not be paid back in the ledger at all.

**Decision:**
- An unmatched transfer posts `DR 1100 / CR 2190` at once. Matching it posts `DR 2190 / CR 1200` (and `CR 2100` for the rest), so the cash is counted once.
- Every entry belongs to one building, and a transfer without a code does not say which. The optional `accountNo` of the webhook decides, or else the oldest building. If the match turns out to be in another building, the first one gives the money back (`TRANSFER_REASSIGNED`) and the right one receives it. Before the first building exists there is no ledger, and the match books everything.
- A landlord can take a waiting transfer out with a reason (`DR 2190 / CR 1100`): it went back to the sender, or it is private money on the same account. The event stays as `RETURNED`, so that a repeated webhook does not book it again.
- `POST /v1/leases/{id}/repay-credit` posts `DR 2100 / CR 1100`, up to the credit of the lease.
- `V4` books the transfers that wait at the time of the upgrade, dated to the upgrade. The ledger only takes new rows, and backdating would change days that somebody may have reported.

---

## ADR-12: A Late Fee Needs a Due Date and Has a Cap

**Context:** Invoices had no due date. Whoever pressed the button said how many days it was late, each press added a new fee that also counted earlier fees, and a debt of 30,000 VND got a fee of 50,000.

**Decision:**
- `invoices.due_date` is the day of issue in Vietnam plus `buildings.payment_term_days` (5 unless the landlord changes it, 0 to 60). A change counts for new invoices only.
- The server counts the days. Until the due date is over, every fee is refused.
- The fee in total is 1% per day of what is still due of the bill itself, at most 10%, at least 50,000 VND, and never more than that debt. Charging again adds only the difference to what was charged before.
- Payments count towards the bill first and then towards fees, so there is never a fee on a fee. Damage after a move-out carries none.
- Another amount (`customFeeVnd`) is possible up to what the rule allows after ten days.
- Nobody is charged automatically.

---

## ADR-13: Changing the Bank Account Changes Every Open Invoice

**Context:** The VietQR code is stored with the invoice. After a change of the account, open invoices would go on sending money to the old one.

**Decision:**
- `PUT /v1/buildings/{id}` rewrites the code of every open invoice in the same transaction. Paid and voided ones keep theirs.
- It locks all leases of the building in the order that a batch uses, then the building, then the open invoices. Billing takes a shared lock on the building, so an invoice is either written before the change and rewritten by it, or it waits and gets the new account.
- The audit trail records the account before and after. A building carries a version, and a form that was opened before somebody else's change gets `409` instead of putting the old account back.
- All payments of the building wait for that moment. The account changes once in years.

---

## ADR-14: A Session Can End Before Its Tokens Do, and Guessing Is Limited

**Context:** Tokens were only signed. Signing out removed them from the browser, a copied refresh token worked for seven days and could be renewed for ever, nobody could change a password, and an accountant who left kept access. Passwords could be guessed without limit.

**Decision:**
- `user_sessions` has one row per sign-in, and the access token names it. No row, no access: signing out, a new password and a closed account count with the next request. This costs one more lookup by primary key per request.
- A refresh token is 256 random bits, stored as SHA-256, and works once. Using it again within 30 seconds is allowed, because tabs renew at the same moment and answers get lost. After that it ends the session and leaves an audit record, because two people have it. Whoever uses a copied token within those 30 seconds is not noticed.
- A session ends after seven days without use and after 30 days in any case.
- A sign-in locks the account and looks again before it opens the session. A password that was changed or an account that was closed while the password was being checked does not get one.
- Ten attempts per account and address, and 50 per address, in 15 minutes. They are counted before the password is checked, so a hundred at once do not slip through, and a right password takes its attempt back. An IPv6 address counts as its /64. Unknown email addresses take as long as known ones, also those whose hash is from an earlier release.
- The address is the one of the connection. `X-Forwarded-For` counts only when the request comes from `TRUSTED_PROXY`. Trusting every private address, as Tomcat does by default, would let anybody in the same network make up a new one for each guess.
- There is no limit per account over all addresses. It would let anybody lock the landlord out. Against guessing from many addresses only the length of the password helps, until there is a second factor.
- Closing an account keeps its row, because the audit trail and invitations refer to it. Nobody can close their own account, so one landlord always remains.

---

## ADR-15: A Match Can Be Undone, and the Money Waits Again

**Context:** The queue preselected the first open invoice, and a wrong click could not be corrected: the ledger only grows, and a paid invoice cannot be voided. The same happened when a tenant used the code of an old bill.

**Decision:**
- `POST /v1/webhooks/{id}/undo-match` posts the reverse (`DR 1200` and `DR 2100` / `CR 2190`), opens the invoice again with a new VietQR and returns the transfer to the queue of that building. It needs a landlord and a reason, and works for automatic matches too.
- If part of the transfer became credit and that credit was used or paid back since, the undo is refused. Taking it back would leave the tenant with a negative balance that nobody agreed to.
- After a settlement it is allowed. The invoice is then a debt of somebody who has left, which is what happened.
- The queue chooses nothing in advance.

---

## ADR-16: A Forgotten Password Is Reset With a Code From a Person

**Context:** Nobody could reset a password. The landlord had to close the account and invite the person with another email address, and a landlord who forgot the password was locked out for good. There is no mail server, and a self-hosted installation for one house should not need one.

**Decision:**
- The landlord creates a code for a tenant or an accountant and hands it over. It has 80 random bits, works once and for 24 hours, and only its SHA-256 is stored. A new code replaces the one before. Closing the account or changing the password ends it.
- Using it ends every session, like a change of the password (ADR-14). Creating and using a code are both in the audit trail. A landlord could use the code themselves, and the person would notice by being signed out.
- There is no code for a landlord in the web app. An open window, or the public password of the demo landlord, would otherwise be enough to take the account over for good.
- A landlord gets a code from the server: with `RESET_CODE_FOR`, every start writes one to the log. Whoever can do that can read the database anyway. A password in the setting would stay in a file and undo a later change at every start.

---

## ADR-17: A Lease Can Change, and Bills That Are Out Do Not

**Context:** Nothing of a lease could be changed. A higher rent, a second person, a new meter or a typing error needed a settlement and a new lease.

**Decision:**
- `PUT /v1/leases/{id}` takes the whole contract of an active lease. Rent and people count from the next invoice on. Invoices keep the values they were issued with.
- Another deposit is money that changed hands, so the difference goes through the ledger (`DR 1100 / CR 2200`, or the reverse). Deposit and meters need a reason, and the audit trail has the values before and after.
- The form carries the version of the lease. A payment or a bill in between raises it too, so the form is refused more often than strictly needed. Merging field by field could put an old meter reading back.
- Voiding the last bill takes the meters back. If somebody changed the meters after that bill, voiding is refused with the readings to restore, because the next bill would start from a reading that nobody meant.
- The unit code stays, because invoices and their references carry it.

---

## ADR-18: Several Landlords on One Server

**Context:** Nothing said whose a building was. Every accountant and landlord saw every building, every waiting transfer and the whole audit trail. A second landlord needed a second installation.

**Decision:**
- An `organization` is a landlord with their buildings and people. Users, buildings, invitations, audit records and transfers carry it. Leases, invoices and journal entries follow from their building.
- `OrganizationGuard` checks every id that comes from outside, in the path and in the body, and answers `404` as if it did not exist. It reads only the owner and runs before the locks, because loading a lease or an invoice there would bring back the problem of ADR-08. A test calls every endpoint that the application really serves with the ids of somebody else, so a new one without the check fails.
- **The account that received the money decides whose transfer it is,** and the code only within that landlord. Otherwise a tenant with an account of their own on this server could send the rent there with the code of another landlord, and that invoice would be paid.
- An unknown account with a valid code is not paid and not lost: it waits in the queue of that landlord with a warning, and in no ledger until somebody matches it.
- `bank_accounts` keeps every account that a building has or had, and the primary key decides between two landlords who enter the same one. An account stays with its landlord after a change, because tenants go on paying to it. A transfer holds a shared lock on its account until it is stored, so that a landlord who enters the account at that moment still finds it. Nobody proves that an account is theirs: whoever runs the server knows the landlords and can hand one over.
- Everybody knows the passwords of the demo. The API therefore refuses to start as a demo where a real landlord has an account. It checks that before the migration, so that the release before still runs on the database. A landlord who takes over the data of a demo finds every other account there closed and every invitation expired, because anybody could have made them. Separating the two inside one server left too many shared things: transfer ids, account numbers and email addresses.
- A tenant who moves takes the account along. Open reset codes and all other sessions end, because the landlord before may have made them.

**Accepted:**
- With several landlords, a transfer without a code to an account that nobody has is shown to nobody, also if only one of them has a building. The money may be for the other one.
- Entering an account that is taken, or registering an address that is taken, tells that somebody here has it.
- The webhook does not name the bank of the receiving account, so two landlords cannot have the same number at two banks.
- The application checks, not the database. Row-level security would be a second layer, if one server ever holds landlords who do not know its owner.
- The secret of `/v1/webhooks/bank` speaks for every account on the server, so only the operator has it. Landlords connect their own bank as in ADR-20.

---

## ADR-19: Electricity Costs What the State Says for That Month

**Context:** Six prices from November 2023 were in the code. The state changed them three times since, the last time to five tiers, and publishes them before VAT, which was missing. Every unit got the quota of a household, also for 18 days or for one student. The bill rounded electricity to 1,000 VND, so the tiers did not add up to it.

**Decision:**
- `electricity_prices` holds the tiers of each decision with its first day, `electricity_vat` the rates. A bill takes what counted on its days. A month before the first known price is refused, not guessed. All landlords share these tables, and only the operator writes to them, because a wrong price would hit everybody.
- If a price changes inside a billed month, use and quota are split by days, as article 12 clause 8 of Circular 60/2025/TT-BCT says for meters without remote reading. The VAT is the one of the last billed day.
- `unit_leases.electricity_quota` follows clause 5: `HOUSEHOLD` (a family, one quota), `PER_PERSON` (students and workers who share, a quarter each), `UNDECLARED` (everything at the price of 101 to 200 kWh). Existing leases stay at one household.
- Part of a month gets that part of each tier. Limits go to the nearest kWh. The circular asks for the actual days and says nothing about rounding.
- No rounding to 1,000 VND: the total could end above the bill of the power company, which the circular forbids. `elec_amount_vnd` contains the VAT, `elec_vat_vnd` says how much, and lines plus VAT are the amount.
- Bills keep the lines they were made with. Nothing recalculates them, so new prices never change an old bill.

**Limits:** More than four people who share count linearly (five are 1¼), which the circular does not spell out. The app asks for a number of days and not for dates: it takes the last days of the month if the lease has no bill for an earlier one, and else the first days, which only matters if a price changes in that month. VAT goes through as a cost in `4200`; RentLedger is no tax invoice.

---

## ADR-20: SePay Speaks for One Landlord

**Context:** The webhook had a format that nobody sends, and one secret for the whole server. SePay reports transfers in a format of its own, signs them with a key per webhook, and every landlord has their own account there.

**Decision:**
- Each landlord has at most one connection: an address with a random id, and a key. A new one ends the one before.
- The key is an HMAC of the id under the secret of the server and is not stored. A copy of the database is not enough to forge a transfer. Whoever takes over a demo starts without its connection, because anybody could have kept the key.
- **A landlord can sign anything with their key, so a message counts only for them.** It pays an invoice only if invoice and account are both theirs. Everything else waits in their own queue, and in no ledger if the account is not theirs. The number of a transfer contains their organization, so that nobody can use up the numbers of somebody else.
- The number SePay gives a transfer (`id`) decides whether it came before. Retries and replays keep it.
- The receiving account is the virtual one (`subAccount`) if a building of this landlord has it, or else `accountNumber`. SePay also puts marks from the memo into `subAccount`.
- Money that leaves, and messages without a number or an amount, are accepted and not booked. “Test send” uses the number 0 and an invented amount.
- The answer is exactly `{"success": true}`, because SePay takes everything else for a failure.
- **The timestamp is signed but its age is not checked.** SePay recommends five minutes and does not say whether a retry is signed again. If not, the check would refuse rent that comes late. Without it, an old message that somebody sends again counts once anyway.

**Limits:** Built from the documentation, not tried with a real SePay account. The same account through SePay and `/v1/webhooks/bank` counts twice, because the two number transfers differently. RentLedger does not notice when SePay stops sending; it only shows when the last message arrived. The time of the transfer at the bank is not stored, only when it arrived here.

---

## ADR-21: The Real Codes Decide What Is a Code

**Context:** A regular expression looked for the code as a word of its own. Banks put text in front and behind, stick it to the code or split it, and then the money waited in the queue although the code was there. If a text named two invoices, only the first counted, also if it was paid already. The queue gave no hint who had paid.

**Decision:**
- `TransferMemo` drops accents, spaces and punctuation, and takes every piece that starts with `RL` and a month as a candidate. **A candidate counts only if an invoice has exactly this code.** So a wrong guess about where the code ends finds nothing instead of something wrong, and codes of all releases work.
- Reference codes stay as they are. A check digit would add nothing, because a mistyped code is not the code of an invoice, and the month and the unit in it help people who read a bank statement.
- If it is known whose transfer it is (ADR-18), only codes of that landlord count, and nothing in the answer tells that a code of somebody else exists. Because pieces are looked up, one text could otherwise try out many codes.
- If several codes are found: first those that still ask for money, then the order of the text. A code that is only the beginning of another one that was found does not count. The leases of all of them are locked first, sorted as in ADR-08, and then the choice is made. Before that, two transfers at once with the same two codes both paid the first invoice.
- **Everything else only suggests.** `MatchSuggestions` compares waiting transfers with the open invoices of the landlord by code with a wrong or missing end, phone, name, room and amount. ADR-04 stays: nothing is chosen in advance and a person confirms, because names and amounts are not unique. A code with a wrong end first says which tenant, over paid invoices as well, because the code of unit P3 can look like the beginning of one of unit P302.
- It shows the invoices with the most signs, and none if more than three are equally good. In a house where all rents are the same, the amount alone says nothing.

**Limits:** The texts in the tests are made up after known forms, not taken from real transfers. Only the first 2,000 characters are read. Suggestions are computed whenever the page loads: about 200 waiting transfers against 400 open invoices took 0.15 seconds, and 1.7 seconds with 200 more that were made to be slow.

---

## ADR-22: What Is Left of a Transfer Pays the Next Debt of the Same Tenant

**Context:** A tenant used the QR code of last month again, or paid two months with one transfer. The rest became credit, the other invoice stayed open, became overdue and could get a late fee, although the money was there.

**Decision:**
- The rest pays other open invoices **of the same lease**, in the transaction of the transfer: those that its text names, then the oldest month. What is still left is credit, as before.
- If the text also names an open invoice of another lease, the rest stays credit. Somebody paid for two rooms, and a person decides. After a manual match against the text, the text no longer counts.
- **Only the money of this transfer.** Older credit may be there because the landlord issued an invoice without using it.
- In the ledger the whole rest goes to `2100` first, and each part from there to the invoice (`DR 2100 / CR 1200`), like credit that somebody applies. `surplus_payments` remembers the parts, so that an undo (ADR-15) takes all of them back.
- A landlord can take credit back from an invoice. Otherwise a wrong invoice that was paid by itself could not be voided any more, once the rest of the credit was used. This also helps with credit that was applied when the invoice was issued.

**Limits:** One transfer cannot be split over two tenants. After credit was paid back in cash, the match it came from cannot be undone.
