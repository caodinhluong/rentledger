package dev.rentledger.service;

import dev.rentledger.domain.TransferMemo;
import dev.rentledger.entity.BankWebhookEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/** Which open invoices a waiting transfer may be for. A person decides: names and amounts are not unique. */
@Component
public class MatchSuggestions {

    /** The order is that of their weight. */
    public enum Sign {
        CODE(8), PHONE(4), NAME(3), UNIT(3), AMOUNT(2);

        private final int weight;

        Sign(int weight) {
            this.weight = weight;
        }
    }

    public record Suggestion(UUID invoiceId, String buildingName, String unitCode, String tenantName, String referenceCode, long amountDueVnd, Set<Sign> signs) {}

    /** Paid ones are here because their code says that the transfer is not for an open one of somebody else. */
    private record Candidate(UUID id, UUID leaseId, boolean open, String buildingName, String unitCode, String tenantName, String referenceCode, long amountDueVnd, TransferMemo.Payer payer) {}

    /** With more equally good ones, for example a rent that is the same for the whole house, it is a guess. */
    private static final int MAX = 3;

    private final JdbcClient jdbc;

    public MatchSuggestions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Over all buildings of the landlord, because the transfer does not say which one it is for. Without a good guess there is no entry. */
    public Map<UUID, List<Suggestion>> forTransfers(UUID organizationId, List<BankWebhookEvent> waiting) {
        if (waiting.isEmpty()) return Map.of();
        Map<UUID, TransferMemo> memos = new HashMap<>();
        Set<String> months = new HashSet<>();
        for (BankWebhookEvent transfer : waiting) {
            TransferMemo memo = new TransferMemo(transfer.getRawMemo());
            memos.put(transfer.getId(), memo);
            months.addAll(memo.months());
        }
        List<Candidate> candidates = jdbc.sql("""
                SELECT i.id, i.lease_id, i.status IN ('UNPAID', 'PARTIALLY_PAID') AS open, b.name AS building_name, i.unit_code, i.tenant_name, l.tenant_phone, i.reference_code,
                  i.total_amount_vnd - i.paid_amount_vnd AS amount_due_vnd
                FROM invoices i JOIN buildings b ON b.id = i.building_id JOIN unit_leases l ON l.id = i.lease_id
                WHERE b.organization_id = ? AND (i.status IN ('UNPAID', 'PARTIALLY_PAID')
                  OR left(i.reference_code, 8) = ANY (string_to_array(?, ',')))
                ORDER BY i.billing_period, i.unit_code, i.id""").param(organizationId).param(String.join(",", months))
                .query((rs, n) -> new Candidate(rs.getObject("id", UUID.class), rs.getObject("lease_id", UUID.class), rs.getBoolean("open"), rs.getString("building_name"), rs.getString("unit_code"),
                        rs.getString("tenant_name"), rs.getString("reference_code"), rs.getLong("amount_due_vnd"),
                        new TransferMemo.Payer(rs.getString("tenant_name"), rs.getString("tenant_phone"), rs.getString("unit_code")))).list();
        Map<UUID, List<Suggestion>> result = new HashMap<>();
        for (BankWebhookEvent transfer : waiting) {
            List<Suggestion> best = best(transfer, memos.get(transfer.getId()), candidates);
            if (!best.isEmpty()) result.put(transfer.getId(), best);
        }
        return result;
    }

    private static List<Suggestion> best(BankWebhookEvent transfer, TransferMemo memo, List<Candidate> candidates) {
        List<Candidate> open = candidates.stream().filter(Candidate::open).toList();
        // The code first says who, and then which of their open invoices
        Set<UUID> payers = mostOfTheCode(memo, candidates).stream().map(Candidate::leaseId).collect(Collectors.toSet());
        List<Candidate> named = mostOfTheCode(memo, open.stream().filter(i -> payers.contains(i.leaseId())).toList());
        List<Suggestion> best = new ArrayList<>();
        int highest = 1;
        for (Candidate i : open) {
            Set<Sign> signs = EnumSet.noneOf(Sign.class);
            if (named.contains(i)) signs.add(Sign.CODE);
            if (memo.hasPhoneOf(i.payer())) signs.add(Sign.PHONE);
            if (memo.names(i.payer())) signs.add(Sign.NAME);
            if (memo.namesUnitOf(i.payer())) signs.add(Sign.UNIT);
            if (i.amountDueVnd() == transfer.getAmountVnd()) signs.add(Sign.AMOUNT);
            int score = signs.stream().mapToInt(s -> s.weight).sum();
            if (score < highest) continue;
            if (score > highest) best.clear();
            highest = score;
            best.add(new Suggestion(i.id(), i.buildingName(), i.unitCode(), i.tenantName(), i.referenceCode(), i.amountDueVnd(), signs));
        }
        return best.size() > MAX ? List.of() : best;
    }

    private static List<Candidate> mostOfTheCode(TransferMemo memo, List<Candidate> of) {
        int most = 1;
        List<Candidate> result = new ArrayList<>();
        for (Candidate i : of) {
            int part = memo.partOf(i.referenceCode());
            if (part < most) continue;
            if (part > most) result.clear();
            most = part;
            result.add(i);
        }
        return result;
    }
}
