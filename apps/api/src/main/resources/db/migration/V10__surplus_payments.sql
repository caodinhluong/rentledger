-- What was left of a transfer after its invoice, and paid other open invoices of the same lease. Undoing the match needs it.
CREATE TABLE surplus_payments (
  id UUID PRIMARY KEY,
  transfer_id UUID NOT NULL REFERENCES bank_webhook_events (id),
  invoice_id UUID NOT NULL REFERENCES invoices (id),
  amount_vnd BIGINT NOT NULL CHECK (amount_vnd > 0),
  UNIQUE (transfer_id, invoice_id)
);
CREATE INDEX surplus_payments_invoice ON surplus_payments (invoice_id);
