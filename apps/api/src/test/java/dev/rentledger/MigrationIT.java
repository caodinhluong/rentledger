package dev.rentledger;

import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.domain.VietQrGenerator;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.Connection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A database that Hibernate created, in a schema of its own. */
class MigrationIT {

    private final String schema = "upgrade_" + UUID.randomUUID().toString().substring(0, 8);
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            env("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5436/rentledger_test"),
            env("SPRING_DATASOURCE_USERNAME", "rentledger"),
            env("SPRING_DATASOURCE_PASSWORD", "rentledger_dev"));
    private JdbcTemplate jdbc;

    private static String env(String name, String fallback) {
        return Optional.ofNullable(System.getenv(name)).orElse(fallback);
    }

    @BeforeEach
    void earlierRelease() throws Exception {
        new JdbcTemplate(source).execute("CREATE SCHEMA " + schema);
        source.setUrl(source.getUrl() + "?currentSchema=" + schema);
        jdbc = new JdbcTemplate(source);
        try (Connection c = source.getConnection()) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("db/migration/V1__baseline.sql"));
        }
        jdbc.execute("""
            INSERT INTO buildings VALUES (md5('b')::uuid, 'A', 'N', '1', '970422', 'MB', now(), 3800, 'House', 150000, true, 25000);
            INSERT INTO app_users VALUES (gen_random_uuid(), now(), 'claims@example.test', 'X', 'hash', 'TENANT', 'P1');
            INSERT INTO audit_logs VALUES (gen_random_uuid(), 'x', 'claims@example.test', now(), '', 'x', 'x');
            """);
        lease("l1", "P1", true);
        invoice("i1", "l1", "2026-11", "UNPAID", 0);
        invoice("i2", "l1", "202612", "PARTIALLY_PAID", 40);
        invoice("i3", "l1", "2027-1", "PAID", 100);
        invoice("i4", "l1", "2027-01", "VOIDED", 0);
        jdbc.execute("INSERT INTO bank_webhook_events VALUES (gen_random_uuid(), 5, 'MB', ' FT1 ', null, null, null, null, 'UNMATCHED', 0, '', now())");
    }

    @AfterEach
    void drop() {
        jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private void lease(String id, String unit, boolean active) {
        jdbc.update("INSERT INTO unit_leases VALUES (md5(?)::uuid, ?, md5('b')::uuid, now(), 0, 0, 0, 1, 1, 0, null, ?, 'T', '', ?)",
                id, active, active ? "ACTIVE" : "SETTLED", unit);
    }

    private void invoice(String id, String lease, String period, String status, long paid) {
        jdbc.update("""
            INSERT INTO invoices VALUES (md5(?)::uuid, ?, md5('b')::uuid, 0, 30, 30, 0, '[]', 0, now(), 0, md5(?)::uuid, ?, null,
              0, 0, ?, 100, 0, ?, 'T', 100, 'P1', 'qr', null, null, 0, 0)""", id, period, lease, paid, "REF-" + id, status);
    }

    private Flyway flyway() {
        return Flyway.configure().dataSource(source).schemas(schema).baselineOnMigrate(true).baselineVersion("1").load();
    }

    private void upgrade() {
        flyway().migrate();
    }

    @Test
    void keepsEveryRecordAndTrustsNoClaimedUnit() {
        upgrade();
        assertThat(jdbc.queryForList("SELECT billing_period || ' ' || status || ' ' || kind FROM invoices ORDER BY reference_code", String.class)).containsExactly(
                "2026-11 UNPAID MONTHLY", "2026-12 PARTIALLY_PAID MONTHLY", "2027-01 PAID MONTHLY", "2027-01 VOIDED MONTHLY");
        assertThat(jdbc.queryForMap("SELECT unit_code, lease_id FROM app_users")).containsEntry("unit_code", "P1").containsEntry("lease_id", null);
        assertThat(jdbc.queryForObject("SELECT external_tx_id FROM bank_webhook_events", String.class)).isEqualTo("FT1");
        assertThat(jdbc.queryForList("SELECT DISTINCT due_date - (issued_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date FROM invoices", Integer.class)).containsExactly(5);
        assertThat(jdbc.queryForList("""
            SELECT l.account_code || ' ' || l.debit_vnd || ' ' || l.credit_vnd FROM journal_lines l
            JOIN journal_entries e ON e.id = l.entry_id JOIN bank_webhook_events t ON t.external_tx_id = e.external_ref AND t.building_id = e.building_id
            ORDER BY 1""", String.class)).containsExactly("1100 5 0", "2190 0 5");
    }

    @Test
    void billsAndLeasesKeepTheElectricityTheyHad() {
        upgrade();
        assertThat(jdbc.queryForList("SELECT DISTINCT elec_vat_vnd || ' ' || coalesce(elec_vat_percent::text, 'none') || ' ' || total_amount_vnd FROM invoices", String.class))
                .containsExactly("0 none 100");
        assertThat(jdbc.queryForList("SELECT electricity_quota FROM unit_leases", String.class)).containsExactly("HOUSEHOLD");
    }

    @Test
    void everythingThatWasThereBelongsToOneLandlord() {
        upgrade();
        assertThat(jdbc.queryForList("""
            SELECT organization_id FROM app_users UNION SELECT organization_id FROM buildings
            UNION SELECT organization_id FROM audit_logs UNION SELECT organization_id FROM bank_webhook_events""", UUID.class))
                .containsExactlyElementsOf(jdbc.queryForList("SELECT id FROM organizations", UUID.class)).hasSize(1);
    }

    @Test
    void aTransferFromBeforeTheFirstBuildingStaysAsItIs() {
        jdbc.execute("TRUNCATE invoices, unit_leases, buildings CASCADE");
        upgrade();
        assertThat(jdbc.queryForMap("SELECT outcome, building_id FROM bank_webhook_events")).containsEntry("outcome", "UNMATCHED").containsEntry("building_id", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM journal_entries", Integer.class)).isZero();
    }

    /** A settlement of the earlier release: 70 of deposit, 100 of damage. */
    private void settlement(String entry, String unit, String when) {
        jdbc.update("INSERT INTO journal_entries VALUES (md5(?)::uuid, md5('b')::uuid, 'Move-out', 'DEPOSIT_SETTLEMENT', ?, null, ?::timestamptz)", entry, "SETTLE-" + unit, when);
        jdbc.update("""
            INSERT INTO journal_lines VALUES (gen_random_uuid(), '2200', 'x', 0, 70, md5(?)::uuid),
              (gen_random_uuid(), '1200', 'x', 0, 30, md5(?)::uuid), (gen_random_uuid(), '4300', 'x', 100, 0, md5(?)::uuid)""", entry, entry, entry);
    }

    @Test
    void damageThatWasOnlyADebitBecomesAnInvoiceOfTheRightLease() {
        lease("old", "P2", false);
        lease("new", "P2", false);
        jdbc.execute("UPDATE unit_leases SET settled_at = '2026-03-31 18:00:01Z' WHERE id = md5('old')::uuid");
        jdbc.execute("UPDATE unit_leases SET settled_at = '2026-09-01 08:00:01Z' WHERE id = md5('new')::uuid");
        settlement("e1", "P2", "2026-03-31 18:00:00Z");
        upgrade();
        Map<String, Object> bill = jdbc.queryForMap("""
            SELECT lease_id = md5('old')::uuid AS right_lease, billing_period, status, total_amount_vnd, reference_code, vietqr_payload
            FROM invoices WHERE kind = 'SETTLEMENT'""");
        assertThat(bill).containsEntry("right_lease", true).containsEntry("billing_period", "2026-04")
                .containsEntry("status", "UNPAID").containsEntry("total_amount_vnd", 30L);
        assertThat(VietQrGenerator.verifyCrc((String) bill.get("vietqr_payload"))).isTrue();
        assertThat(VietQrGenerator.extractReferenceCode((String) bill.get("reference_code"))).isPresent();
    }

    @Test
    void namesWhatItCannotDecideAndChangesNothing() {
        lease("l2", "P1", true);
        invoice("i5", "l1", "2026-12", "UNPAID", 0);
        invoice("i6", "l2", "banana", "UNPAID", 0);
        invoice("i7", "l2", "2026-10", "PAID", 120);
        assertThatThrownBy(this::upgrade).isInstanceOf(FlywayException.class)
                .hasMessageContaining("REF-i6 has the month \"banana\"")
                .hasMessageContaining("several invoices for 2026-12")
                .hasMessageContaining("REF-i2").hasMessageContaining("REF-i5")
                .hasMessageContaining("unit P1 has several active leases")
                .hasMessageContaining("REF-i7 has 120 of 100");
        assertThat(jdbc.queryForObject("SELECT billing_period FROM invoices WHERE reference_code = 'REF-i2'", String.class)).isEqualTo("202612");

        jdbc.execute("UPDATE unit_leases SET active = false, status = 'SETTLED' WHERE id = md5('l2')::uuid");
        jdbc.execute("UPDATE invoices SET status = 'VOIDED' WHERE reference_code = 'REF-i5'");
        jdbc.execute("UPDATE invoices SET status = 'VOIDED' WHERE reference_code = 'REF-i6'");
        jdbc.execute("UPDATE invoices SET paid_amount_vnd = 100 WHERE reference_code = 'REF-i7'");
        upgrade();
    }

    /** Everybody could sign in there with the public password. Nothing may change, so that the release before still runs. */
    @Test
    void aDemoDoesNotEvenMigrateWhereARealLandlordIs() {
        jdbc.execute("INSERT INTO app_users VALUES (gen_random_uuid(), now(), 'landlord@rentledger.dev', 'X', 'hash', 'LANDLORD', null)");
        jdbc.execute("INSERT INTO app_users VALUES (gen_random_uuid(), now(), 'real@example.test', 'X', 'hash', 'LANDLORD', null)");
        assertThatThrownBy(() -> start("true")).hasMessageContaining("A real landlord has an account here");
        assertThat(jdbc.queryForObject("SELECT to_regclass('invitations') IS NULL AND to_regclass('flyway_schema_history') IS NULL", Boolean.class)).isTrue();
        start("false");
        assertThatThrownBy(() -> start("true")).hasMessageContaining("A real landlord has an account here");
        jdbc.execute("UPDATE app_users SET closed_at = now() WHERE email = 'real@example.test'");
        start("true");
        jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        jdbc.execute("CREATE SCHEMA " + schema);
        start("true");
    }

    private void start(String demo) {
        String secret = "0123456789abcdef0123456789abcdef";
        new RentLedgerApplication().migrateAfterSettingsAreChecked(new RentLedgerProperties(secret, secret, demo, "", "", "")).migrate(flyway());
    }
}
