package dev.rentledger.service;

import dev.rentledger.domain.ElectricityPricing;
import dev.rentledger.domain.ElectricityPricing.Tariff;
import dev.rentledger.domain.ElectricityPricing.Tier;
import dev.rentledger.domain.ElectricityPricing.VatRate;
import dev.rentledger.domain.ElectricityQuota;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/** The prices of the state, the same for every landlord. Whoever runs the server adds a row when they change. */
@Service
public class ElectricityTariffs {

    private record Price(LocalDate effectiveFrom, String decision, int overKwh, long priceVnd) {}

    private final JdbcClient jdbc;

    public ElectricityTariffs(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public ElectricityPricing.Bill price(LocalDate first, LocalDate last, int kwh, ElectricityQuota quota, int people) {
        // Without the later ones, so that a typing error in next year's prices does not stop the bills of today
        List<Tariff> tariffs = jdbc.sql("SELECT effective_from, decision, over_kwh, price_vnd FROM electricity_prices WHERE effective_from <= ?").param(last).query(Price.class).list().stream()
                .collect(Collectors.groupingBy(Price::effectiveFrom)).entrySet().stream()
                .map(e -> new Tariff(e.getKey(), e.getValue().getFirst().decision(),
                        e.getValue().stream().map(p -> new Tier(p.overKwh(), p.priceVnd())).toList()))
                .toList();
        List<VatRate> vat = jdbc.sql("SELECT effective_from AS \"from\", percent FROM electricity_vat").query(VatRate.class).list();
        return ElectricityPricing.progressive(tariffs, vat, first, last, kwh, quota, people);
    }
}
