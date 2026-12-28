-- One open code per account. A new one replaces the one before.
CREATE TABLE password_resets (
  user_id UUID PRIMARY KEY REFERENCES app_users (id),
  code_hash VARCHAR(64) NOT NULL UNIQUE,
  expires_at TIMESTAMPTZ NOT NULL
);
