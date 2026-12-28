-- The tables as releases before the first migration created them. Databases of those releases skip this file.

CREATE TABLE app_users (
    id uuid NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    email character varying(255) NOT NULL,
    name character varying(255) NOT NULL,
    password_hash character varying(255) NOT NULL,
    role character varying(255) NOT NULL,
    unit_code character varying(255)
);

CREATE TABLE audit_logs (
    id uuid NOT NULL,
    action character varying(255) NOT NULL,
    actor_email character varying(255) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    detail text NOT NULL,
    resource_id character varying(255) NOT NULL,
    resource_type character varying(255) NOT NULL
);

CREATE TABLE bank_webhook_events (
    id uuid NOT NULL,
    amount_vnd bigint NOT NULL,
    bank_code character varying(255) NOT NULL,
    external_tx_id character varying(255) NOT NULL,
    extracted_ref_code character varying(255),
    manually_matched_by character varying(255),
    matched_at timestamp(6) with time zone,
    matched_invoice_id uuid,
    outcome character varying(255) NOT NULL,
    overpayment_vnd bigint NOT NULL,
    raw_memo character varying(255) NOT NULL,
    received_at timestamp(6) with time zone NOT NULL
);

CREATE TABLE buildings (
    id uuid NOT NULL,
    address character varying(255) NOT NULL,
    bank_account_name character varying(255) NOT NULL,
    bank_account_no character varying(255) NOT NULL,
    bank_bin character varying(255) NOT NULL,
    bank_name character varying(255) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    flat_elec_price_vnd bigint NOT NULL,
    name character varying(255) NOT NULL,
    service_fee_per_person_vnd bigint NOT NULL,
    use_evn_progressive boolean NOT NULL,
    water_price_vnd bigint NOT NULL
);

CREATE TABLE invoices (
    id uuid NOT NULL,
    billing_period character varying(255) NOT NULL,
    building_id uuid NOT NULL,
    credit_applied_vnd bigint NOT NULL,
    days_in_month integer NOT NULL,
    days_occupied integer NOT NULL,
    elec_amount_vnd bigint NOT NULL,
    elec_breakdown_json text NOT NULL,
    elec_kwh integer NOT NULL,
    issued_at timestamp(6) with time zone NOT NULL,
    late_fee_vnd bigint NOT NULL,
    lease_id uuid NOT NULL,
    paid_amount_vnd bigint NOT NULL,
    paid_at timestamp(6) with time zone,
    prev_elec_meter integer NOT NULL,
    prev_water_meter integer NOT NULL,
    reference_code character varying(255) NOT NULL,
    rent_amount_vnd bigint NOT NULL,
    service_fee_vnd bigint NOT NULL,
    status character varying(255) NOT NULL,
    tenant_name character varying(255) NOT NULL,
    total_amount_vnd bigint NOT NULL,
    unit_code character varying(255) NOT NULL,
    vietqr_payload text NOT NULL,
    void_reason character varying(255),
    voided_at timestamp(6) with time zone,
    water_amount_vnd bigint NOT NULL,
    water_m3 integer NOT NULL
);

CREATE TABLE journal_entries (
    id uuid NOT NULL,
    building_id uuid NOT NULL,
    description character varying(255) NOT NULL,
    event_type character varying(255) NOT NULL,
    external_ref character varying(255),
    invoice_id uuid,
    posted_at timestamp(6) with time zone NOT NULL
);

CREATE TABLE journal_lines (
    id uuid NOT NULL,
    account_code character varying(255) NOT NULL,
    account_name character varying(255) NOT NULL,
    credit_vnd bigint NOT NULL,
    debit_vnd bigint NOT NULL,
    entry_id uuid NOT NULL
);

CREATE TABLE unit_leases (
    id uuid NOT NULL,
    active boolean NOT NULL,
    building_id uuid NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    credit_balance_vnd bigint NOT NULL,
    last_elec_meter integer NOT NULL,
    last_water_meter integer NOT NULL,
    monthly_rent_vnd bigint NOT NULL,
    occupants integer NOT NULL,
    security_deposit_vnd bigint NOT NULL,
    settled_at timestamp(6) with time zone,
    status character varying(255) NOT NULL,
    tenant_name character varying(255) NOT NULL,
    tenant_phone character varying(255),
    unit_code character varying(255) NOT NULL
);

ALTER TABLE ONLY app_users
    ADD CONSTRAINT app_users_pkey PRIMARY KEY (id);

ALTER TABLE ONLY audit_logs
    ADD CONSTRAINT audit_logs_pkey PRIMARY KEY (id);

ALTER TABLE ONLY bank_webhook_events
    ADD CONSTRAINT bank_webhook_events_pkey PRIMARY KEY (id);

ALTER TABLE ONLY buildings
    ADD CONSTRAINT buildings_pkey PRIMARY KEY (id);

ALTER TABLE ONLY app_users
    ADD CONSTRAINT idx_app_users_email UNIQUE (email);

ALTER TABLE ONLY invoices
    ADD CONSTRAINT idx_invoices_ref_code UNIQUE (reference_code);

ALTER TABLE ONLY bank_webhook_events
    ADD CONSTRAINT idx_webhook_external_tx UNIQUE (external_tx_id);

ALTER TABLE ONLY invoices
    ADD CONSTRAINT invoices_pkey PRIMARY KEY (id);

ALTER TABLE ONLY journal_entries
    ADD CONSTRAINT journal_entries_pkey PRIMARY KEY (id);

ALTER TABLE ONLY journal_lines
    ADD CONSTRAINT journal_lines_pkey PRIMARY KEY (id);

ALTER TABLE ONLY unit_leases
    ADD CONSTRAINT unit_leases_pkey PRIMARY KEY (id);

CREATE INDEX idx_invoices_building_period ON invoices USING btree (building_id, billing_period);

ALTER TABLE ONLY journal_lines
    ADD CONSTRAINT fk929m0vkbm1gy2ou3fevsh3tdc FOREIGN KEY (entry_id) REFERENCES journal_entries(id);
