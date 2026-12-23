package dev.rentledger.service;

import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.JournalLine;
import dev.rentledger.repo.JournalEntryRepository;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Immutable Double-Entry Accounting Ledger:
 * Enforces the fundamental invariant SUM(debits) == SUM(credits) before committing any posting.
 */
@Service
public class LedgerService {

    public static final String ACC_CASH = "1100";
    public static final String ACC_AR = "1200";
    public static final String ACC_TENANT_CREDIT = "2100";
    public static final String ACC_SECURITY_DEPOSIT = "2200";
    public static final String ACC_RENT_REVENUE = "4100";
    public static final String ACC_UTILITY_REVENUE = "4200";
    public static final String ACC_FEE_REVENUE = "4300";

    public record AccountBalance(String accountCode, String accountName, long totalDebits, long totalCredits, long netBalance) {}
    public record TrialBalance(List<AccountBalance> accounts, long totalDebits, long totalCredits, boolean balanced) {}

    private final JournalEntryRepository journalRepo;

    public LedgerService(JournalEntryRepository journalRepo) {
        this.journalRepo = journalRepo;
    }

    public static void assertBalanced(JournalEntry entry) {
        long debits = entry.getLines().stream().mapToLong(JournalLine::getDebitVnd).sum();
        long credits = entry.getLines().stream().mapToLong(JournalLine::getCreditVnd).sum();
        if (debits <= 0 || debits != credits) {
            throw new IllegalStateException(
                    "Unbalanced double-entry journal posting rejected: debits=" + debits + " credits=" + credits
            );
        }
    }

    public JournalEntry postBalanced(JournalEntry entry) {
        assertBalanced(entry);
        return journalRepo.save(entry);
    }

    public TrialBalance computeTrialBalance(UUID buildingId) {
        List<JournalEntry> entries = journalRepo.findByBuildingIdOrderByPostedAtDesc(buildingId);
        Map<String, long[]> agg = new TreeMap<>();
        Map<String, String> names = new HashMap<>();

        for (JournalEntry e : entries) {
            for (JournalLine l : e.getLines()) {
                long[] pair = agg.computeIfAbsent(l.getAccountCode(), k -> new long[2]);
                pair[0] += l.getDebitVnd();
                pair[1] += l.getCreditVnd();
                names.putIfAbsent(l.getAccountCode(), l.getAccountName());
            }
        }

        List<AccountBalance> accounts = new ArrayList<>();
        long grandDebits = 0L;
        long grandCredits = 0L;

        for (var entry : agg.entrySet()) {
            String code = entry.getKey();
            long d = entry.getValue()[0];
            long c = entry.getValue()[1];
            grandDebits += d;
            grandCredits += c;
            // Asset accounts (1xxx) carry debit-normal balance; Liability/Revenue (2xxx/4xxx) credit-normal
            long net = code.startsWith("1") ? (d - c) : (c - d);
            accounts.add(new AccountBalance(code, names.get(code), d, c, net));
        }

        return new TrialBalance(accounts, grandDebits, grandCredits, grandDebits == grandCredits);
    }

    public List<JournalEntry> listJournal(UUID buildingId) {
        return journalRepo.findByBuildingIdOrderByPostedAtDesc(buildingId);
    }
}
