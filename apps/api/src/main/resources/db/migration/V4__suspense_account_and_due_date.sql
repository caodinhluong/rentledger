-- Until now an invoice said nothing about when it had to be paid.
ALTER TABLE buildings
  ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
  ADD COLUMN payment_term_days INTEGER NOT NULL DEFAULT 5 CHECK (payment_term_days BETWEEN 0 AND 60);
ALTER TABLE invoices ADD COLUMN due_date DATE;
UPDATE invoices SET due_date = (issued_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date + 5;
ALTER TABLE invoices ALTER COLUMN due_date SET NOT NULL;

-- The building whose ledger took a transfer in before anybody knew what it paid for.
ALTER TABLE bank_webhook_events
  ADD COLUMN building_id UUID REFERENCES buildings (id),
  DROP CONSTRAINT bank_webhook_events_matched,
  ADD CONSTRAINT bank_webhook_events_matched
    CHECK ((outcome IN ('UNMATCHED', 'RETURNED')) = (matched_invoice_id IS NULL));

-- Transfers that still wait are money in the bank, and the ledger did not know about them.
-- Which of several buildings they belong to turns out when they are matched.
DO $$
DECLARE
  house UUID := (SELECT id FROM buildings ORDER BY created_at, id LIMIT 1);
  waiting RECORD;
  entry UUID;
BEGIN
  IF house IS NULL THEN RETURN; END IF;
  FOR waiting IN SELECT * FROM bank_webhook_events WHERE outcome = 'UNMATCHED' ORDER BY received_at LOOP
    entry := gen_random_uuid();
    INSERT INTO journal_entries (id, building_id, event_type, external_ref, description, posted_at)
      VALUES (entry, house, 'TRANSFER_UNMATCHED', waiting.external_tx_id,
        'Bank transfer ' || waiting.external_tx_id || ' of '
          || to_char(waiting.received_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'YYYY-MM-DD') || ' waits for its invoice', now());
    INSERT INTO journal_lines (id, entry_id, account_code, account_name, debit_vnd, credit_vnd) VALUES
      (gen_random_uuid(), entry, '1100', 'Bank Operating Cash', waiting.amount_vnd, 0),
      (gen_random_uuid(), entry, '2190', 'Unidentified Transfers', 0, waiting.amount_vnd);
    UPDATE bank_webhook_events SET building_id = house WHERE id = waiting.id;
  END LOOP;
END $$;
