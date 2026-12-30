-- One SePay webhook per landlord. The key is not here: it comes from the id and the secret of the server.
CREATE TABLE sepay_connections (
  organization_id UUID PRIMARY KEY REFERENCES organizations (id),
  id UUID NOT NULL UNIQUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_message_at TIMESTAMPTZ
);
