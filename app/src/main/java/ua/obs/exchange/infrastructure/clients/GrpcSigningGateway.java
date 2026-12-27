package ua.obs.exchange.infrastructure.clients;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.Timestamps;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.application.SigningGateway;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.ExchangeProblem;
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

    @Override public SigningRequest register(ExchangeOrder order, UUID signer, int attempt, Instant expiresAt) {
        try {
            var result = EsignServiceGrpc.newBlockingStub(owner).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).registerDocument(RegisterDocumentRequest.newBuilder()
                    .setClientId(order.clientId().toString()).setResourceType(SigningEnvelope.RESOURCE_TYPE).setResourceId(order.id().toString())
                    .setResourceRevision(order.revision()).setContentHash(order.signed().hash()).setContent(ByteString.copyFrom(order.signed().content()))
                    .setDisplayJson(display(order)).addRequiredSigners(signer.toString())
                    .setExpiresAt(Timestamp.newBuilder().setSeconds(expiresAt.getEpochSecond()).setNanos(expiresAt.getNano()))
                    .setIdempotencyKey("exchange:" + order.id() + ":" + attempt + ":" + signer).build());
            var id = Channels.identifier(result.getId());
            if (id == null || !order.clientId().toString().equals(result.getClientId()) || !SigningEnvelope.RESOURCE_TYPE.equals(result.getResourceType())
                    || !order.id().toString().equals(result.getResourceId()) || result.getResourceRevision() != order.revision()
                    || !order.signed().hash().equals(result.getContentHash()) || !List.of(signer.toString()).equals(result.getRequiredSignersList())
                    || !result.hasExpiresAt() || result.getTestSigning() && !testSigning.enabled()
                    || !envelope.covers(order, Base64.getDecoder().decode(result.getContentBase64()), result.getSigningHash(), result.getTestSigning())) throw invalid();
            return new SigningRequest(id, signer, instant(result.getExpiresAt()), result.getSigningHash(), attempt, result.getTestSigning());
        } catch (StatusRuntimeException error) {
            throw switch (error.getStatus().getCode()) {
                case ABORTED, ALREADY_EXISTS -> ExchangeProblem.conflict("SIGNING_REQUEST_ALREADY_OPEN");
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
        if (!request.requestId().toString().equals(evidence.getRequestId()) || !order.clientId().toString().equals(evidence.getClientId())
                || !SigningEnvelope.RESOURCE_TYPE.equals(evidence.getResourceType()) || !order.id().toString().equals(evidence.getResourceId())
                || evidence.getResourceRevision() != order.revision() || !order.signed().hash().equals(evidence.getContentHash())
                || !request.signingHash().equals(evidence.getSigningHash()) || !(test ? "TEST_VERIFIED" : "VERIFIED").equals(evidence.getState())
                || !envelope.covers(order, evidence.getSignedContent().toByteArray(), evidence.getSigningHash(), test)) throw invalid();
        if (test) {
            if (evidence.getSignaturesCount() != 0 || evidence.getTestApprovalsCount() != 1
                    || !request.signer().toString().equals(evidence.getTestApprovals(0).getUserId())) throw invalid();
            return new SigningEvidence(request.requestId(), evidence.getSignedContent().toByteArray(), evidence.getSigningHash(), List.of(), true);
        }
        if (evidence.getTestApprovalsCount() != 0 || evidence.getSignaturesCount() != 1) throw invalid();
        var signature = evidence.getSignatures(0);
        var key = Channels.identifier(signature.getKeyId());
        if (!request.signer().toString().equals(signature.getUserId()) || key == null || !signature.hasVerifiedAt() || !Timestamps.isValid(signature.getVerifiedAt())
                || instant(signature.getVerifiedAt()).isAfter(clock.instant().plusSeconds(60))
                || !encoded(signature.getCertificateBase64()) || !encoded(signature.getSignatureBase64())) throw invalid();
        return new SigningEvidence(request.requestId(), evidence.getSignedContent().toByteArray(), evidence.getSigningHash(), List.of(new SigningEvidence.Signature(
                request.signer(), key, signature.getCertificateBase64(), signature.getSignatureBase64(), instant(signature.getVerifiedAt()))), false);
    }

    /** Short summary for the signing screen; the signature covers the content, not this text. */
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
        view.put("purpose", terms.purpose());
        return json.writeValueAsString(view);
    }
    private static boolean encoded(String value) {
        try { return Base64.getDecoder().decode(value).length > 0; } catch (IllegalArgumentException malformed) { return false; }
    }
    private static Instant instant(Timestamp value) { return Instant.ofEpochSecond(value.getSeconds(), value.getNanos()); }
    private static ExchangeProblem invalid() { return ExchangeProblem.conflict("INVALID_SIGNING_EVIDENCE"); }
    private static ExchangeProblem unavailable() { return ExchangeProblem.unavailable("ESIGN_UNAVAILABLE"); }
    @Override public void destroy() { owner.shutdownNow(); reader.shutdownNow(); }
}
