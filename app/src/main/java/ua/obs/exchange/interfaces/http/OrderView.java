package ua.obs.exchange.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ua.obs.exchange.domain.*;

/** Order as the client sees it; the signed bytes are available from eSign. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record OrderView(UUID id, OrderState state, long revision, OrderTerms terms, String debitIban, String creditIban, String contentHash, Indication indication,
        Signing signing, LocalDate expectedValueDate, String bankOrderId, Execution execution, String failureCode, boolean retryable, UUID createdBy,
        Instant createdAt, Instant updatedAt) {
    record Signing(UUID requestId, UUID signer, Instant expiresAt, boolean testSigning) { }

    static OrderView of(ExchangeOrder order) {
        var signed = order.signed();
        var signing = order.signing();
        return new OrderView(order.id(), order.state(), order.revision(), order.terms(), signed == null ? null : signed.debitIban(), signed == null ? null : signed.creditIban(),
                signed == null ? null : signed.hash(), order.indication(),
                signing == null ? null : new Signing(signing.requestId(), signing.signer(), signing.expiresAt(), signing.testSigning()),
                order.expectedValueDate(), order.bankOrderId(), order.execution(), order.failureCode(), order.retryable(), order.createdBy(), order.createdAt(), order.updatedAt());
    }
}
