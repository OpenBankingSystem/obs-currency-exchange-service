package ua.obs.exchange.domain;

import java.util.UUID;

/** Account as the Account service returned it for the acting user. Balances are signed minor units. */
public record SettlementAccount(UUID id, String iban, String companyName, String currency, boolean active, Long balanceMinor, long blockedMinor, long overdraftMinor) {
    /** Null when the bank did not provide a balance. */
    public Long ownFundsMinor() { return balanceMinor == null ? null : balanceMinor - blockedMinor; }
}
