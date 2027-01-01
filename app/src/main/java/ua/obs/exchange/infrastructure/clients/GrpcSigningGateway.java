package ua.obs.exchange.infrastructure.clients;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.Timestamps;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.application.SigningGateway;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.SigningEvidence;
import ua.obs.exchange.domain.SigningRequest;
import ua.obs.exchange.infrastructure.esignwire.AuthorizationEvidence;
import ua.obs.exchange.infrastructure.esignwire.EsignServiceGrpc;
import ua.obs.exchange.infrastructure.esignwire.ReadAuthorizationRequest;
import ua.obs.exchange.infrastructure.esignwire.RegisterDocumentRequest;

/** Two identities: the owner registers the content, a separate reader takes the evidence. */
@Component
class GrpcSigningGateway implements SigningGateway, DisposableBean {
    private static final int MAX_MESSAGE = 8 * 1024 * 1024;
    private static final int MAX_SIGNATURES = 50;
    private static final Set<String> MATRIX_PROBLEMS = Set.of("SIGNATURE_MATRIX_NOT_CONFIGURED", "SIGNATURE_OTP_UNAVAILABLE", "TOO_MANY_REQUIRED_SIGNATURES");
    private final ManagedChannel owner;
    private final ManagedChannel reader;
    private final SigningEnvelope envelope;
    private final TestSigningPolicy testSigning;
    private final JsonMapper json;
    private final Clock clock;
    private final long deadlineMs;

    GrpcSigningGateway(DependencyProperties config, SigningEnvelope envelope, TestSigningPolicy testSigning, JsonMapper json, Clock clock) {
        owner = Channels.open(config.esign(), config.certificate(), config.privateKey(), config.ca(), MAX_MESSAGE);
        reader = Channels.open(config.esign(), config.evidenceCertificate(), config.evidencePrivateKey(), config.ca(), MAX_MESSAGE);
        this.envelope = envelope; this.testSigning = testSigning; this.json = json; this.clock = clock; deadlineMs = config.deadlineMs();
    }

    @Override public SigningRequest register(ExchangeOrder order, int attempt, Instant expiresAt) {
        try {
            var result = EsignServiceGrpc.newBlockingStub(owner).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).registerDocument(RegisterDocumentRequest.newBuilder()
                    .setClientId(order.clientId().toString()).setResourceType(SigningEnvelope.RESOURCE_TYPE).setResourceId(order.id().toString())
                    .setResourceRevision(order.revision()).setContentHash(order.signed().hash()).setContent(ByteString.copyFrom(order.signed().content()))
                    .setDisplayJson(display(order)).setUseSignatureMatrix(true)
                    .setExpiresAt(Timestamp.newBuilder().setSeconds(expiresAt.getEpochSecond()).setNanos(expiresAt.getNano()))
                    .setIdempotencyKey("exchange:" + order.id() + ":" + attempt).build());
            var id = Channels.identifier(result.getId());
            if (id == null || !order.clientId().toString().equals(result.getClientId()) || !SigningEnvelope.RESOURCE_TYPE.equals(result.getResourceType())
                    || !order.id().toString().equals(result.getResourceId()) || result.getResourceRevision() != order.revision()
                    || !order.signed().hash().equals(result.getContentHash()) || !result.hasExpiresAt() || result.getTestSigning() && !testSigning.enabled()
                    || !envelope.covers(order, Base64.getDecoder().decode(result.getContentBase64()), result.getSigningHash(), result.getTestSigning())) throw invalid();
            return new SigningRequest(id, instant(result.getExpiresAt()), result.getSigningHash(), attempt, result.getTestSigning());
        } catch (StatusRuntimeException error) {
            var code = String.valueOf(error.getStatus().getDescription());
            throw switch (error.getStatus().getCode()) {
                // The company can repair these itself, so it must see the reason.
                case ABORTED, FAILED_PRECONDITION -> ExchangeProblem.conflict(MATRIX_PROBLEMS.contains(code) ? code : "SIGNING_REQUEST_ALREADY_OPEN");
                default -> unavailable();
            };
        } catch (IllegalArgumentException malformed) { throw invalid(); }
    }

    @Override public SigningEvidence evidence(ExchangeOrder order) {
        try {
            return verified(order, EsignServiceGrpc.newBlockingStub(reader).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).readAuthorization(
                    ReadAuthorizationRequest.newBuilder().setClientId(order.clientId().toString()).setRequestId(order.signing().requestId().toString()).build()));
        } catch (StatusRuntimeException error) {
            throw switch (error.getStatus().getCode()) {
                case ABORTED, FAILED_PRECONDITION -> ExchangeProblem.conflict("SIGNATURE_REQUIRED");
                default -> unavailable();
            };
        }
    }

    private SigningEvidence verified(ExchangeOrder order, AuthorizationEvidence evidence) {
        var request = order.signing();
        boolean test = evidence.getTestSigning();
        if (test != request.testSigning() || test && !testSigning.enabled()) throw invalid();
        var session = uuid(evidence.getMatrixSessionId());
        var common = evidence.getSignedContent().toByteArray();
        if (!request.requestId().toString().equals(evidence.getRequestId()) || !order.clientId().toString().equals(evidence.getClientId())
                || !SigningEnvelope.RESOURCE_TYPE.equals(evidence.getResourceType()) || !order.id().toString().equals(evidence.getResourceId())
                || evidence.getResourceRevision() != order.revision() || !order.signed().hash().equals(evidence.getContentHash())
                || !request.signingHash().equals(evidence.getSigningHash()) || !(test ? "TEST_VERIFIED" : "VERIFIED").equals(evidence.getState())
                || session == null || evidence.getMatrixRevision() < 1 || !envelope.covers(order, common, evidence.getSigningHash(), test)) throw invalid();
        int count = test ? evidence.getTestApprovalsCount() : evidence.getSignaturesCount();
        if (count < 1 || count > MAX_SIGNATURES || (test ? evidence.getSignaturesCount() : evidence.getTestApprovalsCount()) != 0) throw invalid();
        var signers = new HashSet<List<UUID>>();
        var signatures = new ArrayList<SigningEvidence.Signature>();
        for (var signature : evidence.getSignaturesList()) {
            var user = Channels.identifier(signature.getUserId()); var key = Channels.identifier(signature.getKeyId()); var group = uuid(signature.getGroupId());
            if (key == null || !encoded(signature.getCertificateBase64()) || !encoded(signature.getSignatureBase64())) throw invalid();
            person(order, evidence, signers, user, group, signature.getSignedContent().toByteArray(), signature.hasVerifiedAt(), signature.getVerifiedAt());
            signatures.add(new SigningEvidence.Signature(user, group, key, signature.getCertificateBase64(), signature.getSignatureBase64(),
                    signature.getSignedContent().toByteArray(), instant(signature.getVerifiedAt())));
        }
        var approvals = new ArrayList<SigningEvidence.TestApproval>();
        for (var approval : evidence.getTestApprovalsList()) {
            var user = Channels.identifier(approval.getUserId()); var group = uuid(approval.getGroupId());
            person(order, evidence, signers, user, group, approval.getSignedContent().toByteArray(), approval.hasApprovedAt(), approval.getApprovedAt());
            approvals.add(new SigningEvidence.TestApproval(user, group, approval.getSignedContent().toByteArray(), instant(approval.getApprovedAt())));
        }
        return new SigningEvidence(request.requestId(), common, evidence.getSigningHash(), session, evidence.getMatrixRevision(), signatures, approvals, test);
    }
    /** One person signs once for each group. */
    private void person(ExchangeOrder order, AuthorizationEvidence evidence, Set<List<UUID>> signers, UUID user, UUID group, byte[] signed, boolean timed, Timestamp at) {
        if (user == null || group == null || !signers.add(List.of(user, group)) || !timed || !Timestamps.isValid(at) || instant(at).isAfter(clock.instant().plusSeconds(60))
                || !envelope.coversGroup(order, evidence.getSignedContent().toByteArray(), signed, evidence.getMatrixSessionId(), evidence.getMatrixRevision(),
                        group.toString(), user.toString())) throw invalid();
    }

    /** Short summary for the signing screen; the signatures cover the content, not this text. */
    /** Every term of the order: a person must see all that the signature covers. */
    private String display(ExchangeOrder order) {
        var terms = order.terms();
        var view = new LinkedHashMap<String, Object>();
        view.put("orderId", order.id().toString());
        view.put("documentNumber", terms.documentNumber());
        view.put("documentDate", terms.documentDate().toString());
        view.put("dealType", terms.dealType().name());
        view.put("debitIban", order.signed().debitIban());
        view.put("debitCurrency", terms.debitCurrency());
        view.put("creditIban", order.signed().creditIban());
        view.put("creditCurrency", terms.creditCurrency());
        view.put("amountSide", terms.amountSide().name());
        view.put("amountMinor", terms.amountMinor());
        view.put("rateType", terms.rateType().name());
        if (terms.fixedRate() != null) view.put("fixedRate", terms.fixedRate().toPlainString());
        view.put("settlement", terms.settlement().name());
        if (terms.settlementDate() != null) view.put("settlementDate", terms.settlementDate().toString());
        view.put("purpose", terms.purpose());
        if (terms.groundCode() != null) view.put("groundCode", terms.groundCode());
        if (terms.operationCode() != null) view.put("operationCode", terms.operationCode());
        if (terms.contract() != null) view.put("contract", terms.contract());
        if (!terms.documents().isEmpty()) view.put("documents", terms.documents());
        if (terms.ownFundsExemption() != null) view.put("ownFundsExemption", terms.ownFundsExemption());
        if (terms.contactName() != null) view.put("contactName", terms.contactName());
        if (terms.contactPhone() != null) view.put("contactPhone", terms.contactPhone());
        return json.writeValueAsString(view);
    }
    /** Matrix groups and sessions need not be version 7. */
    private static UUID uuid(String value) {
        try {
            var id = UUID.fromString(value);
            return id.toString().equals(value) ? id : null;
        } catch (IllegalArgumentException malformed) { return null; }
    }
    private static boolean encoded(String value) {
        try { return Base64.getDecoder().decode(value).length > 0; } catch (IllegalArgumentException malformed) { return false; }
    }
    private static Instant instant(Timestamp value) { return Instant.ofEpochSecond(value.getSeconds(), value.getNanos()); }
    private static ExchangeProblem invalid() { return ExchangeProblem.conflict("INVALID_SIGNING_EVIDENCE"); }
    private static ExchangeProblem unavailable() { return ExchangeProblem.unavailable("ESIGN_UNAVAILABLE"); }
    @Override public void destroy() { owner.shutdownNow(); reader.shutdownNow(); }
}
