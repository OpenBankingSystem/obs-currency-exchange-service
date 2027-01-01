package ua.obs.exchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.netty.handler.ssl.ClientAuth;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.api.v1.*;
import ua.obs.exchange.application.OrderDispatch;
import ua.obs.exchange.infrastructure.accountwire.AccountDetails;
import ua.obs.exchange.infrastructure.accountwire.AccountStatus;

/** Real PostgreSQL, migrations, HTTP and mTLS; neighbouring services are controlled stand-ins behind real channels. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CurrencyExchangeIntegrationTest {
    /** Wednesday, noon in Kyiv. */
    private static final Instant NOON = Instant.parse("2026-12-23T10:00:00Z");
    private static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");
    private static final TlsTestMaterial tls;
    private static final Server neighbours;
    static {
        try {
            tls = new TlsTestMaterial();
            postgres.start();
            var server = NettyServerBuilder.forPort(0).intercept(new StandIns.Identity()).sslContext(GrpcSslContexts.forServer(tls.authorized.certificate().toFile(),
                    tls.authorized.key().toFile()).trustManager(tls.caCertificate.toFile()).clientAuth(ClientAuth.REQUIRE).build());
            StandIns.services().forEach(server::addService);
            neighbours = server.build().start();
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }

    @TestConfiguration static class Time {
        @Bean @Primary Clock testClock() {
            return new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(StandIns.now, zone); }
                @Override public Instant instant() { return StandIns.now; }
            };
        }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.grpc.server.port", () -> 0);
        registry.add("obs.audit.relay-enabled", () -> false);
        registry.add("exchange.dispatch.enabled", () -> false);
        registry.add("exchange.orders.dispatch-attempts", () -> 3);
        registry.add("exchange.grpc.bank-connectors", () -> "spiffe://obs.test/bank-connector");
        var address = "localhost:" + neighbours.getPort();
        for (var name : List.of("dependencies.auth", "dependencies.access", "dependencies.account", "dependencies.reference", "dependencies.esign", "bank.address"))
            registry.add("exchange." + name, () -> address);
        registry.add("spring.ssl.bundle.pem.grpc-server.keystore.certificate", () -> tls.authorized.certificate().toString());
        registry.add("spring.ssl.bundle.pem.grpc-server.keystore.private-key", () -> tls.authorized.key().toString());
        registry.add("spring.ssl.bundle.pem.grpc-server.truststore.certificate", () -> tls.caCertificate.toString());
        for (var group : List.of("dependencies", "bank")) {
            registry.add("exchange." + group + ".certificate", () -> tls.authorized.certificate().toString());
            registry.add("exchange." + group + ".private-key", () -> tls.authorized.key().toString());
            registry.add("exchange." + group + ".ca", () -> tls.caCertificate.toString());
        }
        registry.add("exchange.dependencies.evidence-certificate", () -> tls.reader.certificate().toString());
        registry.add("exchange.dependencies.evidence-private-key", () -> tls.reader.key().toString());
    }

    @Autowired JdbcTemplate sql;
    @Autowired OrderDispatch dispatch;
    @Autowired GrpcServerLifecycle grpc;
    @Value("${local.server.port}") int port;
    private static final HttpClient http = HttpClient.newHttpClient();
    private static final JsonMapper json = new JsonMapper();
    private final List<ManagedChannel> channels = new ArrayList<>();
    private StandIns.User owner, colleague, stranger;
    private String uah, usd, eur;

    @BeforeEach void reset() {
        sql.execute("TRUNCATE exchange.orders, exchange.audit_outbox CASCADE");
        StandIns.reset();
        StandIns.now = NOON;
        var client = StandIns.id();
        owner = user("owner", client); colleague = user("colleague", client); stranger = user("stranger", StandIns.id());
        StandIns.MATRIX.addAll(List.of(owner.id(), colleague.id()));
        uah = account(client, "UAH", "UA213223130000026007233566001", 100_000_000_00L);
        usd = account(client, "USD", "UA903052992990004149123456789", 0L);
        eur = account(client, "EUR", "UA573543470006762462054925026", 50_000_00L);
        StandIns.RATES.putAll(Map.of("USD", "41.25", "EUR", "48.1234"));
        StandIns.DIRECTORIES.put("kod_f092", Map.of("010", "Куплено для поточних торгівельних операцій", "050", "Куплено для дивідендів", "084", "Куплено фізичними особами", "211", "Продано валютну виручку"));
        StandIns.DIRECTORIES.put("kl_r040", Map.of("8443", "Конверсія"));
        StandIns.DIRECTORIES.put("non_working_days", Map.of("2026-12-25", "Різдво"));
    }
    @AfterAll static void close() { neighbours.shutdownNow(); postgres.stop(); http.close(); }

    @Test void buysCurrencyFromDraftToExecution() throws Exception {
        var draft = create("owner", purchase("1"));
        assertThat(draft.path("state").stringValue()).isEqualTo("DRAFT");
        var id = draft.path("id").stringValue();
        var ready = step("owner", id, "ready", 1);
        assertThat(ready.path("indication").path("debitMinor").longValue()).isEqualTo(41_250_000);
        assertThat(ready.path("indication").path("creditMinor").longValue()).isEqualTo(1_000_000);
        assertThat(error(post("owner", id, "authorize", 2, "early"))).isEqualTo("409 SIGNATURE_REQUIRED");
        var signing = step("owner", id, "signing", 2);
        assertThat(signing.path("revision").longValue()).as("opening a request does not change what is signed").isEqualTo(2);
        var requestId = signing.path("signing").path("requestId").stringValue();
        assertThat(step("colleague", id, "signing", 2).path("signing").path("requestId").stringValue()).as("the second signer joins").isEqualTo(requestId);
        assertThat(error(post("owner", id, "authorize", 2, "unsigned"))).isEqualTo("409 SIGNATURE_REQUIRED");
        var request = StandIns.SIGNING.get(requestId);
        var signed = json.readTree(Base64.getDecoder().decode(json.readTree(Base64.getDecoder().decode(request.getContentBase64())).path("payloadBase64").stringValue()));
        assertThat(signed.path("terms").path("amountMinor").longValue()).isEqualTo(1_000_000);
        assertThat(signed.path("debitIban").stringValue()).isEqualTo("UA213223130000026007233566001");
        var shown = json.readTree(request.getDisplayJson());
        for (var term : signed.path("terms").properties())
            if (!term.getValue().isNull() && !term.getKey().endsWith("AccountId")) assertThat(shown.get(term.getKey())).as("the signer sees " + term.getKey()).isEqualTo(term.getValue());
        request.setState("VERIFIED");
        assertThat(step("owner", id, "authorize", 2).path("state").stringValue()).isEqualTo("AUTHORIZED");
        // The evidence is already stored, so the end of the signing request changes nothing.
        StandIns.now = NOON.plusSeconds(3600);
        var queued = step("owner", id, "submit", 3);
        assertThat(queued.path("state").stringValue()).isEqualTo("QUEUED");
        assertThat(queued.path("expectedValueDate").stringValue()).as("spot over a holiday and a weekend").isEqualTo("2026-12-28");

        assertThat(dispatch.dispatchNext()).isTrue();
        assertThat(dispatch.dispatchNext()).isFalse();
        var sent = StandIns.BANK.getFirst();
        assertThat(sent.getOrderId()).isEqualTo(id);
        assertThat(sent.getTerms().getGroundCode()).isEqualTo("010");
        assertThat(sent.getTerms().getCreditIban()).isEqualTo("UA903052992990004149123456789");
        assertThat(sent.getSignedBody().toByteArray()).isEqualTo(Base64.getDecoder().decode(request.getContentBase64()));
        assertThat(sent.getMatrixRevision()).isEqualTo(4);
        assertThat(sent.getSignaturesList()).extracting(ExchangeSignature::getUserId).containsExactlyInAnyOrder(owner.id().toString(), colleague.id().toString());
        assertThat(sent.getSignatures(0).getSignedBody()).isNotEqualTo(sent.getSignatures(1).getSignedBody());

        var result = executed(id, "event-1", "41.60", 41_600_000, 1_000_000);
        assertThat(events(tls.connector).reportExchangeResult(result).getRevision()).isEqualTo(7);
        assertThat(events(tls.connector).reportExchangeResult(result).getRevision()).as("repeated event").isEqualTo(7);
        assertThatThrownBy(() -> events(tls.connector).reportExchangeResult(executed(id, "event-1", "41.70", 41_700_000, 1_000_000)))
                .satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));
        var done = get("owner", "/orders/" + id);
        assertThat(done.path("state").stringValue()).isEqualTo("EXECUTED");
        assertThat(done.path("execution").path("debitedMinor").longValue()).isEqualTo(41_600_000);
        assertThat(done.path("execution").path("discrepancies").isEmpty()).isTrue();
        assertThat(get("owner", "/orders/" + id + "/history").valueStream().map(line -> line.path("operation").stringValue()))
                .containsExactly("CREATED", "READY", "SIGNING_REQUESTED", "AUTHORIZED", "SUBMITTED", "DISPATCH_STARTED", "ACCEPTED_BY_BANK", "EXECUTED");
        var audit = sql.queryForList("SELECT payload FROM exchange.audit_outbox ORDER BY sequence", String.class);
        assertThat(audit).hasSize(10).noneMatch(event -> event.contains("UA21") || event.contains("Обладнання") || event.contains("1000000"));
        assertThat(audit).filteredOn(event -> event.contains("SIGNATURE_REQUIRED")).hasSize(2).allMatch(event -> event.contains("AUDIT_OUTCOME_FAILED"));
    }

    @Test void checksAccountsNeedAndDirectoriesBeforeSigning() throws Exception {
        var held = account(owner.client(), "USD", "UA083052992990004149123456788", 10_000_00L);
        var id = create("owner", purchase("1")).path("id").stringValue();
        assertThat(issues(post("owner", id, "ready", 1, "k1"))).contains("ownFundsExemption:OWN_CURRENCY_IS_SUFFICIENT:ERROR");
        var exempt = purchase("1");
        exempt.put("ownFundsExemption", "Кошти зарезервовані за кредитним договором");
        assertThat(send("owner", "PUT", "/orders/" + id, "k2", Map.of("expectedRevision", 1, "terms", exempt)).statusCode()).isEqualTo(200);
        var check = get("owner", "/orders/" + id + "/check");
        assertThat(check.path("valid").booleanValue()).isTrue();
        assertThat(check.path("issues").toString()).contains("OWN_CURRENCY_IS_SUFFICIENT", "WARNING");
        StandIns.ACCOUNTS.remove(held);

        StandIns.LIMITS.put(uah, 1_000L);
        assertThat(issues(post("owner", id, "ready", 2, "k3"))).contains("debitAccountId:DEBIT_NOT_ALLOWED:ERROR");
        StandIns.LIMITS.clear();
        StandIns.DIRECTORIES.put("kod_f092", Map.of("050", "Куплено для дивідендів"));
        assertThat(issues(post("owner", id, "ready", 2, "k4"))).contains("groundCode:UNKNOWN_CODE:ERROR");
        StandIns.DIRECTORIES.remove("kod_f092");
        StandIns.DIRECTORIES.remove("non_working_days");
        assertThat(get("owner", "/orders/" + id + "/check").path("issues").toString()).contains("NOT_VERIFIED", "BANK_CALENDAR_NOT_VERIFIED");
        StandIns.referenceOutage = true;
        assertThat(error(post("owner", id, "ready", 2, "k5"))).isEqualTo("503 RATES_UNAVAILABLE");
        StandIns.referenceOutage = false;
        StandIns.ACCOUNTS.computeIfPresent(usd, (key, data) -> data.toBuilder().setStatus(AccountStatus.ACCOUNT_STATUS_BLOCKED).build());
        assertThat(issues(post("owner", id, "ready", 2, "k6"))).contains("creditAccountId:ACCOUNT_NOT_ACTIVE:ERROR");
        StandIns.ACCOUNTS.computeIfPresent(usd, (key, data) -> data.toBuilder().setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE).build());
        assertThat(post("owner", id, "ready", 2, "k5").statusCode()).as("a failed request does not use up its key").isEqualTo(200);
    }

    @Test void refusesBrokenDraftsWithoutStoringThem() throws Exception {
        var broken = purchase("1");
        broken.remove("contract");
        broken.put("dealType", "SELL");
        assertThat(issues(send("owner", "POST", "/orders", "k1", broken))).contains("dealType:DEAL_TYPE_DOES_NOT_MATCH_CURRENCIES:ERROR");
        var fraction = purchase("1");
        fraction.put("amountMinor", 10.5);
        assertThat(error(send("owner", "POST", "/orders", "k2", fraction))).isEqualTo("400 INVALID_REQUEST");
        var unknown = purchase("1");
        unknown.put("clientId", UUID.randomUUID().toString());
        assertThat(error(send("owner", "POST", "/orders", "k3", unknown))).isEqualTo("400 INVALID_REQUEST");
        assertThat(error(send("owner", "POST", "/orders", "bad key", purchase("1")))).isEqualTo("400 INVALID_IDEMPOTENCY_KEY");
        assertThat(sql.queryForObject("SELECT count(*) FROM exchange.orders", Integer.class)).isZero();
    }

    @Test void isolatesCompaniesAndPermissions() throws Exception {
        var id = create("owner", purchase("1")).path("id").stringValue();
        assertThat(error(send("stranger", "GET", "/orders/" + id, null, null))).isEqualTo("404 ORDER_NOT_FOUND");
        assertThat(error(post("stranger", id, "cancel", 1, "k"))).isEqualTo("404 ORDER_NOT_FOUND");
        assertThat(get("stranger", "/orders").path("orders").isEmpty()).isTrue();
        var theirs = create("stranger", purchase("1")).path("id").stringValue();
        assertThat(error(post("stranger", theirs, "ready", 1, "k2"))).as("another company's account").isEqualTo("403 ACCOUNT_DENIED");
        assertThat(error(send("nobody", "GET", "/orders", null, null))).isEqualTo("401 INVALID_ACCESS_TOKEN");
        StandIns.DENIED.addAll(List.of(owner.id() + ":PAYMENTS_APPROVE", owner.id() + ":PAYMENTS_SEND"));
        step("owner", id, "ready", 1);
        assertThat(error(post("owner", id, "signing", 2, "k3"))).isEqualTo("403 ACCESS_DENIED");
        assertThat(error(post("owner", id, "submit", 2, "k4"))).isEqualTo("403 ACCESS_DENIED");
        assertThat(sql.queryForList("SELECT payload FROM exchange.audit_outbox", String.class)).filteredOn(event -> event.contains("AUDIT_OUTCOME_DENIED")).hasSize(3);
    }

    @Test void repeatsAndConcurrentRequestsChangeAnOrderOnce() throws Exception {
        var body = purchase("1");
        Callable<HttpResponse<String>> request = () -> send("owner", "POST", "/orders", "same-key", body);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var ids = new HashSet<String>();
            for (var answer : pool.invokeAll(Collections.nCopies(8, request))) {
                assertThat(answer.get().statusCode()).isEqualTo(201);
                ids.add(json.readTree(answer.get().body()).path("id").stringValue());
            }
            assertThat(ids).hasSize(1);
        }
        assertThat(error(send("owner", "POST", "/orders", "same-key", purchase("2")))).isEqualTo("409 IDEMPOTENCY_CONFLICT");
        assertThat(error(send("owner", "POST", "/orders", "other-key", body))).isEqualTo("409 DOCUMENT_NUMBER_USED");
        var id = get("owner", "/orders").path("orders").get(0).path("id").stringValue();
        assertThat(error(post("owner", id, "cancel", 5, "k1"))).isEqualTo("409 REVISION_CONFLICT");
        step("owner", id, "cancel", 1);
        assertThat(error(post("owner", id, "ready", 2, "k2"))).isEqualTo("409 INVALID_ORDER_STATE");
        create("owner", body);
        assertThat(get("owner", "/orders?state=CANCELLED").path("orders").size()).isEqualTo(1);
        var first = get("owner", "/orders?size=1");
        assertThat(get("owner", "/orders?size=1&pageToken=" + first.path("nextPageToken").stringValue()).path("orders").get(0).path("id").stringValue()).isEqualTo(id);
    }

    @Test void replacesExpiredSigningAndRejectsForeignEvidence() throws Exception {
        var id = create("owner", purchase("1")).path("id").stringValue();
        step("owner", id, "ready", 1);
        var first = step("owner", id, "signing", 2).path("signing").path("requestId").stringValue();
        StandIns.now = NOON.plusSeconds(24 * 3600);
        var second = step("colleague", id, "signing", 2).path("signing").path("requestId").stringValue();
        assertThat(second).isNotEqualTo(first);
        StandIns.SIGNING.get(second).setState("VERIFIED");
        List<java.util.function.UnaryOperator<ua.obs.exchange.infrastructure.esignwire.AuthorizationEvidence.Builder>> forgeries = List.of(
                evidence -> evidence.setResourceRevision(9), evidence -> evidence.clearMatrixSessionId(), evidence -> evidence.clearSignatures(),
                evidence -> evidence.setTestSigning(true).setState("TEST_VERIFIED"), evidence -> evidence.setMatrixRevision(5),
                evidence -> evidence.setSignedContent(com.google.protobuf.ByteString.copyFromUtf8("{}")),
                evidence -> evidence.setSignatures(1, evidence.getSignatures(0)),
                evidence -> evidence.setSignatures(0, evidence.getSignatures(0).toBuilder().setSignedContent(evidence.getSignedContent())),
                evidence -> evidence.setSignatures(0, evidence.getSignatures(0).toBuilder().setUserId(stranger.id().toString())));
        for (var forgery : forgeries) {
            StandIns.tamper = forgery::apply;
            assertThat(error(post("colleague", id, "authorize", 2, UUID.randomUUID().toString()))).isEqualTo("409 INVALID_SIGNING_EVIDENCE");
        }
        StandIns.tamper = evidence -> evidence;
        assertThat(step("colleague", id, "authorize", 2).path("state").stringValue()).isEqualTo("AUTHORIZED");
    }

    @Test void refusesToSignWithoutAMatrix() throws Exception {
        var id = create("owner", purchase("1")).path("id").stringValue();
        step("owner", id, "ready", 1);
        StandIns.MATRIX.clear();
        assertThat(error(post("owner", id, "signing", 2, "none"))).isEqualTo("409 SIGNATURE_MATRIX_NOT_CONFIGURED");
    }

    @Test void upgradeAsksForNewSignaturesUnlessTheBankMayHaveTheOrder() throws Exception {
        sql.execute("DROP DATABASE IF EXISTS upgrade");
        sql.execute("CREATE DATABASE upgrade");
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/upgrade");
        var flyway = org.flywaydb.core.Flyway.configure().dataSource(url, postgres.getUsername(), postgres.getPassword()).schemas("exchange").defaultSchema("exchange");
        flyway.target("1").load().migrate();
        var old = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword()));
        var ids = new LinkedHashMap<String, UUID>();
        for (var name : List.of("READY", "READY signing", "AUTHORIZED", "QUEUED", "QUEUED tried", "IN_BANK", "FAILED")) {
            var state = name.split(" ")[0];
            var id = old.queryForObject("""
                    INSERT INTO exchange.orders (client_id, created_by, deal_type, document_number, terms, state, revision, signed_content, content_hash, signing, bank_order_id, failure_code, created_at, updated_at)
                    VALUES (?, ?, 'BUY', ?, '{}', ?, 4, 'x', repeat('a', 64), ?::jsonb, ?, ?, now(), now()) RETURNING order_id
                    """, UUID.class, StandIns.id(), StandIns.id(), name, state, name.equals("READY") ? null : "{\"signer\":\"one\",\"attempt\":1}",
                    state.equals("IN_BANK") ? "B" : null, state.equals("FAILED") ? "DISPATCH_ATTEMPTS_EXHAUSTED" : null);
            ids.put(name, id);
            if (!state.equals("READY")) old.update("INSERT INTO exchange.signing_evidence VALUES (?, gen_random_uuid(), 'x', repeat('b', 64), '[]', false)", id);
            // A manual retry leaves zero attempts although the bank was already asked.
            if (state.equals("QUEUED")) old.update("INSERT INTO exchange.dispatches (order_id, state, attempts, available_at) VALUES (?, 'PENDING', 0, now())", id);
            if (state.equals("FAILED")) old.update("INSERT INTO exchange.dispatches (order_id, state, attempts, available_at) VALUES (?, 'DONE', 8, now())", id);
            if (List.of("QUEUED tried", "IN_BANK", "FAILED").contains(name))
                old.update("INSERT INTO exchange.order_history (order_id, revision, to_state, operation, actor, occurred_at) VALUES (?, 4, 'SENDING', 'DISPATCH_STARTED', 'job', now())", id);
        }
        flyway.target("latest").load().migrate();

        for (var name : List.of("READY signing", "AUTHORIZED", "QUEUED")) {
            assertThat(old.queryForMap("SELECT state, revision, signing FROM exchange.orders WHERE order_id = ?", ids.get(name))).as(name)
                    .containsEntry("state", "READY").containsEntry("revision", 5L).containsEntry("signing", null);
            assertThat(old.queryForObject("SELECT code FROM exchange.order_history WHERE order_id = ? AND operation = 'SIGNATURE_RECALLED'", String.class, ids.get(name)))
                    .isEqualTo("SIGNATURE_MATRIX_REQUIRED");
        }
        assertThat(old.queryForObject("SELECT revision FROM exchange.orders WHERE order_id = ?", Long.class, ids.get("READY"))).as("never signed").isEqualTo(4);
        assertThat(old.queryForList("SELECT order_id FROM exchange.dispatches WHERE submitted", UUID.class)).containsExactlyInAnyOrder(ids.get("QUEUED tried"), ids.get("FAILED"));
        assertThat(old.queryForMap("SELECT o.state, o.failure_code, d.state AS dispatch FROM exchange.orders o JOIN exchange.dispatches d USING (order_id) WHERE order_id = ?", ids.get("FAILED")))
                .as("given up without an answer").containsEntry("state", "OUTCOME_UNKNOWN").containsEntry("failure_code", null).containsEntry("dispatch", "PENDING");
        assertThat(old.queryForList("SELECT order_id FROM exchange.signing_evidence", UUID.class))
                .containsExactlyInAnyOrder(ids.get("QUEUED tried"), ids.get("IN_BANK"), ids.get("FAILED"));
        assertThat(old.queryForObject("SELECT count(*) FROM exchange.orders WHERE signing ? 'signer'".replace("?", "??"), Integer.class)).isZero();
        assertThatThrownBy(() -> old.update("INSERT INTO exchange.signing_evidence VALUES (?, gen_random_uuid(), 'x', repeat('b', 64), '[]', false, NULL, NULL, '[]')", ids.get("READY")))
                .hasMessageContaining("signing_evidence_matrix");
    }

    @Test void sendsAnOrderSignedBeforeTheUpgradeWithItsOwnEvidence() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        // What V2 leaves of an order the bank may already have: one signature without a group or a session.
        sql.execute("ALTER TABLE exchange.signing_evidence DROP CONSTRAINT signing_evidence_matrix");
        try {
            sql.update("UPDATE exchange.signing_evidence SET matrix_session_id = NULL, matrix_revision = NULL, signatures = jsonb_build_array((signatures -> 0) - 'groupId' - 'signedContent')");
            assertThat(dispatch.dispatchNext()).isTrue();
        } finally {
            sql.execute("ALTER TABLE exchange.signing_evidence ADD CONSTRAINT signing_evidence_matrix CHECK (matrix_session_id IS NOT NULL AND matrix_revision > 0) NOT VALID");
        }
        var sent = StandIns.BANK.getFirst();
        assertThat(sent.hasMatrixSessionId()).isFalse();
        assertThat(sent.getSignaturesList()).singleElement().satisfies(signature -> assertThat(signature.hasGroupId()).isFalse());
        assertThat(get("owner", "/orders/" + id).path("state").stringValue()).isEqualTo("IN_BANK");
    }

    @Test void aLostAcceptanceIsFoundInsteadOfSentAgain() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        StandIns.bankAnswer = request -> null;
        StandIns.lookupAnswer = request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED).setBankOrderId("BANK-7").build();
        assertThat(dispatch.dispatchNext()).isTrue();
        StandIns.now = StandIns.now.plusSeconds(60);
        assertThat(dispatch.dispatchNext()).isTrue();
        assertThat(get("owner", "/orders/" + id).path("state").stringValue()).isEqualTo("IN_BANK");
        assertThat(get("owner", "/orders/" + id).path("bankOrderId").stringValue()).isEqualTo("BANK-7");
        assertThat(StandIns.BANK).hasSize(1);
        assertThat(dispatch.dispatchNext()).isFalse();
    }

    @Test void anUnknownOutcomeIsNeverSentAgainUntilTheBankAnswers() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        StandIns.bankAnswer = request -> null;
        var answers = List.<Function<LookupExchangeRequest, LookupExchangeResponse>>of(request -> null,
                request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_UNKNOWN).build(),
                request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).setContentHash("0".repeat(64)).build(),
                request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).setClientId("another").build(),
                request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_NOT_ACCEPTED).setBankOrderId("BANK-1").build(),
                request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_ACCEPTED).build());
        assertThat(dispatch.dispatchNext()).isTrue();
        for (var answer : answers) {
            StandIns.lookupAnswer = answer;
            StandIns.now = StandIns.now.plusSeconds(3600);
            assertThat(dispatch.dispatchNext()).isTrue();
        }
        assertThat(StandIns.BANK).as("sent once whatever the unclear answers").hasSize(1);
        assertThat(StandIns.LOOKUPS).hasSize(6);
        var unknown = get("owner", "/orders/" + id);
        assertThat(unknown.path("state").stringValue()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(unknown.path("failureCode").isMissingNode()).isTrue();
        assertThat(unknown.path("retryable").booleanValue()).isTrue();
        assertThat(error(send("owner", "POST", "/orders", "dup", purchase("1")))).isEqualTo("409 DOCUMENT_NUMBER_USED");
        assertThat(error(post("owner", id, "cancel", unknown.path("revision").longValue(), "c"))).isEqualTo("409 INVALID_ORDER_STATE");
        // The company may only hurry the question.
        step("owner", id, "retry", unknown.path("revision").longValue());
        assertThat(dispatch.dispatchNext()).isTrue();
        assertThat(StandIns.BANK).hasSize(1);
        assertThat(StandIns.LOOKUPS).hasSize(7);

        // The bank's own report settles it, but only for the content that was signed.
        var report = ReportExchangeResultRequest.newBuilder().setEventId("late").setClientId(owner.client().toString()).setOrderId(id).setBankOrderId("BANK-9").setRejection(ExchangeRejection.newBuilder().setCode("LIMIT_EXCEEDED")).build();
        var hash = StandIns.BANK.getFirst().getContentHash();
        assertThatThrownBy(() -> events(tls.connector).reportExchangeResult(report)).satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.ABORTED));
        assertThatThrownBy(() -> events(tls.connector).reportExchangeResult(report.toBuilder().setContentHash("0".repeat(64)).build()))
                .satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));
        events(tls.connector).reportExchangeResult(report.toBuilder().setContentHash(hash).build());
        events(tls.connector).reportExchangeResult(report.toBuilder().setContentHash(hash).build());
        var rejected = get("owner", "/orders/" + id);
        assertThat(rejected.path("state").stringValue()).isEqualTo("REJECTED");
        assertThat(rejected.path("bankOrderId").stringValue()).isEqualTo("BANK-9");
        StandIns.now = StandIns.now.plusSeconds(3600);
        assertThat(dispatch.dispatchNext()).as("nothing is left to ask").isFalse();
    }

    @Test void whatTheBankNeverTookCanBeGivenUp() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        StandIns.bankAnswer = request -> null;
        for (int i = 0; i < 4; i++) { assertThat(dispatch.dispatchNext()).isTrue(); StandIns.now = StandIns.now.plusSeconds(3600); }
        var failed = get("owner", "/orders/" + id);
        assertThat(failed.path("failureCode").stringValue()).isEqualTo("DISPATCH_ATTEMPTS_EXHAUSTED");
        assertThat(step("owner", id, "cancel", failed.path("revision").longValue()).path("state").stringValue()).isEqualTo("CANCELLED");
        assertThat(send("owner", "POST", "/orders", "again", purchase("1")).statusCode()).as("its number is free again").isEqualTo(201);
        assertThat(dispatch.dispatchNext()).isFalse();
    }

    @Test void aRejectionFoundByALookupIsFinal() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        StandIns.bankAnswer = request -> null;
        StandIns.lookupAnswer = request -> StandIns.found(request, BankLookupStatus.BANK_LOOKUP_STATUS_REJECTED).setCode("DISPATCH_ATTEMPTS_EXHAUSTED").build();
        dispatch.dispatchNext();
        StandIns.now = StandIns.now.plusSeconds(60);
        assertThat(dispatch.dispatchNext()).isTrue();
        var refused = get("owner", "/orders/" + id);
        assertThat(refused.path("failureCode").stringValue()).as("our own code cannot come from the bank").isEqualTo("BANK_REJECTED");
        assertThat(refused.path("retryable").booleanValue()).isFalse();
        assertThat(StandIns.BANK).hasSize(1);
    }

    @Test void repeatsUnknownBankAnswersButNeverARefusal() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        StandIns.bankAnswer = request -> null;
        assertThatThrownBy(() -> events(tls.connector).reportExchangeResult(executed(id, "e", "41.60", 41_600_000, 1_000_000)))
                .as("acceptance is not recorded yet").satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.ABORTED));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThat(dispatch.dispatchNext()).isTrue();
            assertThat(dispatch.dispatchNext()).as("waits before the next attempt").isFalse();
            StandIns.now = StandIns.now.plusSeconds(60);
        }
        assertThat(get("owner", "/orders/" + id).path("state").stringValue()).isEqualTo("OUTCOME_UNKNOWN");
        StandIns.now = StandIns.now.plusSeconds(900);
        assertThat(dispatch.dispatchNext()).as("the bank proves that it never took the order").isTrue();
        var failed = get("owner", "/orders/" + id);
        assertThat(failed.path("failureCode").stringValue()).isEqualTo("DISPATCH_ATTEMPTS_EXHAUSTED");
        assertThat(failed.path("retryable").booleanValue()).isTrue();
        assertThat(error(send("owner", "POST", "/orders", "again", purchase("1")))).as("the bank may still have it").isEqualTo("409 DOCUMENT_NUMBER_USED");
        StandIns.bankAnswer = request -> SubmitExchangeResponse.newBuilder().setCode("LIMIT_EXCEEDED").build();
        step("owner", id, "retry", failed.path("revision").longValue());
        assertThat(dispatch.dispatchNext()).isTrue();
        var refused = get("owner", "/orders/" + id);
        assertThat(refused.path("state").stringValue()).isEqualTo("FAILED");
        assertThat(refused.path("failureCode").stringValue()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(error(post("owner", id, "retry", refused.path("revision").longValue(), "k"))).isEqualTo("409 ORDER_NOT_RETRYABLE");
        assertThat(StandIns.BANK).hasSize(4).allMatch(request -> request.getOrderId().equals(id));
        assertThat(StandIns.LOOKUPS).as("asked before every repeat").hasSize(4).allMatch(request -> request.getContentHash().equals(StandIns.BANK.getFirst().getContentHash()));

        var other = authorized("2");
        step("owner", other, "submit", 3);
        StandIns.bankAnswer = request -> SubmitExchangeResponse.getDefaultInstance();
        dispatch.dispatchNext();
        assertThat(get("owner", "/orders/" + other).path("state").stringValue()).as("an empty answer is not a refusal").isEqualTo("QUEUED");
    }

    @Test void anotherReplicaTakesOverAfterACrash() throws Exception {
        var id = authorized("1");
        step("owner", id, "submit", 3);
        // The process died after the claim: the order is SENDING under a lease that nobody completes.
        StandIns.bankAnswer = request -> {
            StandIns.now = StandIns.now.plusSeconds(180);
            return SubmitExchangeResponse.newBuilder().setAccepted(true).setBankOrderId("LATE").build();
        };
        dispatch.dispatchNext();
        assertThat(get("owner", "/orders/" + id).path("state").stringValue()).as("an expired lease changes nothing").isEqualTo("SENDING");
        StandIns.bankAnswer = request -> SubmitExchangeResponse.newBuilder().setAccepted(true).setBankOrderId("BANK-1").build();
        dispatch.dispatchNext();
        assertThat(get("owner", "/orders/" + id).path("bankOrderId").stringValue()).isEqualTo("BANK-1");
        assertThatThrownBy(() -> events(tls.denied).reportExchangeResult(rejected(id, "BANK-1")))
                .satisfies(failure -> assertThat(Status.fromThrowable(failure).getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThatThrownBy(() -> events(tls.connector).reportExchangeResult(rejected(id, "BANK-2"))).isInstanceOf(StatusRuntimeException.class);
        events(tls.connector).reportExchangeResult(rejected(id, "BANK-1"));
        assertThat(get("owner", "/orders/" + id).path("failureCode").stringValue()).isEqualTo("GROUND_NOT_CONFIRMED");
    }

    @Test void sellsAndConvertsAndQuotes() throws Exception {
        var sale = new HashMap<String, Object>(Map.of("dealType", "SELL", "documentNumber", "S1", "documentDate", "2026-12-23", "debitAccountId", eur, "debitCurrency", "EUR",
                "creditAccountId", uah, "creditCurrency", "UAH", "amountSide", "DEBIT", "amountMinor", 1_000_00));
        sale.putAll(Map.of("rateType", "FIXED", "fixedRate", 60.5, "settlement", "TOD", "purpose", "Продаж виручки", "groundCode", "211"));
        var id = create("owner", sale).path("id").stringValue();
        assertThat(get("owner", "/orders/" + id + "/check").path("issues").toString()).contains("FAR_FROM_OFFICIAL_RATE");
        assertThat(step("owner", id, "ready", 1).path("indication").path("creditMinor").longValue()).isEqualTo(6_050_000);
        var convert = purchase("C1");
        convert.putAll(Map.of("dealType", "CONVERT", "debitAccountId", eur, "debitCurrency", "EUR", "operationCode", "8443"));
        var converted = step("owner", create("owner", convert).path("id").stringValue(), "ready", 1);
        assertThat(converted.path("indication").path("debitMinor").longValue()).isEqualTo(857_172);

        assertThat(get("owner", "/quote?debitCurrency=UAH&creditCurrency=USD&amountSide=DEBIT&amountMinor=4125000").path("creditMinor").longValue()).isEqualTo(100_000);
        assertThat(get("owner", "/rates?currencies=USD").path("uahPerUnit").path("USD").decimalValue()).isEqualByComparingTo("41.25");
        assertThat(get("owner", "/rates").path("uahPerUnit").size()).isEqualTo(2);
        assertThat(get("owner", "/grounds?dealType=BUY").valueStream().map(ground -> ground.path("code").stringValue() + ground.path("contractRequired").booleanValue()))
                .containsExactly("010true", "050false");
        assertThat(error(send("owner", "GET", "/quote?debitCurrency=UAH&creditCurrency=GBP&amountSide=DEBIT&amountMinor=100", null, null))).isEqualTo("422 NO_OFFICIAL_RATE");
        StandIns.RATES.clear();
        assertThat(error(send("owner", "GET", "/rates", null, null))).as("no recent day at all").isEqualTo("503 RATES_UNAVAILABLE");
    }

    private String authorized(String number) throws Exception {
        var id = create("owner", purchase(number)).path("id").stringValue();
        step("owner", id, "ready", 1);
        StandIns.SIGNING.get(step("owner", id, "signing", 2).path("signing").path("requestId").stringValue()).setState("VERIFIED");
        step("owner", id, "authorize", 2);
        return id;
    }
    private Map<String, Object> purchase(String number) {
        var terms = new HashMap<String, Object>(Map.of("dealType", "BUY", "documentNumber", number, "documentDate", "2026-12-23", "debitAccountId", uah, "debitCurrency", "UAH",
                "creditAccountId", usd, "creditCurrency", "USD", "amountSide", "CREDIT", "amountMinor", 1_000_000));
        terms.putAll(Map.of("rateType", "MARKET", "settlement", "SPOT", "groundCode", "010", "contract", Map.of("number", "EXP-7", "date", "2026-10-01"),
                "documents", List.of(Map.of("type", "Інвойс", "number", "INV-1", "date", "2026-12-20", "amountMinor", 1_000_000, "currency", "USD")), "purpose", "Обладнання за контрактом EXP-7"));
        return terms;
    }
    private static ReportExchangeResultRequest executed(String id, String event, String rate, long debited, long credited) {
        return report(id, event, "BANK-" + id).setExecution(ExchangeExecution.newBuilder().setRate(rate).setDebitedMinor(debited).setCreditedMinor(credited).setCommissionMinor(100_00)
                .setCommissionCurrency("UAH").setValueDate("2026-12-28").setExecutedAt(Timestamp.newBuilder().setSeconds(NOON.getEpochSecond()))).build();
    }
    private static ReportExchangeResultRequest rejected(String id, String bankId) {
        return report(id, "rejected", bankId).setRejection(ExchangeRejection.newBuilder().setCode("GROUND_NOT_CONFIRMED")).build();
    }
    private static ReportExchangeResultRequest.Builder report(String id, String event, String bankId) {
        return ReportExchangeResultRequest.newBuilder().setEventId(event).setOrderId(id).setBankOrderId(bankId)
                .setClientId(StandIns.USERS.get("owner").client().toString());
    }
    private ExchangeBankEventServiceGrpc.ExchangeBankEventServiceBlockingStub events(TlsTestMaterial.Leaf leaf) {
        try {
            var channel = NettyChannelBuilder.forAddress("localhost", grpc.getPort()).sslContext(GrpcSslContexts.forClient().trustManager(tls.caCertificate.toFile())
                    .keyManager(leaf.certificate().toFile(), leaf.key().toFile()).build()).build();
            channels.add(channel);
            return ExchangeBankEventServiceGrpc.newBlockingStub(channel).withDeadlineAfter(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
    @org.junit.jupiter.api.AfterEach void closeChannels() { channels.forEach(ManagedChannel::shutdownNow); }

    private static StandIns.User user(String token, UUID client) {
        var user = new StandIns.User(StandIns.id(), StandIns.id(), client, StandIns.id());
        StandIns.USERS.put(token, user);
        return user;
    }
    private static String account(UUID client, String currency, String iban, long balance) {
        var id = StandIns.id().toString();
        StandIns.ACCOUNTS.put(id, AccountDetails.newBuilder().setClientId(client.toString()).setCurrencyCode(currency).setAccountNumber(iban).setCompanyName("ТОВ Приклад")
                .setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE).setBalance(balance).build());
        return id;
    }
    private JsonNode create(String token, Map<String, Object> terms) throws Exception { return ok(send(token, "POST", "/orders", UUID.randomUUID().toString(), terms), 201); }
    private JsonNode step(String token, String id, String action, long revision) throws Exception { return ok(post(token, id, action, revision, UUID.randomUUID().toString()), 200); }
    private HttpResponse<String> post(String token, String id, String action, long revision, String key) throws Exception {
        return send(token, "POST", "/orders/" + id + "/" + action, key, Map.of("expectedRevision", revision));
    }
    private JsonNode get(String token, String path) throws Exception { return ok(send(token, "GET", path, null, null), 200); }
    private HttpResponse<String> send(String token, String method, String path, String key, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/currency-exchange" + path)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        if (key != null) request.header("Idempotency-Key", key);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
    private static JsonNode ok(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json.readTree(response.body());
    }
    private static String error(HttpResponse<String> response) { return response.statusCode() + " " + json.readTree(response.body()).path("code").stringValue(); }
    private static List<String> issues(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(422);
        return json.readTree(response.body()).path("issues").valueStream()
                .map(issue -> issue.path("field").stringValue() + ":" + issue.path("code").stringValue() + ":" + issue.path("severity").stringValue()).toList();
    }
}
