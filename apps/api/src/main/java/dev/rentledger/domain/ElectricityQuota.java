package dev.rentledger.domain;

/** How much of the cheap tiers a rented home gets (Circular 60/2025/TT-BCT, article 12 clause 5). */
public enum ElectricityQuota {
    /** A family: the whole quota, however many people. */
    HOUSEHOLD,
    /** Students or workers who share: a quarter of the quota for each registered person. */
    PER_PERSON,
    /** Nobody could register the people: no tiers, every kWh at the price of 101 - 200 kWh. */
    UNDECLARED
}
