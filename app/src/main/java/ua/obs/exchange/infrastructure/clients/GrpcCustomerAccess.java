package ua.obs.exchange.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.exchange.application.CustomerAccess;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.infrastructure.accesswire.CheckProfilePermissionRequest;
import ua.obs.exchange.infrastructure.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.exchange.infrastructure.accesswire.ResolveProfileAccessRequest;
import ua.obs.exchange.infrastructure.authwire.AccessContextServiceGrpc;
import ua.obs.exchange.infrastructure.authwire.ResolveAccessContextRequest;

@Component
class GrpcCustomerAccess implements CustomerAccess, DisposableBean {
    private final ManagedChannel auth;
    private final ManagedChannel access;
    private final long deadlineMs;

    GrpcCustomerAccess(DependencyProperties config) {
        auth = Channels.open(config.auth(), config.certificate(), config.privateKey(), config.ca(), 16384);
        access = Channels.open(config.access(), config.certificate(), config.privateKey(), config.ca(), 16384);
        deadlineMs = config.deadlineMs();
    }

    @Override public Actor authenticate(String token) {
        try {
            var context = AccessContextServiceGrpc.newBlockingStub(auth).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .resolveAccessContext(ResolveAccessContextRequest.newBuilder().setAccessToken(token).setExpectedAudience("obs-corporate-api").build());
            var actor = new Actor(Channels.identifier(context.getUserId()), Channels.identifier(context.getProfileId()),
                    Channels.identifier(context.getLegalEntityId()), Channels.identifier(context.getSessionId()), token);
            if (actor.userId() == null || actor.profileId() == null || actor.clientId() == null || actor.sessionId() == null)
                throw ExchangeProblem.unavailable("INVALID_ACCESS_CONTEXT");
            return actor;
        } catch (StatusRuntimeException error) {
            if (error.getStatus().getCode() == Status.Code.UNAUTHENTICATED) throw new ExchangeProblem(ExchangeProblem.Kind.UNAUTHENTICATED, "INVALID_ACCESS_TOKEN");
            throw ExchangeProblem.unavailable("AUTHENTICATION_UNAVAILABLE");
        }
    }

    @Override public void require(Actor actor, String feature, String action, UUID orderId) {
        try {
            var client = CorporateProfileAccessServiceGrpc.newBlockingStub(access);
            var profile = client.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).resolveProfileAccess(ResolveProfileAccessRequest.newBuilder()
                    .setUserId(actor.userId().toString()).setProfileId(actor.profileId().toString()).build());
            if (!profile.getAllowed() || !actor.userId().toString().equals(profile.getUserId()) || !actor.profileId().toString().equals(profile.getProfileId())
                    || !actor.clientId().toString().equals(profile.getLegalEntityId())) throw ExchangeProblem.forbidden("ACCESS_DENIED");
            var permission = client.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).checkProfilePermission(CheckProfilePermissionRequest.newBuilder()
                    .setUserId(actor.userId().toString()).setProfileId(actor.profileId().toString()).setLegalEntityId(actor.clientId().toString())
                    .setFeatureCode(feature).setAction(action).setResourceType("CURRENCY_EXCHANGE").setResourceId((orderId == null ? actor.clientId() : orderId).toString()).build());
            if (!permission.getAllowed()) throw ExchangeProblem.forbidden("ACCESS_DENIED");
        } catch (StatusRuntimeException error) { throw ExchangeProblem.unavailable("ACCESS_SERVICE_UNAVAILABLE"); }
    }
    @Override public void destroy() { auth.shutdownNow(); access.shutdownNow(); }
}
