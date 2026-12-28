package db.migration;

import dev.rentledger.domain.VietQrGenerator;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.time.YearMonth;
import java.util.Map;
import java.util.UUID;

/**
 * Earlier releases booked damage beyond the deposit as a receivable without an invoice. Nobody could pay it,
 * and the comparison of ledger and invoices would report it for ever. In Java because of the VietQR payload.
 */
public class V3__Invoices_for_unpaid_damage extends BaseJavaMigration {

    @Override
    public void migrate(Context context) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(context.getConnection(), true));
        // The entry names the unit only. Its lease is the one that was settled at that moment.
        for (Map<String, Object> debt : jdbc.queryForList("""
                SELECT e.posted_at, to_char(e.posted_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'YYYY-MM') AS month, d.amount,
                       l.id AS lease_id, l.unit_code, b.bank_bin, b.bank_account_no
                FROM journal_entries e
                JOIN buildings b ON b.id = e.building_id
                JOIN LATERAL (SELECT SUM(debit_vnd)::bigint AS amount FROM journal_lines
                              WHERE entry_id = e.id AND account_code = '1200' AND debit_vnd > 0) d ON d.amount > 0
                JOIN LATERAL (SELECT id, unit_code FROM unit_leases
                              WHERE building_id = e.building_id AND 'SETTLE-' || unit_code = e.external_ref AND settled_at IS NOT NULL
                              ORDER BY abs(extract(epoch FROM settled_at - e.posted_at)) LIMIT 1) l ON true
                WHERE e.event_type = 'DEPOSIT_SETTLEMENT'""")) {
            String month = (String) debt.get("month");
            String code = VietQrGenerator.newReferenceCode(month, (String) debt.get("unit_code"));
            long amount = (Long) debt.get("amount");
            String qr = VietQrGenerator.buildDynamicPayload((String) debt.get("bank_bin"), (String) debt.get("bank_account_no"), amount, code);
            jdbc.update("""
                    INSERT INTO invoices (id, kind, building_id, lease_id, unit_code, tenant_name, billing_period, reference_code, vietqr_payload,
                      status, issued_at, late_fee_vnd, total_amount_vnd, paid_amount_vnd, credit_applied_vnd, rent_amount_vnd, service_fee_vnd,
                      elec_amount_vnd, water_amount_vnd, elec_kwh, water_m3, elec_breakdown_json, days_occupied, days_in_month,
                      prev_elec_meter, prev_water_meter)
                    SELECT ?, 'SETTLEMENT', building_id, id, unit_code, tenant_name, ?, ?, ?,
                      'UNPAID', ?, ?, ?, 0, 0, 0, 0, 0, 0, 0, 0, '[]', 0, ?, last_elec_meter, last_water_meter
                    FROM unit_leases WHERE id = ?""",
                    UUID.randomUUID(), month, code, qr, debt.get("posted_at"), amount, amount,
                    YearMonth.parse(month).lengthOfMonth(), debt.get("lease_id"));
        }
    }
}
