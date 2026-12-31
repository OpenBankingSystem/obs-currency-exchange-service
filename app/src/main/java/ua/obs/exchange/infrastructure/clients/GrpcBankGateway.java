package ua.obs.exchange.infrastructure.clients;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.exchange.api.v1.*;
import ua.obs.exchange.application.BankGateway;
import ua.obs.exchange.application.ExchangeProperties;
import ua.obs.exchange.domain.BankReply;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.SigningEvidence;

@Component
class GrpcBankGateway implements BankGateway, DisposableBean {
    private final ManagedChannel channel;
    private final long deadlineMs;
    private final TestSigningPolicy testSigning;

    GrpcBankGateway(BankProperties config, ExchangeProperties settings, TestSigningPolicy testSigning) {
        if (settings.dispatchLease().toMillis() < config.deadlineMs() + 1000) throw new IllegalArgumentException("The dispatch lease must outlive the bank deadline");
        channel = config.configured() ? Channels.open(config.address(), config.certificate(), config.privateKey(), config.ca(), 8192) : null;
        deadlineMs = config.deadlineMs();
        this.testSigning = testSigning;
    }
    @Override public boolean configured() { return channel != null; }

    @Override public BankReply submit(ExchangeOrder order, SigningEvidence evidence) {
        if (evidence.testSigning() && !testSigning.enabled()) return BankReply.refused("TEST_SIGNING_DISABLED");
        var request = SubmitExchangeRequest.newBuilder().setOrderId(order.id().toString()).setClientId(order.clientId().toString()).setTerms(terms(order))
                .setExpectedValueDate(order.expectedValueDate().toString()).setCreatedAt(timestamp(order.createdAt())).setContentHash(order.signed().hash())
                .setSignedBody(ByteString.copyFrom(evidence.signedContent())).setSigningHash(evidence.signingHash()).setTestSigning(evidence.testSigning());
        if (evidence.matrixSessionId() != null) request.setMatrixSessionId(evidence.matrixSessionId().toString()).setMatrixRevision(evidence.matrixRevision());
        for (var approval : evidence.testApprovals()) request.addTestApprovals(ExchangeTestApproval.newBuilder().setUserId(approval.userId().toString())
                .setGroupId(approval.groupId().toString()).setSignedBody(ByteString.copyFrom(approval.signedContent())).setApprovedAt(timestamp(approval.approvedAt())));
        for (var signature : evidence.signatures()) request.addSignatures(signature(signature));
        try {
            return reply(ExchangeBankConnectorGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).submitExchange(request.build()));
        } catch (StatusRuntimeException error) {
            return switch (error.getStatus().getCode()) {
                case INVALID_ARGUMENT, FAILED_PRECONDITION, OUT_OF_RANGE -> BankReply.refused("BANK_REJECTED");
                // A lost connection or a deadline never proves that the bank did not take the order.
                default -> BankReply.unknown("BANK_UNAVAILABLE");
            };
        }
    }

    private static ExchangeSignature signature(SigningEvidence.Signature signature) {
        var result = ExchangeSignature.newBuilder().setUserId(signature.userId().toString()).setKeyId(signature.keyId().toString())
                .setCertificateBase64(signature.certificateBase64()).setSignatureBase64(signature.signatureBase64()).setVerifiedAt(timestamp(signature.verifiedAt()));
        if (signature.groupId() != null) result.setGroupId(signature.groupId().toString()).setSignedBody(ByteString.copyFrom(signature.signedContent()));
        return result.build();
    }
    @Override public BankReply lookup(ExchangeOrder order) {
        var request = LookupExchangeRequest.newBuilder().setOrderId(order.id().toString()).setClientId(order.clientId().toString()).setContentHash(order.signed().hash()).build();
        try {
            var response = ExchangeBankConnectorGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).lookupExchange(request);
            if (!response.getOrderId().equals(request.getOrderId()) || !response.getClientId().equals(request.getClientId())
                    || !response.getContentHash().equals(request.getContentHash())) return BankReply.unknown("INVALID_BANK_RESPONSE");
            if (response.getStatus() == BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED) return accepted(response.getBankOrderId());
            if (!response.getBankOrderId().isEmpty()) return BankReply.unknown("INVALID_BANK_RESPONSE");
            return switch (response.getStatus()) {
                case BANK_LOOKUP_STATUS_NOT_ACCEPTED -> BankReply.notAccepted();
                case BANK_LOOKUP_STATUS_REJECTED -> refused(response.getCode());
                default -> BankReply.unknown("BANK_OUTCOME_UNKNOWN");
            };
        } catch (StatusRuntimeException error) {
            // Even NOT_FOUND proves nothing: a delayed submission may still arrive.
            return BankReply.unknown("BANK_UNAVAILABLE");
        }
    }
    private static BankReply accepted(String bankId) {
        return bankId.isBlank() || bankId.length() > 255 || !bankId.equals(bankId.strip()) || bankId.chars().anyMatch(Character::isISOControl)
                ? BankReply.unknown("INVALID_BANK_RESPONSE") : BankReply.accepted(bankId);
    }
    /** Our own code for "may be sent again" must never come from the bank. */
    private static BankReply refused(String code) {
        return BankReply.refused(code.matches("[A-Z][A-Z0-9_]{1,63}") && !code.equals(ExchangeOrder.ATTEMPTS_EXHAUSTED) ? code : "BANK_REJECTED");
    }
    private static BankReply reply(SubmitExchangeResponse response) {
        var bankId = response.getBankOrderId();
        if (response.getAccepted()) return response.getRetryable() ? BankReply.unknown("INVALID_BANK_RESPONSE") : accepted(bankId);
        // An empty answer must never end an order.
        if (!bankId.isEmpty() || !response.getRetryable() && response.getCode().isBlank()) return BankReply.unknown("INVALID_BANK_RESPONSE");
        if (response.getRetryable()) return BankReply.unknown("BANK_NOT_READY");
        return refused(response.getCode());
    }

    private static ExchangeTerms terms(ExchangeOrder order) {
        var terms = order.terms();
        var result = ExchangeTerms.newBuilder().setDealType(DealType.valueOf("DEAL_TYPE_" + terms.dealType())).setDocumentNumber(terms.documentNumber())
                .setDocumentDate(terms.documentDate().toString()).setDebitAccountId(terms.debitAccountId().toString()).setDebitIban(order.signed().debitIban())
                .setDebitCurrency(terms.debitCurrency()).setCreditAccountId(terms.creditAccountId().toString()).setCreditIban(order.signed().creditIban())
                .setCreditCurrency(terms.creditCurrency()).setAmountSide(AmountSide.valueOf("AMOUNT_SIDE_" + terms.amountSide())).setAmountMinor(terms.amountMinor())
                .setRateType(RateType.valueOf("RATE_TYPE_" + terms.rateType())).setSettlement(Settlement.valueOf("SETTLEMENT_" + terms.settlement()))
                .setPurpose(terms.purpose());
        if (terms.fixedRate() != null) result.setFixedRate(terms.fixedRate().toPlainString());
        if (terms.settlementDate() != null) result.setSettlementDate(terms.settlementDate().toString());
        if (terms.groundCode() != null) result.setGroundCode(terms.groundCode());
        if (terms.operationCode() != null) result.setOperationCode(terms.operationCode());
        if (terms.contract() != null) result.setContractNumber(terms.contract().number()).setContractDate(terms.contract().date().toString());
        if (terms.ownFundsExemption() != null) result.setOwnFundsExemption(terms.ownFundsExemption());
        if (terms.contactName() != null) result.setContactName(terms.contactName());
        if (terms.contactPhone() != null) result.setContactPhone(terms.contactPhone());
        for (var document : terms.documents()) {
            var item = SupportingDocument.newBuilder().setType(document.type()).setNumber(document.number()).setDate(document.date().toString());
            if (document.amountMinor() != null) item.setAmountMinor(document.amountMinor()).setCurrency(document.currency());
            if (document.counterparty() != null) item.setCounterparty(document.counterparty());
            result.addDocuments(item);
        }
        return result.build();
    }
    private static Timestamp timestamp(Instant value) { return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build(); }
    @Override public void destroy() { if (channel != null) channel.shutdownNow(); }
}
