-- Runs in one transaction: either all of it is in place afterwards, or nothing has changed.

-- One spelling per month. Without it "2027-1" and "202701" were two more months.
UPDATE invoices SET billing_period = left(billing_period, 4) || '-' || right(billing_period, 2)
  WHERE billing_period ~ '^20\d{2}(0[1-9]|1[0-2])$';
UPDATE invoices SET billing_period = left(billing_period, 5) || '0' || right(billing_period, 1)
  WHERE billing_period ~ '^20\d{2}-[1-9]$';

-- What the rules below would refuse. Which record is the right one is not for a script to decide.
DO $$
DECLARE
  found TEXT;
BEGIN
  SELECT string_agg(problem, E'\n') INTO found FROM (
    SELECT 'invoice ' || reference_code || ' has the month "' || billing_period || '"' AS problem
      FROM invoices WHERE status <> 'VOIDED' AND billing_period !~ '^20\d{2}-(0[1-9]|1[0-2])$'
    UNION ALL
    SELECT 'unit ' || min(unit_code) || ' has several invoices for ' || billing_period || ': ' || string_agg(reference_code, ', ')
      FROM invoices WHERE status <> 'VOIDED' GROUP BY lease_id, billing_period HAVING count(*) > 1
    UNION ALL
    SELECT 'unit ' || unit_code || ' has several active leases: ' || string_agg(tenant_name || ' (' || id || ')', ', ')
      FROM unit_leases WHERE active GROUP BY building_id, unit_code HAVING count(*) > 1
    UNION ALL
    SELECT 'invoice ' || reference_code || ' has ' || paid_amount_vnd || ' of ' || total_amount_vnd || ' VND paid and the status ' || status
      FROM invoices WHERE NOT (paid_amount_vnd BETWEEN 0 AND total_amount_vnd)
  ) problems;
  IF found IS NOT NULL THEN
    RAISE EXCEPTION E'Please correct these records, then start again. For an unpaid invoice it is enough to void it in the earlier release:\n%', found;
  END IF;
END $$;

-- A repeated transfer has to be recognised with and without spaces around its number.
UPDATE bank_webhook_events e SET external_tx_id = btrim(external_tx_id)
  WHERE external_tx_id <> btrim(external_tx_id)
    AND NOT EXISTS (SELECT 1 FROM bank_webhook_events o WHERE o.id <> e.id AND btrim(o.external_tx_id) = btrim(e.external_tx_id));

-- A tenant sees one lease, given by an invitation. Until now everybody could claim any unit when registering,
-- so app_users.unit_code proves nothing. It stays as a note for the landlord, and nobody reads it any more.
ALTER TABLE app_users ADD COLUMN lease_id UUID REFERENCES unit_leases (id);
CREATE INDEX app_users_lease ON app_users (lease_id);

CREATE TABLE invitations (
  id UUID PRIMARY KEY,
  code_hash VARCHAR(64) NOT NULL UNIQUE,
  role VARCHAR(20) NOT NULL CHECK (role IN ('TENANT', 'ACCOUNTANT')),
  lease_id UUID REFERENCES unit_leases (id),
  created_by VARCHAR(255) NOT NULL,
  created_at TIMESTAMPTZ(6) NOT NULL,
  expires_at TIMESTAMPTZ(6) NOT NULL,
  used_at TIMESTAMPTZ(6),
  used_by UUID REFERENCES app_users (id),
  CHECK ((role = 'TENANT') = (lease_id IS NOT NULL)),
  CHECK ((used_at IS NULL) = (used_by IS NULL))
);

ALTER TABLE unit_leases
  ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
  ADD FOREIGN KEY (building_id) REFERENCES buildings (id),
  ADD CONSTRAINT unit_leases_balances CHECK (security_deposit_vnd >= 0 AND credit_balance_vnd >= 0),
  ADD CONSTRAINT unit_leases_status CHECK (status IN ('ACTIVE', 'SETTLED') AND active = (status = 'ACTIVE'));
CREATE UNIQUE INDEX unit_leases_one_active ON unit_leases (building_id, unit_code) WHERE active;

ALTER TABLE invoices
  ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN kind VARCHAR(20) NOT NULL DEFAULT 'MONTHLY' CHECK (kind IN ('MONTHLY', 'SETTLEMENT')),
  ALTER COLUMN void_reason TYPE TEXT,
  ADD FOREIGN KEY (building_id) REFERENCES buildings (id),
  ADD FOREIGN KEY (lease_id) REFERENCES unit_leases (id),
  ADD CONSTRAINT invoices_period CHECK (status = 'VOIDED' OR billing_period ~ '^20\d{2}-(0[1-9]|1[0-2])$'),
  ADD CONSTRAINT invoices_paid CHECK (credit_applied_vnd >= 0 AND CASE status
    WHEN 'UNPAID' THEN paid_amount_vnd = 0 AND total_amount_vnd > 0
    WHEN 'PARTIALLY_PAID' THEN paid_amount_vnd > 0 AND paid_amount_vnd < total_amount_vnd
    WHEN 'PAID' THEN paid_amount_vnd = total_amount_vnd
    WHEN 'VOIDED' THEN paid_amount_vnd = 0
    ELSE FALSE END);
CREATE UNIQUE INDEX invoices_one_per_month ON invoices (lease_id, billing_period) WHERE kind = 'MONTHLY' AND status <> 'VOIDED';
CREATE INDEX invoices_lease ON invoices (lease_id);

ALTER TABLE bank_webhook_events
  ALTER COLUMN raw_memo TYPE TEXT,
  ADD FOREIGN KEY (matched_invoice_id) REFERENCES invoices (id),
  ADD CONSTRAINT bank_webhook_events_amount CHECK (amount_vnd > 0 AND overpayment_vnd BETWEEN 0 AND amount_vnd),
  ADD CONSTRAINT bank_webhook_events_matched CHECK ((outcome = 'UNMATCHED') = (matched_invoice_id IS NULL));
CREATE INDEX bank_webhook_events_received ON bank_webhook_events (received_at);

ALTER TABLE journal_entries
  ALTER COLUMN description TYPE TEXT,
  ADD FOREIGN KEY (building_id) REFERENCES buildings (id),
  ADD FOREIGN KEY (invoice_id) REFERENCES invoices (id);
CREATE INDEX journal_entries_building ON journal_entries (building_id, posted_at);

ALTER TABLE journal_lines
  ADD CONSTRAINT journal_lines_one_side CHECK (debit_vnd >= 0 AND credit_vnd >= 0 AND (debit_vnd = 0) <> (credit_vnd = 0));
CREATE INDEX journal_lines_entry ON journal_lines (entry_id);

CREATE INDEX audit_logs_created ON audit_logs (created_at);

-- The ledger and the audit trail only grow. This stops mistakes of the application and of people,
-- not an owner of the tables, who can remove the trigger.
CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% only takes new rows. Post a reversal instead', TG_TABLE_NAME USING ERRCODE = 'integrity_constraint_violation';
END $$;

CREATE TRIGGER journal_entries_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON journal_entries
  FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER journal_lines_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON journal_lines
  FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER audit_logs_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_logs
  FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();

-- An entry is complete when its transaction ends: debits equal credits, and nobody adds a line later.
-- ponytail: after a savepoint xmin is the subtransaction, and lines would be refused. Nothing here uses savepoints.
CREATE FUNCTION refuse_late_line() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM journal_entries WHERE id = NEW.entry_id AND xmin <> pg_current_xact_id()::xid) THEN
    RAISE EXCEPTION 'Journal entry % is already posted', NEW.entry_id USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER journal_lines_with_entry BEFORE INSERT ON journal_lines
  FOR EACH ROW EXECUTE FUNCTION refuse_late_line();

CREATE FUNCTION check_entry_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  debits NUMERIC;
  credits NUMERIC;
BEGIN
  SELECT COALESCE(SUM(debit_vnd), 0), COALESCE(SUM(credit_vnd), 0) INTO debits, credits
    FROM journal_lines WHERE entry_id = NEW.id;
  IF debits = 0 OR debits <> credits THEN
    RAISE EXCEPTION 'Journal entry % is not balanced: debits % and credits %', NEW.id, debits, credits
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NULL;
END $$;
-- Lines only come with their entry, so checking each new entry once is enough.
CREATE CONSTRAINT TRIGGER journal_entries_balanced AFTER INSERT ON journal_entries
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_entry_balance();
