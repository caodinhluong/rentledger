package dev.rentledger;

import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.security.AuthService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RentLedgerApplication {
    public static void main(String[] args) {
        SpringApplication.run(RentLedgerApplication.class, args);
    }

    /** The settings and the demo are checked first: no release that will not start touches the database. */
    @Bean
    FlywayMigrationStrategy migrateAfterSettingsAreChecked(RentLedgerProperties settings) {
        return flyway -> {
            if (settings.isDemo()) refuseDemoWithRealLandlord(JdbcClient.create(flyway.getConfiguration().getDataSource()));
            flyway.migrate();
        };
    }

    /** The database may be empty or of any earlier release, and not every one could close an account. */
    private static void refuseDemoWithRealLandlord(JdbcClient jdbc) {
        if (jdbc.sql("SELECT to_regclass('app_users') IS NULL").query(Boolean.class).single()) return;
        boolean real = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app_users u
                WHERE role = 'LANDLORD' AND email NOT IN (:demo) AND to_jsonb(u) ->> 'closed_at' IS NULL)""")
                .param("demo", AuthService.DEMO_EMAILS).query(Boolean.class).single();
        if (real) {
            throw new IllegalStateException("A real landlord has an account here, and everybody knows the passwords of the demo accounts. "
                    + "Set RENTLEDGER_DEMO to false, or use another database for the demo");
        }
    }
}
