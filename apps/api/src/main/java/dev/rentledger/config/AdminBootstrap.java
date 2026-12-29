package dev.rentledger.config;

import dev.rentledger.security.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Creates a landlord, who invites everybody else, and lets a landlord back in who forgot the password. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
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
                && authService.createLandlord(props.adminEmail(), props.adminPassword())) {
            log.info("Created the landlord account from RENTLEDGER_ADMIN_EMAIL");
        }
        if (props.resetCodeFor() != null && !props.resetCodeFor().isBlank()) {
            authService.createResetCodeAtStart(props.resetCodeFor()).ifPresentOrElse(
                    c -> log.warn("Reset code for {}: {} (works once, for 24 hours). Remove RENTLEDGER_RESET_CODE_FOR after using it", c.email(), c.code()),
                    () -> log.warn("RENTLEDGER_RESET_CODE_FOR is not the address of an open account"));
        }
        if (!props.isDemo() && !authService.hasLandlord()) {
            log.warn("Nobody can sign in as landlord. Set RENTLEDGER_ADMIN_EMAIL to an address without an account, "
                    + "and RENTLEDGER_ADMIN_PASSWORD, and restart");
        }
    }
}
