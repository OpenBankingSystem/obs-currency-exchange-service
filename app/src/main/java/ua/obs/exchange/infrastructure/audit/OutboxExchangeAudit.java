package ua.obs.exchange.infrastructure.audit;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ua.obs.audit.api.v1.*;
import ua.obs.exchange.application.ExchangeAudit;
import ua.obs.exchange.application.OrderAction;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.messaging.AuditOutboxStore;

/** Who did what with which order; amounts, accounts and purposes are never copied into the audit. */
@Component
class OutboxExchangeAudit implements ExchangeAudit {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AuditOutboxStore outbox;
    private final Clock clock;
    OutboxExchangeAudit(AuditOutboxStore outbox, Clock clock) { this.outbox = outbox; this.clock = clock; }

    @Override public void byUser(Actor actor, OrderAction action, ExchangeOrder order) {
        append(event(action, null, false).setActor(user(actor)).setAccess(web(actor)).setClientId(order.clientId().toString()).setResource(resource(order)));
    }
    @Override public void byBank(String workload, OrderAction action, ExchangeOrder order, String code) {
        append(event(action, code, false).setActor(AuditActor.newBuilder().setType(AuditActorType.AUDIT_ACTOR_TYPE_WORKLOAD).setId(workload))
                .setAccess(AuditAccess.newBuilder().setChannel(AuditChannel.AUDIT_CHANNEL_API)).setClientId(order.clientId().toString()).setResource(resource(order)));
    }
    @Override public void bySystem(String job, OrderAction action, ExchangeOrder order, String code) {
        append(event(action, code, false).setActor(AuditActor.newBuilder().setType(AuditActorType.AUDIT_ACTOR_TYPE_SYSTEM).setId(job))
                .setAccess(AuditAccess.newBuilder().setChannel(AuditChannel.AUDIT_CHANNEL_SYSTEM)).setClientId(order.clientId().toString()).setResource(resource(order)));
    }
    @Override public void refused(Actor actor, OrderAction action, UUID orderId, boolean denied, String code) {
        var event = event(action, code, denied).setActor(user(actor)).setAccess(web(actor)).setClientId(actor.clientId().toString());
        if (orderId != null) event.setResource(AuditResource.newBuilder().setType("CURRENCY_EXCHANGE").setId(orderId.toString()));
        outbox.independently(() -> append(event));
    }

    private AuditEvent.Builder event(OrderAction action, String code, boolean denied) {
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var id = new UUID((now.toEpochMilli() << 16) | 0x7000L | RANDOM.nextInt(4096), (RANDOM.nextLong() & 0x3fffffffffffffffL) | 0x8000000000000000L);
        var event = AuditEvent.newBuilder().setSchemaVersion(1).setEventId(id.toString())
                .setOccurredAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano()))
                .setSource("obs-currency-exchange-service").setAction("CURRENCY_EXCHANGE_" + action.name())
                .setOperation(AuditOperation.valueOf("AUDIT_OPERATION_" + action.operation()))
                .setOutcome(code == null ? AuditOutcome.AUDIT_OUTCOME_SUCCESS : denied ? AuditOutcome.AUDIT_OUTCOME_DENIED : AuditOutcome.AUDIT_OUTCOME_FAILED);
        if (code != null) event.setReasonCode(code);
        return event;
    }
    private static AuditActor user(Actor actor) {
        return AuditActor.newBuilder().setType(AuditActorType.AUDIT_ACTOR_TYPE_CUSTOMER_USER).setId(actor.userId().toString()).setProfileId(actor.profileId().toString()).build();
    }
    private static AuditAccess web(Actor actor) {
        return AuditAccess.newBuilder().setChannel(AuditChannel.AUDIT_CHANNEL_WEB).setSessionId(actor.sessionId().toString()).build();
    }
    private static AuditResource resource(ExchangeOrder order) {
        return AuditResource.newBuilder().setType("CURRENCY_EXCHANGE").setId(order.id().toString()).setRevision(order.revision()).build();
    }
    private void append(AuditEvent.Builder event) {
        try { outbox.append(UUID.fromString(event.getEventId()), event.getClientId(), JsonFormat.printer().omittingInsignificantWhitespace().print(event)); }
        catch (InvalidProtocolBufferException failure) { throw new IllegalStateException("AUDIT_SERIALIZATION_FAILED", failure); }
    }
}
