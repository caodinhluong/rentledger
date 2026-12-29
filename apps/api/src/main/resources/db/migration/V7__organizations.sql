-- Until now one installation was one landlord: everybody with a role saw every building. An organization is
-- a landlord with their buildings and people. Everything that is here already belongs together and stays so.
CREATE TABLE organizations (
  id UUID PRIMARY KEY,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

DO $$
DECLARE
  house UUID;
  owned TEXT;
BEGIN
  IF EXISTS (SELECT 1 FROM app_users) OR EXISTS (SELECT 1 FROM buildings) OR EXISTS (SELECT 1 FROM audit_logs)
      OR EXISTS (SELECT 1 FROM bank_webhook_events) THEN
    INSERT INTO organizations (id) VALUES (gen_random_uuid()) RETURNING id INTO house;
  END IF;
  -- As a default, because the audit trail refuses an UPDATE
  FOREACH owned IN ARRAY ARRAY['app_users', 'buildings', 'invitations', 'audit_logs', 'bank_webhook_events'] LOOP
    EXECUTE format('ALTER TABLE %I ADD COLUMN organization_id UUID DEFAULT %L REFERENCES organizations (id)', owned, house);
    EXECUTE format('ALTER TABLE %I ALTER COLUMN organization_id DROP DEFAULT', owned);
  END LOOP;
END $$;

ALTER TABLE app_users ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE buildings ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE invitations ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE audit_logs ALTER COLUMN organization_id SET NOT NULL;
COMMENT ON COLUMN bank_webhook_events.organization_id IS 'Null: nobody knows yet whose money this is';

-- Every account that a building has or had. It never goes to another landlord by itself.
CREATE TABLE bank_accounts (
  account_no VARCHAR(255) PRIMARY KEY,
  organization_id UUID NOT NULL REFERENCES organizations (id)
);
INSERT INTO bank_accounts SELECT DISTINCT upper(bank_account_no), organization_id FROM buildings;
ALTER TABLE bank_webhook_events ADD COLUMN account_no VARCHAR(255);

CREATE INDEX app_users_organization ON app_users (organization_id);
CREATE INDEX buildings_organization ON buildings (organization_id);
CREATE INDEX audit_logs_organization ON audit_logs (organization_id, created_at);
CREATE INDEX bank_webhook_events_organization ON bank_webhook_events (organization_id, received_at);
