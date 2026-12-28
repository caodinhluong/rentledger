-- A session lives in the database, so that it can end before its tokens do. Tokens of earlier releases belong to no session.
CREATE TABLE user_sessions (
  id UUID PRIMARY KEY,
  user_id UUID NOT NULL REFERENCES app_users (id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX user_sessions_user ON user_sessions (user_id);

-- Every refresh token works once. Used ones stay, because a second use tells that somebody copied one.
CREATE TABLE refresh_tokens (
  token_hash VARCHAR(64) PRIMARY KEY,
  session_id UUID NOT NULL REFERENCES user_sessions (id) ON DELETE CASCADE,
  used_at TIMESTAMPTZ
);
CREATE INDEX refresh_tokens_session ON refresh_tokens (session_id);

CREATE TABLE sign_in_attempts (
  key_hash VARCHAR(64) PRIMARY KEY,
  attempts INTEGER NOT NULL,
  window_ends TIMESTAMPTZ NOT NULL
);
CREATE INDEX sign_in_attempts_window ON sign_in_attempts (window_ends);

ALTER TABLE app_users ADD COLUMN closed_at TIMESTAMPTZ;

CREATE INDEX bank_webhook_events_invoice ON bank_webhook_events (matched_invoice_id);
