package dev.rentledger.domain;

import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.JournalLine;
import dev.rentledger.service.LedgerService;

import java.util.List;

/**
 * RFC-4180 CSV exporter for General Ledger journal lines and Trial Balance summary.
 */
public final class CsvExportEngine {

    private CsvExportEngine() {}

    private static String csvCell(Object val) {
        String s = val == null ? "" : String.valueOf(val);
        // A spreadsheet would run it as a formula
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public static String buildLedgerCsv(List<JournalEntry> entries, LedgerService.TrialBalance trialBalance) {
        StringBuilder sb = new StringBuilder();
        sb.append("PostedAt,EventType,ExternalRef,Description,AccountCode,AccountName,DebitVND,CreditVND\n");
        for (JournalEntry je : entries) {
            for (JournalLine line : je.getLines()) {
                sb.append(csvCell(je.getPostedAt())).append(',')
                  .append(csvCell(je.getEventType())).append(',')
                  .append(csvCell(je.getExternalRef())).append(',')
                  .append(csvCell(je.getDescription())).append(',')
                  .append(csvCell(line.getAccountCode())).append(',')
                  .append(csvCell(line.getAccountName())).append(',')
                  .append(line.getDebitVnd()).append(',')
                  .append(line.getCreditVnd()).append('\n');
            }
        }
        sb.append('\n');
        sb.append("TRIAL_BALANCE_TOTAL,,,,,BALANCED=").append(trialBalance.balanced()).append(',')
          .append(trialBalance.totalDebits()).append(',')
          .append(trialBalance.totalCredits()).append('\n');
        return sb.toString();
    }
}
