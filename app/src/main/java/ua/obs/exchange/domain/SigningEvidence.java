package ua.obs.exchange.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Verified evidence copied from eSign, so that sending to the bank does not depend on the request's lifetime. */
public record SigningEvidence(UUID requestId, byte[] signedContent, String signingHash, List<Signature> signatures, boolean testSigning) {
    public record Signature(UUID userId, UUID keyId, String certificateBase64, String signatureBase64, Instant verifiedAt) { }
}
