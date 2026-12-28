package dev.rentledger;

import dev.rentledger.config.RentLedgerProperties;
import org.flywaydb.core.Flyway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RentLedgerApplication {
    public static void main(String[] args) {
        SpringApplication.run(RentLedgerApplication.class, args);
    }

    /** Takes the settings only to have them checked first: no release that will not start touches the database. */
    @Bean
    FlywayMigrationStrategy migrateAfterSettingsAreChecked(RentLedgerProperties settings) {
        return Flyway::migrate;
    }
}
