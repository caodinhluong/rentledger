-- The retail prices of electricity for homes, before VAT. They were six numbers in the code, from 2023. Now a bill
-- takes the prices of its own month, and a new decision of the ministry is a few rows here and no new release.
CREATE TABLE electricity_prices (
  effective_from DATE NOT NULL,
  over_kwh INTEGER NOT NULL CHECK (over_kwh >= 0),
  price_vnd BIGINT NOT NULL CHECK (price_vnd > 0),
  decision VARCHAR(60) NOT NULL,
  PRIMARY KEY (effective_from, over_kwh)
);
COMMENT ON COLUMN electricity_prices.over_kwh IS 'The price counts above so many kWh a month of one household, up to the next row. Every date needs a row with 0';

INSERT INTO electricity_prices (effective_from, decision, over_kwh, price_vnd) VALUES
  ('2023-11-09', '2941/QĐ-BCT', 0, 1806), ('2023-11-09', '2941/QĐ-BCT', 50, 1866), ('2023-11-09', '2941/QĐ-BCT', 100, 2167),
  ('2023-11-09', '2941/QĐ-BCT', 200, 2729), ('2023-11-09', '2941/QĐ-BCT', 300, 3050), ('2023-11-09', '2941/QĐ-BCT', 400, 3151),
  ('2024-10-11', '2699/QĐ-BCT', 0, 1893), ('2024-10-11', '2699/QĐ-BCT', 50, 1956), ('2024-10-11', '2699/QĐ-BCT', 100, 2271),
  ('2024-10-11', '2699/QĐ-BCT', 200, 2860), ('2024-10-11', '2699/QĐ-BCT', 300, 3197), ('2024-10-11', '2699/QĐ-BCT', 400, 3302),
  ('2025-05-10', '1279/QĐ-BCT', 0, 1984), ('2025-05-10', '1279/QĐ-BCT', 50, 2050), ('2025-05-10', '1279/QĐ-BCT', 100, 2380),
  ('2025-05-10', '1279/QĐ-BCT', 200, 2998), ('2025-05-10', '1279/QĐ-BCT', 300, 3350), ('2025-05-10', '1279/QĐ-BCT', 400, 3460),
  ('2026-11-01', '2892/QĐ-BCT', 0, 1901), ('2026-11-01', '2892/QĐ-BCT', 100, 2289), ('2026-11-01', '2892/QĐ-BCT', 200, 2894),
  ('2026-11-01', '2892/QĐ-BCT', 400, 3456), ('2026-11-01', '2892/QĐ-BCT', 700, 3844);

-- 8% under the tax cut that was renewed until the end of 2026, 10% by law after it
CREATE TABLE electricity_vat (
  effective_from DATE PRIMARY KEY,
  percent INTEGER NOT NULL CHECK (percent BETWEEN 0 AND 100)
);
INSERT INTO electricity_vat VALUES ('2023-07-01', 8), ('2027-01-01', 10);

-- Until now every unit got the quota of one household
ALTER TABLE unit_leases ADD COLUMN electricity_quota VARCHAR(20) NOT NULL DEFAULT 'HOUSEHOLD'
  CHECK (electricity_quota IN ('HOUSEHOLD', 'PER_PERSON', 'UNDECLARED'));

-- Bills that are out stay as they are: no VAT on them
ALTER TABLE invoices ADD COLUMN elec_vat_vnd BIGINT NOT NULL DEFAULT 0;
ALTER TABLE invoices ADD COLUMN elec_vat_percent INTEGER;
