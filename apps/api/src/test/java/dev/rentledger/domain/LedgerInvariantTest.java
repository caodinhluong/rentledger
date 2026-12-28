package dev.rentledger.domain;

import dev.rentledger.entity.JournalEntry;
import dev.rentledger.service.LedgerService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerInvariantTest {

    @Test
    void enforcesBalancedDoubleEntryAndRejectsImbalancedPostings() {
        JournalEntry balanced = new JournalEntry();
        balanced.setBuildingId(UUID.randomUUID());
        balanced.setEventType("SECURITY_DEPOSIT_RECEIVED");
        balanced.setDescription("Deposit P401");
        balanced.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", 5_000_000L, 0L);
        balanced.addLine(LedgerService.ACC_SECURITY_DEPOSIT, "Tenant Security Deposit Liability", 0L, 5_000_000L);
        LedgerService.assertBalanced(balanced);

        JournalEntry unbalanced = new JournalEntry();
        unbalanced.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", 5_000_000L, 0L);
        unbalanced.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, 4_999_000L);
        assertThatThrownBy(() -> LedgerService.assertBalanced(unbalanced))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unbalanced double-entry");
    }

    @Test
    void exportsRfc4180GeneralLedgerCsvWithTrialBalanceSummary() {
        JournalEntry je = new JournalEntry();
        je.setBuildingId(UUID.randomUUID());
        je.setEventType("INVOICE_ISSUED");
        je.setExternalRef("RL202612P101ABCD");
        je.setDescription("Bill, Unit P101");
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 4_000_000L, 0L);
        je.addLine(LedgerService.ACC_RENT_REVENUE, "Rental Revenue", 0L, 4_000_000L);

        var tb = new LedgerService.TrialBalance(List.of(), 4_000_000L, 4_000_000L, true);
        String csv = CsvExportEngine.buildLedgerCsv(List.of(je), tb);

        assertThat(csv).contains("PostedAt,EventType,ExternalRef");
        assertThat(csv).contains("\"Bill, Unit P101\"");
        assertThat(csv).contains("BALANCED=true,4000000,4000000");

        je.setExternalRef("=HYPERLINK(1)");
        assertThat(CsvExportEngine.buildLedgerCsv(List.of(je), tb)).contains(",'=HYPERLINK(1),").doesNotContain(",=");
    }
}
