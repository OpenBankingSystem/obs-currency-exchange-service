package ua.obs.exchange.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Verified evidence copied from eSign, so that sending to the bank does not depend on the request's lifetime. Every person
 * signed their own bytes for a group of the signature matrix; signedContent is the envelope common to all of them.
 * Orders sent before the matrix was required have no session, and their one signature has no group and covers signedContent.
 */
public record SigningEvidence(UUID requestId, byte[] signedContent, String signingHash, UUID matrixSessionId, Long matrixRevision,
        List<Signature> signatures, List<TestApproval> testApprovals, boolean testSigning) {
    public record Signature(UUID userId, UUID groupId, UUID keyId, String certificateBase64, String signatureBase64, byte[] signedContent, Instant verifiedAt) { }
    public record TestApproval(UUID userId, UUID groupId, byte[] signedContent, Instant approvedAt) { }
}
