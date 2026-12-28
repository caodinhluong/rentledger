package dev.rentledger.config;

import dev.rentledger.security.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Creates the first landlord, who invites everybody else. */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final RentLedgerProperties props;
    private final AuthService authService;

    public AdminBootstrap(RentLedgerProperties props, AuthService authService) {
        this.props = props;
        this.authService = authService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.adminEmail() != null && !props.adminEmail().isBlank()
                && authService.createFirstLandlord(props.adminEmail(), props.adminPassword())) {
            log.info("Created the landlord account from RENTLEDGER_ADMIN_EMAIL");
        }
        if (!props.isDemo() && !authService.hasLandlord()) {
            log.warn("Nobody can sign in as landlord. Set RENTLEDGER_ADMIN_EMAIL to an address without an account, "
                    + "and RENTLEDGER_ADMIN_PASSWORD, and restart");
        }
    }
}
