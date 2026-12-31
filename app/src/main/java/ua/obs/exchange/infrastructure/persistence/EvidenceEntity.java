package ua.obs.exchange.infrastructure.persistence;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity @Table(name = "signing_evidence", schema = "exchange")
class EvidenceEntity {
    @Id @Column(name = "order_id") UUID orderId;
    @Column(name = "request_id", nullable = false) UUID requestId;
    @Column(name = "signed_content", nullable = false) byte[] signedContent;
    @Column(name = "signing_hash", nullable = false, length = 64) String signingHash;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") String signatures;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "test_approvals", nullable = false, columnDefinition = "jsonb") String testApprovals;
    /** Null only for orders sent before the matrix was required. */
    @Column(name = "matrix_session_id") UUID matrixSessionId;
    @Column(name = "matrix_revision") Long matrixRevision;
    @Column(name = "test_signing", nullable = false) boolean testSigning;
    protected EvidenceEntity() { }
}
