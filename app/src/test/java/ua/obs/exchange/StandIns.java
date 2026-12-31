package ua.obs.exchange;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import io.grpc.BindableService;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.api.v1.ExchangeBankConnectorGrpc;
import ua.obs.exchange.api.v1.BankLookupStatus;
import ua.obs.exchange.api.v1.LookupExchangeRequest;
import ua.obs.exchange.api.v1.LookupExchangeResponse;
import ua.obs.exchange.api.v1.SubmitExchangeRequest;
import ua.obs.exchange.api.v1.SubmitExchangeResponse;
import ua.obs.exchange.infrastructure.accesswire.*;
import ua.obs.exchange.infrastructure.accountwire.*;
import ua.obs.exchange.infrastructure.authwire.*;
import ua.obs.exchange.infrastructure.esignwire.*;
import ua.obs.exchange.infrastructure.json.JsonOrderCodec;
import ua.obs.exchange.infrastructure.referencewire.*;

/** Neighbouring services with the behaviour their contracts promise; the state is set by each test. */
final class StandIns {
    record User(UUID id, UUID profile, UUID client, UUID session) { }
    static final Map<String, User> USERS = new ConcurrentHashMap<>();
    /** "user:FEATURE" pairs that are refused. */
    static final Set<String> DENIED = ConcurrentHashMap.newKeySet();
    static final Map<String, AccountDetails> ACCOUNTS = new ConcurrentHashMap<>();
    static final Map<String, Long> LIMITS = new ConcurrentHashMap<>();
    static final Map<String, String> RATES = new ConcurrentHashMap<>();
    static final Map<String, Map<String, String>> DIRECTORIES = new ConcurrentHashMap<>();
    static final Map<String, SigningRequest.Builder> SIGNING = new ConcurrentHashMap<>();
    static final Map<String, String> SIGNING_KEYS = new ConcurrentHashMap<>();
    static final List<SubmitExchangeRequest> BANK = new CopyOnWriteArrayList<>();
    static volatile Function<SubmitExchangeRequest, SubmitExchangeResponse> bankAnswer;
    static final List<LookupExchangeRequest> LOOKUPS = new CopyOnWriteArrayList<>();
    /** Null loses the answer. */
    static volatile Function<LookupExchangeRequest, LookupExchangeResponse> lookupAnswer;
    static LookupExchangeResponse.Builder found(LookupExchangeRequest request, BankLookupStatus status) {
        return LookupExchangeResponse.newBuilder().setOrderId(request.getOrderId()).setClientId(request.getClientId()).setContentHash(request.getContentHash()).setStatus(status);
    }
    static volatile Function<AuthorizationEvidence.Builder, AuthorizationEvidence.Builder> tamper;
    static volatile boolean referenceOutage;
    static volatile Instant now;
    private static final Context.Key<String> CALLER = Context.key("caller");
    private StandIns() { }

    static void reset() {
        for (var state : List.of(USERS, ACCOUNTS, LIMITS, RATES, DIRECTORIES, SIGNING, SIGNING_KEYS)) state.clear();
        DENIED.clear(); MATRIX.clear(); BANK.clear(); LOOKUPS.clear(); referenceOutage = false; tamper = Function.identity();
        lookupAnswer = request -> found(request, BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).build();
        bankAnswer = request -> SubmitExchangeResponse.newBuilder().setAccepted(true).setBankOrderId("BANK-" + request.getOrderId()).build();
    }
    static UUID id() {
        var random = UUID.randomUUID();
        return new UUID((System.currentTimeMillis() << 16) | 0x7000L | random.getMostSignificantBits() & 0xfff, random.getLeastSignificantBits());
    }
    static List<BindableService> services() { return List.of(new Auth(), new Access(), new Accounts(), new Reference(), new Esign(), new Bank()); }

    /** eSign separates document owners from evidence readers by certificate. */
    static final class Identity implements ServerInterceptor {
        @Override public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers, ServerCallHandler<Q, A> next) {
            try {
                var certificate = (X509Certificate) call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION).getPeerCertificates()[0];
                var uri = certificate.getSubjectAlternativeNames().stream().filter(san -> san.getFirst().equals(6)).map(san -> (String) san.get(1)).findFirst().orElseThrow();
                return Contexts.interceptCall(Context.current().withValue(CALLER, uri), call, headers, next);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
    }
    private static <T> void answer(StreamObserver<T> observer, T value) { observer.onNext(value); observer.onCompleted(); }
    private static void refuse(StreamObserver<?> observer, Status status, String code) { observer.onError(status.withDescription(code).asRuntimeException()); }
    private static Timestamp timestamp(Instant value) { return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build(); }

    private static final class Auth extends AccessContextServiceGrpc.AccessContextServiceImplBase {
        @Override public void resolveAccessContext(ResolveAccessContextRequest request, StreamObserver<ResolveAccessContextResponse> observer) {
            var user = USERS.get(request.getAccessToken());
            if (user == null || !"obs-corporate-api".equals(request.getExpectedAudience())) { refuse(observer, Status.UNAUTHENTICATED, "INVALID"); return; }
            answer(observer, ResolveAccessContextResponse.newBuilder().setUserId(user.id().toString()).setProfileId(user.profile().toString())
                    .setLegalEntityId(user.client().toString()).setSessionId(user.session().toString()).build());
        }
    }
    private static final class Access extends CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceImplBase {
        @Override public void resolveProfileAccess(ResolveProfileAccessRequest request, StreamObserver<ResolveProfileAccessResponse> observer) {
            var user = USERS.values().stream().filter(known -> known.id().toString().equals(request.getUserId())).findFirst().orElseThrow();
            answer(observer, ResolveProfileAccessResponse.newBuilder().setAllowed(true).setUserId(request.getUserId()).setProfileId(request.getProfileId())
                    .setLegalEntityId(user.client().toString()).build());
        }
        @Override public void checkProfilePermission(CheckProfilePermissionRequest request, StreamObserver<CheckProfilePermissionResponse> observer) {
            answer(observer, CheckProfilePermissionResponse.newBuilder().setAllowed(request.getResourceType().equals("CURRENCY_EXCHANGE") && !request.getResourceId().isEmpty()
                    && !DENIED.contains(request.getUserId() + ":" + request.getFeatureCode())).build());
        }
    }
    private static final class Accounts extends AccountServiceGrpc.AccountServiceImplBase {
        private static Account account(String id) { return Account.newBuilder().setId(id).setRevision(1).setData(ACCOUNTS.get(id)).build(); }
        @Override public void readAccountForUser(ReadAccountForUserRequest request, StreamObserver<Account> observer) {
            var user = USERS.get(request.getCorporateContextToken());
            var data = ACCOUNTS.get(request.getAccountId());
            if (data == null || !data.getClientId().equals(user.client().toString())) refuse(observer, Status.NOT_FOUND, "ACCOUNT_NOT_FOUND");
            else answer(observer, account(request.getAccountId()));
        }
        /** One account per page, to exercise paging. */
        @Override public void listAccountsForUser(ListAccountsForUserRequest request, StreamObserver<AccountPage> observer) {
            var client = USERS.get(request.getCorporateContextToken()).client().toString();
            var ids = ACCOUNTS.entrySet().stream().filter(e -> e.getValue().getClientId().equals(client)).map(Map.Entry::getKey).sorted().toList();
            int at = request.getPageToken().isEmpty() ? 0 : Integer.parseInt(request.getPageToken());
            var page = AccountPage.newBuilder().addAccounts(account(ids.get(at)));
            if (at + 1 < ids.size()) page.setNextPageToken(Integer.toString(at + 1));
            answer(observer, page.build());
        }
        @Override public void checkPaymentForUser(CheckPaymentForUserRequest request, StreamObserver<PaymentDecision> observer) {
            answer(observer, PaymentDecision.newBuilder().setAllowed(request.getAmountMinor() <= LIMITS.getOrDefault(request.getAccountId(), Long.MAX_VALUE)
                    && request.getCurrencyCode().equals(ACCOUNTS.get(request.getAccountId()).getCurrencyCode())).setAccountRevision(1).build());
        }
    }
    private static final class Reference extends ReferenceDataServiceGrpc.ReferenceDataServiceImplBase {
        @Override public void getOfficialRates(GetOfficialRatesRequest request, StreamObserver<OfficialRates> observer) {
            if (referenceOutage) { refuse(observer, Status.UNAVAILABLE, "DOWN"); return; }
            if (RATES.isEmpty()) { refuse(observer, Status.NOT_FOUND, "RATES_NOT_AVAILABLE"); return; }
            var response = OfficialRates.newBuilder().setDate("2026-12-23");
            for (var currency : request.getCurrenciesCount() == 0 ? RATES.keySet() : request.getCurrenciesList())
                if (RATES.containsKey(currency)) response.addRates(OfficialRate.newBuilder().setCurrency(currency).setUahPerUnit(RATES.get(currency)));
            answer(observer, response.build());
        }
        @Override public void lookupEntries(LookupEntriesRequest request, StreamObserver<LookupEntriesResponse> observer) {
            if (referenceOutage) { refuse(observer, Status.UNAVAILABLE, "DOWN"); return; }
            if (request.getKeysCount() > 100) { refuse(observer, Status.INVALID_ARGUMENT, "TOO_MANY_KEYS"); return; }
            var response = LookupEntriesResponse.newBuilder();
            for (var key : request.getKeysList()) {
                var directory = DIRECTORIES.get(key.getDirectory());
                var result = LookupResult.newBuilder().setKey(key);
                if (directory == null) result.setStatus(LookupStatus.LOOKUP_STATUS_UNAVAILABLE);
                else if (!directory.containsKey(key.getCode())) result.setStatus(LookupStatus.LOOKUP_STATUS_NOT_FOUND);
                else result.setStatus(LookupStatus.LOOKUP_STATUS_FOUND).setEntry(Entry.newBuilder().setCode(key.getCode()).setName(directory.get(key.getCode())).setActive(true));
                response.addResults(result);
            }
            answer(observer, response.build());
        }
        @Override public void listEntries(ListEntriesRequest request, StreamObserver<ListEntriesResponse> observer) {
            var response = ListEntriesResponse.newBuilder();
            new TreeMap<>(DIRECTORIES.get(request.getDirectory())).forEach((code, name) -> response.addEntries(Entry.newBuilder().setCode(code).setName(name).setActive(true)));
            answer(observer, response.build());
        }
    }
    /** The matrix of the company; empty means it is not configured. */
    static final List<UUID> MATRIX = new CopyOnWriteArrayList<>();
    static final UUID GROUP = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000009");
    static byte[] signedFor(SigningRequest.Builder signing, UUID user) {
        var mapper = new JsonMapper();
        var fields = new LinkedHashMap<String, Object>(mapper.readValue(Base64.getDecoder().decode(signing.getContentBase64()), LinkedHashMap.class));
        fields.put("schema", "obs-esign-envelope-v2");
        fields.put("matrixPayloadBase64", Base64.getEncoder().encodeToString(String.join("\n", "obs-signature-matrix-v1", signing.getClientId(), SESSION.toString(), "4", signing.getResourceType(),
                signing.getResourceId(), Long.toString(signing.getResourceRevision()), signing.getContentHash(), GROUP.toString(), user.toString()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return mapper.writeValueAsBytes(fields);
    }
    private static final class Esign extends EsignServiceGrpc.EsignServiceImplBase {
        @Override public void registerDocument(RegisterDocumentRequest request, StreamObserver<SigningRequest> observer) {
            if (!"spiffe://obs.test/currency-exchange".equals(CALLER.get())) { refuse(observer, Status.PERMISSION_DENIED, "WORKLOAD_ACCESS_REJECTED"); return; }
            if (!request.getUseSignatureMatrix() || request.getRequiredSignersCount() != 0) { refuse(observer, Status.INVALID_ARGUMENT, "SIGNATURE_MATRIX_REQUIRED"); return; }
            var known = SIGNING_KEYS.get(request.getIdempotencyKey());
            if (known != null) { answer(observer, SIGNING.get(known).build()); return; }
            if (MATRIX.isEmpty()) { refuse(observer, Status.ABORTED, "SIGNATURE_MATRIX_NOT_CONFIGURED"); return; }
            boolean open = SIGNING.values().stream().anyMatch(other -> other.getResourceId().equals(request.getResourceId()) && other.getResourceRevision() == request.getResourceRevision()
                    && now.isBefore(Instant.ofEpochSecond(other.getExpiresAt().getSeconds())));
            if (open) { refuse(observer, Status.ABORTED, "SIGNING_REQUEST_ALREADY_EXISTS"); return; }
            var envelope = new LinkedHashMap<String, Object>();
            envelope.put("schema", "obs-esign-envelope-v1"); envelope.put("clientId", request.getClientId()); envelope.put("resourceType", request.getResourceType());
            envelope.put("resourceId", request.getResourceId()); envelope.put("resourceRevision", request.getResourceRevision());
            envelope.put("contentHash", request.getContentHash()); envelope.put("payloadBase64", Base64.getEncoder().encodeToString(request.getContent().toByteArray()));
            var content = new JsonMapper().writeValueAsBytes(envelope);
            var id = id().toString();
            SIGNING.put(id, SigningRequest.newBuilder().setId(id).setClientId(request.getClientId()).setResourceType(request.getResourceType()).setResourceId(request.getResourceId())
                    .setResourceRevision(request.getResourceRevision()).setContentHash(request.getContentHash()).setSigningHash(JsonOrderCodec.sha256(content))
                    .setContentBase64(Base64.getEncoder().encodeToString(content)).setDisplayJson(request.getDisplayJson()).addAllRequiredSigners(MATRIX.stream().map(UUID::toString).toList())
                    .setState("OPEN").setExpiresAt(request.getExpiresAt()));
            SIGNING_KEYS.put(request.getIdempotencyKey(), id);
            answer(observer, SIGNING.get(id).build());
        }
        @Override public void readAuthorization(ReadAuthorizationRequest request, StreamObserver<AuthorizationEvidence> observer) {
            if (!"spiffe://obs.test/currency-exchange-evidence".equals(CALLER.get())) { refuse(observer, Status.PERMISSION_DENIED, "WORKLOAD_ACCESS_REJECTED"); return; }
            var signing = SIGNING.get(request.getRequestId());
            if (!signing.getState().equals("VERIFIED")) { refuse(observer, Status.ABORTED, "REQUEST_NOT_VERIFIED"); return; }
            var evidence = AuthorizationEvidence.newBuilder().setRequestId(signing.getId()).setClientId(signing.getClientId()).setResourceType(signing.getResourceType())
                    .setResourceId(signing.getResourceId()).setResourceRevision(signing.getResourceRevision()).setContentHash(signing.getContentHash())
                    .setSigningHash(signing.getSigningHash()).setState("VERIFIED").setSignedContent(ByteString.copyFrom(Base64.getDecoder().decode(signing.getContentBase64())))
                    .setMatrixSessionId(SESSION.toString()).setMatrixRevision(4);
            for (var user : signing.getRequiredSignersList()) evidence.addSignatures(VerifiedSignature.newBuilder().setUserId(user).setKeyId(id().toString()).setCertificateBase64("AQID")
                    .setSignatureBase64("BAUG").setVerifiedAt(timestamp(now)).setGroupId(GROUP.toString()).setSignedContent(ByteString.copyFrom(signedFor(signing, UUID.fromString(user)))));
            answer(observer, tamper.apply(evidence).build());
        }
    }
    private static final class Bank extends ExchangeBankConnectorGrpc.ExchangeBankConnectorImplBase {
        @Override public void lookupExchange(LookupExchangeRequest request, StreamObserver<LookupExchangeResponse> observer) {
            LOOKUPS.add(request);
            var response = lookupAnswer.apply(request);
            if (response == null) refuse(observer, Status.UNAVAILABLE, "LOST"); else answer(observer, response);
        }
        @Override public void submitExchange(SubmitExchangeRequest request, StreamObserver<SubmitExchangeResponse> observer) {
            BANK.add(request);
            var response = bankAnswer.apply(request);
            if (response == null) refuse(observer, Status.UNAVAILABLE, "LOST"); else answer(observer, response);
        }
    }
}
