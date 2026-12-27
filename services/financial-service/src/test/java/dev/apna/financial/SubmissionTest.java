package dev.apna.financial;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.security.interfaces.RSAPublicKey;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.convention.TestBean;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

import static dev.apna.financial.TwoFundFixture.ok;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.sql",
    "spring.liquibase.contexts=local-demo"
})
class SubmissionTest {
    static final Path ROOT = Path.of("../..");
    static final ObjectMapper JSON = new ObjectMapper();
    static final String PASSWORD = UUID.randomUUID().toString();
    static final RSAKey SIGNER;
    static final LiveFundService liveFund;
    static final String ADMIN;
    static final String MEMBER;
    static final String OUTSIDER;
    static final String SERVICE = UUID.randomUUID().toString();
    static final GenericContainer<?> PG = new GenericContainer<>("postgres:17")
        .withEnv("POSTGRES_PASSWORD", PASSWORD)
        .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infrastructure/postgres/init.sh")),
                                 "/docker-entrypoint-initdb.d/10-services.sh")
        .withExposedPorts(5432)
        .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2));
    static final String JOBS = UUID.randomUUID().toString();
    static final String INBOUND = UUID.randomUUID().toString();
    static volatile boolean setupIsLive;
    static volatile boolean cashFixtureActive;
    static final AtomicInteger accessStatus = new AtomicInteger(200);
    static final HttpServer fund;
    static final JsonNode seed;

    static {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        try {
            seed = JSON.readTree(ROOT.resolve("contracts/seed.json").toFile());
            liveFund = Boolean.getBoolean("b1.liveFund") ? new LiveFundService(
                ROOT.resolve("services/fund-service/target/fund-service-0.1.0-SNAPSHOT.jar"), PASSWORD, SERVICE) : null;
            SIGNER = liveFund == null ? new RSAKeyGenerator(2048).keyID("fixture").generate() : liveFund.signer;
            ADMIN = token("adminId", "apna-api");
            MEMBER = token("memberId", "apna-api");
            OUTSIDER = token("outsiderId", "apna-api");
            var examples = JSON.readTree(ROOT.resolve("contracts/internal-v1.json").toFile())
                .at("/paths/~1funds~1{fundId}~1access/get/responses/200/content/application~1json/examples");
            var active = examples.at("/member/value");
            var admin = examples.at("/admin/value");
            fund = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            fund.createContext("/internal/v1/funds/" + value("fundId") + "/access", exchange -> {
                String query = exchange.getRequestURI().getQuery();
                boolean reviewer = query.equals("actorId=" + value("adminId") + "&on=2026-12-11")
                    || query.equals("actorId=" + value("adminId") + "&on=" + value("paidOn"));
                int status = 400;
                if (("Bearer " + SERVICE).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    if (reviewer || query.equals("actorId=" + value("memberId") + "&on=2026-12-11")
                            || query.equals("actorId=" + value("memberId") + "&on=" + value("paidOn")))
                        status = accessStatus.get();
                    if (query.startsWith("actorId=" + value("outsiderId") + "&on="))
                        status = 404;
                }
                String delegated = exchange.getRequestHeaders().getFirst("X-Actor-Token");
                if (status == 200 && !(reviewer ? ADMIN : MEMBER).equals(delegated)) status = 401;
                JsonNode snapshot = reviewer ? admin : active;
                if (cashFixtureActive && OUTSIDER.equals(delegated)
                        && query.startsWith("actorId=" + value("outsiderId") + "&on=")
                        && ("Bearer " + SERVICE).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    status = accessStatus.get();
                    var vice = (ObjectNode) active.deepCopy();
                    vice.put("membershipId", CashAccessFixture.VICE).put("role", "VICE_ADMIN");
                    ((com.fasterxml.jackson.databind.node.ArrayNode) vice.get("effectiveRoster")).add(CashAccessFixture.VICE);
                    snapshot = vice;
                }
                if (cashFixtureActive && status == 200) {
                    var sameRoster = (ObjectNode) snapshot.deepCopy();
                    sameRoster.putArray("effectiveRoster").add(CashAccessFixture.MEMBER_ID)
                        .add(CashAccessFixture.ADMIN_ID).add(CashAccessFixture.VICE).add(CashAccessFixture.OFFLINE);
                    snapshot = sameRoster;
                }
                byte[] body = JSON.writeValueAsBytes(status == 200 ? snapshot : Map.of());
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            fund.createContext("/internal/v1/funds/", exchange -> {
                var headers = exchange.getRequestHeaders();
                var actor = headers.getFirst("X-Actor-Token");
                boolean isAdmin = ADMIN.equals(actor);
                String query = "actorId=" + value(isAdmin ? "adminId" : "memberId") + "&on=2026-12-11";
                int status = accessStatus.get();
                if (!("Bearer " + SERVICE).equals(headers.getFirst("Authorization"))
                        || !query.equals(exchange.getRequestURI().getQuery())
                        || !(isAdmin || MEMBER.equals(actor))) status = 404;
                var snapshot = (ObjectNode) (isAdmin ? admin : active).deepCopy();
                snapshot.put("fundStatus", setupIsLive ? "LIVE" : "SETUP");
                byte[] body = JSON.writeValueAsBytes(snapshot);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            fund.start();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String value(String name) { return seed.get(name).asText(); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry props) {
        for (String service : new String[]{"IDENTITY", "FUND", "FINANCIAL", "NOTIFICATION"}) {
            PG.withEnv(service + "_RUNTIME_PASSWORD", PASSWORD);
            PG.withEnv(service + "_MIGRATION_PASSWORD", PASSWORD);
        }
        if (liveFund != null) liveFund.connect(PG);
        PG.start();
        if (liveFund != null) liveFund.start();
        props.add("spring.datasource.url", () -> "jdbc:postgresql://" + PG.getHost() + ":" +
                  PG.getMappedPort(5432) + "/financial_db");
        props.add("spring.datasource.password", () -> PASSWORD);
        props.add("spring.liquibase.user", () -> "financial_migration");
        props.add("spring.liquibase.password", () -> PASSWORD);
        props.add("fund.url", () -> "http://127.0.0.1:" + fund.getAddress().getPort());
        props.add("financial.bootstrap-token", () -> INBOUND);
        props.add("financial.jobs-token", () -> JOBS);
        props.add("fund.token", () -> SERVICE);
    }

    @AfterAll
    static void stop() {
        fund.stop(0);
        PG.stop();
        if (liveFund != null) liveFund.close();
    }

    @TestConfiguration
    static class Fixture {
        @Bean @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-12-11T06:30:00Z"), ZoneId.of("Asia/Kolkata"));
        }

    }

    @TestBean
    RSAPublicKey identityKey;

    static RSAPublicKey identityKey() throws Exception {
        return SIGNER.toRSAPublicKey();
    }

    static String token(String actor, String audience) {
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new com.nimbusds.jose.jwk.JWKSet(SIGNER)));
        var claims = JwtClaimsSet.builder().issuer("apna-identity").subject(value(actor))
            .audience(List.of(audience)).issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(600)).build();
        return encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;
    @Autowired Submissions submissions;
    @Autowired Confirmations confirmations;
    @Autowired PaymentQueries paymentQueries;

    ResponseEntity<JsonNode> submit(String token, String key, String amount) {
        return post(token, key, Map.of("amountPaise", amount));
    }

    ResponseEntity<JsonNode> post(String token, String key, Map<String, Object> overrides) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (key != null) headers.set("Idempotency-Key", key);
        headers.set("X-Actor-Id", value("adminId"));
        var body = new HashMap<String, Object>(Map.of("amountPaise", "70000", "method", "UPI", "purpose", "DUES",
                          "upiRef", value("reference"), "paidOn", value("paidOn")));
        body.putAll(overrides);
        return http.postForEntity("/api/v1/funds/" + value("fundId") + "/payments",
                                  new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    void rejectsInvalidValuesBeforeCallingFund() {
        String key = UUID.randomUUID().toString();
        assertThat(submit(MEMBER, null, "70000").getStatusCode().value()).isEqualTo(422);
        assertThat(submit(MEMBER, "invalid", "70000").getStatusCode().value()).isEqualTo(422);
        Map<String, Object> invalid = Map.of("amountPaise", 70000, "method", "CASH", "purpose", "LOAN",
                "paidOn", "2026-12-12", "upiRef", " ", "actorId", value("adminId"));
        invalid.forEach((field, input) -> {
            var response = post(MEMBER, key, Map.of(field, input));
            assertThat(response.getStatusCode().value()).as(field).isEqualTo(422);
            assertThat(response.getBody().get("code").asText()).isEqualTo("INVALID_PAYMENT");
        });
        assertThat(submit(MEMBER, key, "9223372036854775808").getStatusCode().value()).isEqualTo(422);
        assertThat(submit(MEMBER, key, "700.00").getStatusCode().value()).isEqualTo(422);
    }

    @Test
    void t11() {
        String key = value("submitKey");
        assertThat(db.queryForObject("select current_user", String.class)).isEqualTo("financial_runtime");
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isZero();
        assertThat(submit(token("memberId", "other"), key, "70000").getStatusCode().value()).isEqualTo(401);
        assertThat(submit("unknown", key, "70000").getStatusCode().value()).isEqualTo(401);
        assertThat(submit(OUTSIDER, key, "70000").getStatusCode().value()).isEqualTo(404);
        assertThat(submit(MEMBER, key, "0").getStatusCode().value()).isEqualTo(422);
        accessStatus.set(503);
        assertThat(submit(MEMBER, key, "70000").getStatusCode().value()).isEqualTo(503);
        accessStatus.set(200);
        assertThat(db.queryForObject("select count(*) from operations", Integer.class)).isZero();

        var concurrent = CompletableFuture.supplyAsync(() -> submit(MEMBER, key, "70000"));
        var first = submit(MEMBER, key, "70000");
        assertThat(first.getStatusCode().value()).isEqualTo(201);
        var payment = first.getBody();
        UUID id = UUID.fromString(payment.get("id").asText());
        assertThat(payment.get("status").asText()).isEqualTo("SUBMITTED");
        assertThat(payment.get("amountPaise").textValue()).isEqualTo("70000");
        var parallel = concurrent.join();
        assertThat(parallel.getStatusCode().value()).isEqualTo(201);
        assertThat(parallel.getBody()).isEqualTo(payment);
        var retry = submit(MEMBER, key, "70000");
        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        assertThat(retry.getBody()).isEqualTo(payment);

        var changed = submit(MEMBER, key, "70001");
        assertThat(changed.getStatusCode().value()).isEqualTo(409);
        assertThat(changed.getBody().get("code").asText()).isEqualTo("KEY_CONFLICT");
        assertThat(changed.getBody().hasNonNull("traceId")).isTrue();
        assertThat(changed.getBody().toString()).doesNotContain(value("reference"));
        assertThat(post(MEMBER, key, Map.of("upiRef", "261210000124")).getStatusCode().value()).isEqualTo(409);
        accessStatus.set(503);
        assertThat(submit(MEMBER, key, "70000").getStatusCode().value()).isEqualTo(503);
        accessStatus.set(200);
        assertThat(submit(MEMBER, UUID.randomUUID().toString(), "70000").getStatusCode().value()).isEqualTo(409);
        assertThat(submit(OUTSIDER, key, "70000").getStatusCode().value()).isEqualTo(404);
        assertThat(db.queryForObject("select count(*) from operations", Integer.class)).isOne();
        assertThat(db.queryForObject("select id from payments", UUID.class)).isEqualTo(id);
        assertThat(db.queryForObject("select recorded_by from payments", UUID.class).toString()).isEqualTo(value("memberId"));
        assertThat(db.queryForObject("select paid_on::text from payments", String.class)).isEqualTo(value("paidOn"));
        assertThat(db.queryForObject("select membership_id::text from payments", String.class))
            .isEqualTo("00000000-0000-0000-0000-000000000012");
        assertThat(db.queryForObject("select amount from payments where status='SUBMITTED'", Long.class)).isEqualTo(70000L);
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isZero();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
        assertThat(db.queryForObject("select amount-paid_amount-waived_amount from charges", Long.class)).isEqualTo(70000L);
    }

    @org.junit.jupiter.api.BeforeEach
    void resetDisposableFixture() throws Exception {
        setupIsLive = false;
        accessStatus.set(200);
        var reset = PG.execInContainer("psql", "-U", "financial_migration", "-d", "financial_db",
            "-v", "ON_ERROR_STOP=1", "-c", """
            TRUNCATE operations, opening_batches, fund_rules, deferred_penalties CASCADE;
            DELETE FROM charges WHERE fund_id <> '00000000-0000-0000-0000-000000000001'
                OR type <> 'CONTRIBUTION';
            DELETE FROM fund_accounts WHERE fund_id <> '00000000-0000-0000-0000-000000000001';
            UPDATE fund_accounts SET cash=0, reserved=0, waiting_exits=0, residual=0, version=0;
            UPDATE charges SET paid_amount=0;
            """);
        assertThat(reset.getExitCode()).as(reset.getStderr()).isZero();
    }

    ResponseEntity<JsonNode> confirm(String actor, String fundId, String id, String key) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(actor);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/api/v1/funds/" + fundId + "/payments/" + id + "/confirm",
            new HttpEntity<>(headers), JsonNode.class);
    }

    JsonNode read(String token, String path) {
        return read(value("fundId"), token, path);
    }

    private JsonNode read(String fundId, String token, String path) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        var result = http.exchange("/api/v1/funds/" + fundId + "/" + path,
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        return result.getBody();
    }

    String pending(String amount) {
        return submit(MEMBER, value("submitKey"), amount).getBody().get("id").asText();
    }

    @Test
    void t12IndependentConfirmationAndReplay() {
        String id = pending("70000"), key = value("confirmKey"), fundId = value("fundId");
        assertThat(read(ADMIN, "payments").at("/items/0/upiRef").asText()).isEqualTo(value("reference"));
        assertThat(read(MEMBER, "ledger").get("items").size()).isZero();
        assertThat(confirm(MEMBER, fundId, id, key).getStatusCode().value()).isEqualTo(403);
        assertThat(confirm(OUTSIDER, fundId, id, key).getStatusCode().value()).isEqualTo(404);
        assertThat(confirm(ADMIN, fundId, id, value("submitKey")).getStatusCode().value()).isEqualTo(409);
        accessStatus.set(503);
        assertThat(confirm(ADMIN, fundId, id, key).getStatusCode().value()).isEqualTo(503);
        accessStatus.set(200);
        var first = confirm(ADMIN, fundId, id, key);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getBody().get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(first.getBody().get("id").asText()).isEqualTo(id);
        assertThat(first.getBody().get("amountPaise").textValue()).isEqualTo("70000");
        var retry = confirm(ADMIN, fundId, id, key);
        assertThat(retry.getStatusCode().value()).isEqualTo(200);
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        assertThat(confirm(ADMIN, UUID.randomUUID().toString(), id, key).getStatusCode().value()).isEqualTo(404);
        assertThat(confirm(ADMIN, fundId, id, UUID.randomUUID().toString()).getStatusCode().value()).isEqualTo(409);
        assertThat(db.queryForObject("select amount from payment_allocations", Long.class)).isEqualTo(70000L);
        assertThat(db.queryForObject("select confirmed_by::text from payments", String.class)).isEqualTo(value("adminId"));
        assertThat(db.queryForObject("select (confirmed_at at time zone 'Asia/Kolkata')::date::text from payments",
                String.class)).isEqualTo("2026-12-11");
        assertThat(db.queryForObject("select effective_date::text from ledger_entries", String.class)).isEqualTo(value("paidOn"));
        assertThat(read(MEMBER,"dashboard").get("duesPaise").textValue()).isEqualTo("0");
        for (String user : new String[]{MEMBER, ADMIN}) {
            JsonNode ledger = read(user, "ledger");
            assertThat(ledger.get("items").size()).isOne();
            assertThat(ledger.at("/items/0/entryType").textValue()).isEqualTo("CONTRIBUTION");
            assertThat(ledger.at("/items/0/amountPaise").textValue()).isEqualTo("70000");
            assertThat(ledger.toString()).doesNotContain(value("reference"));
            assertThat(read(user, "dashboard").get("cashPaise").textValue()).isEqualTo("70000");
        }
    }

    // Hold the account until PostgreSQL sees both HTTP requests waiting. Starting
    // futures together alone can silently exercise two sequential decisions.
    record Decision(String key, ResponseEntity<JsonNode> response) {}

    List<Decision> race(String id, String firstKey, String secondKey) throws Exception {
        String fund = value("fundId");
        return race(fund, firstKey, secondKey, key -> confirm(ADMIN, fund, id, key));
    }

    List<Decision> race(String fund, String firstKey, String secondKey,
                        java.util.function.Function<String, ResponseEntity<JsonNode>> send) throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = new ArrayList<Future<Decision>>();
            try (var lock = db.getDataSource().getConnection()) {
                lock.setAutoCommit(false);
                try (var statement = lock.prepareStatement(
                        "SELECT id FROM fund_accounts WHERE fund_id=? FOR UPDATE")) {
                    statement.setObject(1, UUID.fromString(fund));
                    try (var rows = statement.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    }
                    for (var key : List.of(firstKey, secondKey)) {
                        requests.add(workers.submit(() -> new Decision(key, send.apply(key))));
                    }
                    await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(db.queryForObject("""
                            SELECT count(*) FROM pg_stat_activity
                            WHERE datname=current_database() AND usename=current_user
                              AND wait_event_type='Lock' AND query ILIKE '%fund_accounts%for update%'
                            """, Integer.class)).isEqualTo(2));
                } finally {
                    lock.rollback();
                }
            }
            return List.of(requests.get(0).get(), requests.get(1).get());
        }
    }

    @Test
    void racingDecisionsPostOnce() throws Exception {
        String id = pending("70000"), f = value("fundId");
        var decisions = race(id, value("confirmKey"), UUID.randomUUID().toString());
        assertThat(decisions).extracting(d -> d.response().getStatusCode().value())
            .containsExactlyInAnyOrder(200, 409);
        for (var decision : decisions) {
            var result = decision.response();
            var retry = confirm(ADMIN, f, id, decision.key());
            assertThat(retry.getStatusCode()).isEqualTo(result.getStatusCode());
            if (result.getStatusCode().is2xxSuccessful()) {
                assertThat(result.getBody().path("id").asText()).isEqualTo(id);
                assertThat(retry.getBody()).isEqualTo(result.getBody());
                assertThat(db.queryForObject("""
                    SELECT o.idempotency_key::text FROM operations o
                    JOIN ledger_entries e ON e.operation_id=o.id
                    JOIN payment_allocations a ON a.ledger_entry_id=e.id
                    WHERE a.payment_id=? AND a.amount=70000 AND e.amount=a.amount
                      AND e.direction='IN' AND e.entry_type='CONTRIBUTION'
                    """, String.class, UUID.fromString(id))).isEqualTo(decision.key());
            } else {
                assertThat(result.getBody().path("code").asText()).isEqualTo("ALREADY_DECIDED");
                assertThat(retry.getBody().path("code").asText()).isEqualTo("ALREADY_DECIDED");
            }
        }
        assertThat(db.queryForObject("select count(*) from operations", Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isEqualTo(70000L);
        assertThat(db.queryForObject("select version from fund_accounts", Long.class)).isOne();
        assertThat(db.queryForObject("select amount-paid_amount-waived_amount from charges", Long.class)).isZero();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isOne();
        assertThat(db.queryForObject("select count(*) from payment_allocations", Integer.class)).isOne();
    }

    @Test
    void imbalanceRollsBackAllWritesAndLeavesKeyReusable() {
        String id = pending("71000"), key = value("confirmKey"), f = value("fundId");
        db.update("update fund_accounts set cash=1");
        var refusal = confirm(ADMIN, f, id, key);
        assertThat(refusal.getStatusCode().value()).isEqualTo(409);
        assertThat(refusal.getBody().get("code").textValue()).isEqualTo("UNBALANCED");
        assertThat(db.queryForObject("select status from payments", String.class)).isEqualTo("SUBMITTED");
        assertThat(db.queryForObject("select paid_amount from charges", Long.class)).isZero();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from payment_allocations", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from operations", Integer.class)).isOne();
        db.update("update fund_accounts set cash=0");
        assertThat(confirm(ADMIN, f, id, key).getStatusCode().value()).isEqualTo(200);
        assertThat(db.queryForObject("select amount from payment_allocations where kind='ADVANCE_IN'", Long.class))
            .isEqualTo(1000L);
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isEqualTo(71000L);
    }

    @Test
    void concurrentSameKeyAndDifferentPaymentTarget() throws Exception {
        String id = pending("10000"), f = value("fundId"), key = value("confirmKey");
        var decisions = race(id, key, key);
        var current = decisions.get(0).response();
        var parallel = decisions.get(1).response();
        assertThat(current.getStatusCode().value()).isEqualTo(200);
        assertThat(parallel.getStatusCode().value()).isEqualTo(200);
        assertThat(current.getBody()).isEqualTo(parallel.getBody());
        var next = post(MEMBER, UUID.randomUUID().toString(), Map.of("upiRef", "261210000125"));
        String second = next.getBody().get("id").asText();
        var conflict = confirm(ADMIN, f, second, key);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody().get("code").textValue()).isEqualTo("KEY_CONFLICT");
        assertThat(read(MEMBER, "dashboard").get("duesPaise").textValue()).isEqualTo("60000");
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isEqualTo(10000L);
    }

    @Test
    void adminCannotApproveOwnPaymentAndOtherMemberSeesOnlySuffix() {
        var own = submit(ADMIN, value("submitKey"), "70000").getBody().get("id").asText();
        assertThat(confirm(ADMIN, value("fundId"), own, value("confirmKey")).getStatusCode().value()).isEqualTo(403);
        assertThat(confirm(MEMBER, value("fundId"), own, value("confirmKey")).getStatusCode().value()).isEqualTo(403);
        assertThat(read(MEMBER, "payments").at("/items/0/upiRef").textValue()).isEqualTo("********0123");
        assertThat(db.queryForObject("select cash from fund_accounts", Long.class)).isZero();
    }

    JsonNode setupRequest() throws IOException {
        return JSON.readTree(ROOT.resolve("contracts/financial-bootstrap-v1.json").toFile())
            .at("/paths/~1internal~1v1~1funds~1{fundId}~1bootstrap/post/requestBody/content/application~1json/example");
    }

    ResponseEntity<JsonNode> bootstrap(UUID id, UUID key, JsonNode body, String caller, String actor) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(caller);
        headers.set("X-Actor-Token", actor);
        headers.set("Idempotency-Key", key.toString());
        return http.postForEntity("/internal/v1/funds/" + id + "/bootstrap",
            new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    void bootstrapCreatesExactlyOneDraftAndRechecksAccess() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        var request = setupRequest();
        var created = bootstrap(id, key, request, INBOUND, ADMIN);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getBody().path("cashPaise").asText()).isEqualTo("0");
        assertThat(bootstrap(id, key, request, INBOUND, ADMIN).getBody()).isEqualTo(created.getBody());
        assertThat(db.queryForList("select contribution from fund_rules where fund_id=? order by version",
            Long.class, id)).containsExactly(50000L, 70000L);
        assertThat(bootstrap(id, UUID.randomUUID(), request, INBOUND, ADMIN).getBody().path("code").asText())
            .isEqualTo("ALREADY_BOOTSTRAPPED");
        ((ObjectNode) request).put("startDate", "2026-01-02");
        assertThat(bootstrap(id, key, request, INBOUND, ADMIN).getBody().path("code").asText())
            .isEqualTo("KEY_CONFLICT");
        accessStatus.set(503);
        assertThat(bootstrap(id, key, setupRequest(), INBOUND, ADMIN).getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void bootstrapRefusesWrongIdentityInvalidRulesAndStaleRoster() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        var request = (ObjectNode) setupRequest();
        assertThat(bootstrap(id, key, request, ADMIN, ADMIN).getStatusCode().value()).isEqualTo(401);
        assertThat(bootstrap(id, key, request, INBOUND, "invalid").getStatusCode().value()).isEqualTo(401);
        assertThat(bootstrap(id, key, request, INBOUND, MEMBER).getStatusCode().value()).isEqualTo(403);
        request.put("actorId", value("memberId"));
        assertThat(bootstrap(id, key, request, INBOUND, MEMBER).getStatusCode().value()).isEqualTo(403);
        request.put("actorId", value("outsiderId"));
        assertThat(bootstrap(id, key, request, INBOUND, OUTSIDER).getStatusCode().value()).isEqualTo(404);
        request.put("actorId", value("adminId"));
        request.put("rosterVersion", 2);
        assertThat(bootstrap(id, key, request, INBOUND, ADMIN).getBody().path("code").asText())
            .isEqualTo("STALE_VERSION");
        request.put("rosterVersion", 1);
        var period = (ObjectNode) request.at("/contributionPeriods/1");
        period.put("fromMonth", "2026-01");
        assertThat(bootstrap(id, key, request, INBOUND, ADMIN).getStatusCode().value()).isEqualTo(422);
        period.put("fromMonth", "2026-07");
        period.put("monthlyContributionPaise", 70000);
        assertThat(bootstrap(id, key, request, INBOUND, ADMIN).getStatusCode().value()).isEqualTo(422);
        assertThat(db.queryForObject("select count(*) from fund_accounts where fund_id=?", Integer.class, id)).isZero();
        assertThat(bootstrap(id, key, setupRequest(), INBOUND, ADMIN).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void parallelBootstrapAndSecondFundStayIndependent() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        var request = setupRequest();
        var first = CompletableFuture.supplyAsync(() -> bootstrap(id, key, request, INBOUND, ADMIN));
        var second = bootstrap(id, key, request, INBOUND, ADMIN);
        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(first.join().getBody()).isEqualTo(second.getBody());
        var other = bootstrap(UUID.randomUUID(), key, request, INBOUND, ADMIN);
        assertThat(other.getStatusCode().value()).isEqualTo(201);
        assertThat(other.getBody().get("accountId")).isNotEqualTo(second.getBody().get("accountId"));
        assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, id)).isOne();
        assertThat(db.queryForObject("select count(*) from opening_batches where fund_id=?", Integer.class, id)).isOne();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
    }

    private ResponseEntity<JsonNode> seal(UUID id, String batch, UUID key, String actor, int version) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(actor);
        headers.set("Idempotency-Key", key.toString());
        return http.postForEntity("/api/v1/funds/" + id + "/opening-balances/" + batch + "/seal",
            new HttpEntity<>(Map.of("batchVersion", version, "rosterVersion", 1), headers), JsonNode.class);
    }

    ResponseEntity<JsonNode> verify(UUID id, String seal, String actor) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(actor);
        return http.exchange("/internal/v1/funds/" + id + "/opening-seals/" + seal,
            HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    ObjectNode opening(String batch, int version) throws IOException {
        ObjectNode entry = (ObjectNode) JSON.readTree(ROOT.resolve("contracts/financial-bootstrap-v1.json").toFile())
            .at("/paths/~1api~1v1~1funds~1{fundId}~1opening-balances/post/requestBody/content/application~1json/example");
        return entry.put("openingBatchId", batch).put("batchVersion", version);
    }

    ResponseEntity<JsonNode> openingRequest(UUID fund, String suffix, String token, UUID key, JsonNode body) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (key != null) headers.set("Idempotency-Key", key.toString());
        return http.exchange("/api/v1/funds/" + fund + "/opening-balances" + suffix,
            body == null ? HttpMethod.GET : HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> agree(UUID fund, String batch, String actor, UUID key, int version) {
        return openingRequest(fund, "/" + batch + "/confirm", actor, key,
            JSON.createObjectNode().put("batchVersion", version).put("rosterVersion", 1));
    }

    @Test
    void sealRequiresReconciliationAndCurrentConfirmationsAndPostsOneBaseline() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID(), createKey = UUID.randomUUID();
        var created = bootstrap(id, createKey, setupRequest(), INBOUND, ADMIN).getBody();
        String batch = created.get("openingBatchId").asText();
        assertThat(seal(id, batch, key, MEMBER, 1).getStatusCode().value()).isEqualTo(403);
        assertThat(seal(id, batch, key, OUTSIDER, 1).getStatusCode().value()).isEqualTo(404);
        assertThat(seal(id, batch, key, ADMIN, 1).getBody().path("code").asText())
            .isEqualTo("CONFIRMATIONS_PENDING");
        var wrong = opening(batch, 1).put("cashPaise", "399999");
        var saved = openingRequest(id, "", ADMIN, UUID.randomUUID(), wrong);
        assertThat(saved.getStatusCode().value()).as(saved.toString()).isEqualTo(200);
        assertThat(saved.getBody().get("differencePaise").asText()).isEqualTo("-1");
        assertThat(seal(id, batch, key, ADMIN, 1).getBody().path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(seal(id, batch, key, ADMIN, 2).getBody().path("code").asText()).isEqualTo("UNBALANCED");
        assertThat(agree(id, batch, MEMBER, UUID.randomUUID(), 2).getBody().path("code").asText())
            .isEqualTo("UNBALANCED");
        UUID edit = UUID.randomUUID();
        var balanced = opening(batch, 2);
        var updated = openingRequest(id, "", ADMIN, edit, balanced);
        assertThat(updated.getBody().get("batchVersion").asInt()).isEqualTo(3);
        assertThat(openingRequest(id, "", ADMIN, edit, balanced).getBody()).isEqualTo(updated.getBody());
        var mine = openingRequest(id, "/" + batch, MEMBER, null, null).getBody();
        assertThat(mine.get("member")).isEqualTo(balanced.at("/members/0"));
        assertThat(mine.has("members")).isFalse();
        UUID confirmKey = UUID.randomUUID();
        var confirmed = agree(id, batch, MEMBER, confirmKey, 3);
        assertThat(confirmed.getStatusCode().value()).isEqualTo(200);
        assertThat(agree(id, batch, MEMBER, confirmKey, 3).getBody()).isEqualTo(confirmed.getBody());
        assertThat(seal(id, batch, key, ADMIN, 3).getBody().path("code").asText())
            .isEqualTo("CONFIRMATIONS_PENDING");
        assertThat(db.queryForObject("select count(*) from opening_seals", Integer.class)).isZero();
        assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id)).isZero();
        assertThat(agree(id, batch, ADMIN, UUID.randomUUID(), 3).getStatusCode().value()).isEqualTo(200);
        var response = seal(id, batch, key, ADMIN, 3);
        assertThat(response.getStatusCode().value()).as(response.toString()).isEqualTo(200);
        var receipt = response.getBody();
        assertThat(receipt.get("openingNetPaise").asText()).isEqualTo("1000000");
        assertThat(seal(id, batch, key, ADMIN, 3).getBody()).isEqualTo(receipt);
        assertThat(seal(id, batch, UUID.randomUUID(), ADMIN, 3).getBody().path("code").asText())
            .isEqualTo("ALREADY_SEALED");
        assertThat(openingRequest(id, "", ADMIN, UUID.randomUUID(), opening(batch, 3))
            .getBody().path("code").asText()).isEqualTo("ALREADY_SEALED");
        String sealId = receipt.get("sealId").asText();
        assertThat(verify(id, sealId, INBOUND).getBody()).isEqualTo(receipt);
        assertThat(verify(id, sealId, ADMIN).getStatusCode().value()).isEqualTo(401);
        assertThat(verify(UUID.randomUUID(), sealId, INBOUND).getStatusCode().value()).isEqualTo(404);
        assertThat(bootstrap(id, createKey, setupRequest(), INBOUND, ADMIN).getBody()).isEqualTo(created);
        assertThat(db.queryForObject("""
            SELECT cash=400000 AND outstanding_principal=600000 AND opening_net=cash+outstanding_principal
                AND version=1 FROM fund_accounts WHERE fund_id=?
            """, Boolean.class, id)).isTrue();
        assertThat(db.queryForList("select amount from ledger_entries where is_opening", Long.class))
            .containsExactly(1000000L);
    }

    @Test
    void competingCreatorsAndZeroSealLeaveOneAccountAndNoMoneyMovement() throws Exception {
        UUID id = UUID.randomUUID();
        var request = setupRequest();
        var first = CompletableFuture.supplyAsync(() -> bootstrap(id, UUID.randomUUID(), request, INBOUND, ADMIN));
        var second = bootstrap(id, UUID.randomUUID(), request, INBOUND, ADMIN);
        var results = List.of(first.join(), second);
        assertThat(results).extracting(r -> r.getStatusCode().value()).containsExactlyInAnyOrder(201, 409);
        var winner = results.stream().filter(r -> r.getStatusCode().is2xxSuccessful()).findFirst().orElseThrow();
        String batch = winner.getBody().get("openingBatchId").asText();
        var zero = opening(batch, 1).put("cashPaise", "0").put("incomePaise", "0").put("expensesPaise", "0");
        for (var row : zero.get("members")) {
            ((ObjectNode) row).put("incomeSharePaise", "0").put("contributionsPaise", "0")
                .put("advancePaise", "0").put("unpaidDuesPaise", "0").putArray("loans");
        }
        assertThat(openingRequest(id, "", ADMIN, UUID.randomUUID(), zero).getStatusCode().value()).isEqualTo(200);
        for (String token : List.of(MEMBER, ADMIN))
            assertThat(agree(id, batch, token, UUID.randomUUID(), 2).getStatusCode().value()).isEqualTo(200);
        var seal = seal(id, batch, UUID.randomUUID(), ADMIN, 2);
        assertThat(seal.getStatusCode().value()).isEqualTo(200);
        assertThat(seal.getBody().get("openingNetPaise").asText()).isEqualTo("0");
        assertThat(verify(id, seal.getBody().get("sealId").asText(), INBOUND).getBody()).isEqualTo(seal.getBody());
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, id))
            .isEqualTo(5);
    }

    @Test
    void editedOpeningInvalidatesConfirmationWithoutLosingHistory() throws Exception {
        UUID fundId = UUID.randomUUID(), key = UUID.randomUUID(), consent = UUID.randomUUID();
        String batch = bootstrap(fundId, UUID.randomUUID(), setupRequest(), INBOUND, ADMIN)
            .getBody().get("openingBatchId").asText();
        var entry = opening(batch, 1);
        var created = openingRequest(fundId, "", ADMIN, key, entry);
        assertThat(created.getStatusCode().value()).as(created.toString()).isEqualTo(200);
        var original = agree(fundId, batch, MEMBER, consent, 2);
        assertThat(original.getStatusCode().value()).isEqualTo(200);
        assertThat(agree(fundId, batch, MEMBER, UUID.randomUUID(), 2).getBody().path("code").asText())
            .isEqualTo("ALREADY_CONFIRMED");
        var edited = opening(batch, 2);
        ((ObjectNode) edited.at("/members/0")).put("unpaidDuesPaise", "2001");
        assertThat(openingRequest(fundId, "", ADMIN, key, edited).getBody().path("code").asText())
            .isEqualTo("KEY_CONFLICT");
        assertThat(openingRequest(fundId, "", ADMIN, UUID.randomUUID(), edited).getStatusCode().value())
            .isEqualTo(200);
        assertThat(agree(fundId, batch, MEMBER, consent, 2).getBody()).isEqualTo(original.getBody());
        assertThat(agree(fundId, batch, MEMBER, UUID.randomUUID(), 2).getBody().path("code").asText())
            .isEqualTo("STALE_VERSION");
        var mine = openingRequest(fundId, "/" + batch, MEMBER, null, null).getBody();
        assertThat(mine.get("confirmed").booleanValue()).isFalse();
        assertThat(mine.at("/member/unpaidDuesPaise").asText()).isEqualTo("2001");
        assertThat(db.queryForObject("select count(*) from opening_revisions", Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("select count(*) from opening_confirmations", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
    }

    @Test
    void openingValidatesRosterAndDoesNotAcceptProxyConfirmation() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        String batch = bootstrap(id, UUID.randomUUID(), setupRequest(), INBOUND, ADMIN)
            .getBody().get("openingBatchId").asText();
        var entry = opening(batch, 1);
        assertThat(openingRequest(id, "", MEMBER, key, entry).getStatusCode().value()).isEqualTo(403);
        assertThat(openingRequest(id, "", OUTSIDER, key, entry).getStatusCode().value()).isEqualTo(404);
        var wrongMember = entry.deepCopy();
        ((ObjectNode) wrongMember.at("/members/0")).put("membershipId", value("memberId"));
        for (var bad : List.of(wrongMember, entry.deepCopy().put("cashPaise", 400000),
                entry.deepCopy().put("cashPaise", "9223372036854775807"),
                entry.deepCopy().put("residualPaise", "1"), entry.deepCopy().put("cutoff", "2027-01-01"))) {
            assertThat(openingRequest(id, "", ADMIN, key, bad).getStatusCode().value()).isEqualTo(422);
        }
        assertThat(db.queryForObject("select count(*) from opening_revisions", Integer.class)).isZero();
        assertThat(openingRequest(id, "", ADMIN, key, entry).getStatusCode().value()).isEqualTo(200);
        var proxy = JSON.createObjectNode().put("batchVersion", 2).put("rosterVersion", 1)
            .put("membershipId", entry.at("/members/0/membershipId").asText());
        assertThat(openingRequest(id, "/" + batch + "/confirm", ADMIN, UUID.randomUUID(), proxy)
            .getStatusCode().value()).isEqualTo(422);
        assertThat(openingRequest(id, "/" + batch, OUTSIDER, null, null).getStatusCode().value()).isEqualTo(404);
        assertThat(openingRequest(UUID.randomUUID(), "/" + batch, MEMBER, null, null)
            .getStatusCode().value()).isEqualTo(404);
        assertThat(agree(id, batch, OUTSIDER, UUID.randomUUID(), 2).getStatusCode().value()).isEqualTo(404);
        accessStatus.set(503);
        assertThat(openingRequest(id, "", ADMIN, key, entry).getStatusCode().value()).isEqualTo(503);
        assertThat(agree(id, batch, MEMBER, UUID.randomUUID(), 2).getStatusCode().value()).isEqualTo(503);
        assertThat(db.queryForObject("select count(*) from opening_confirmations", Integer.class)).isZero();
    }

    @Test
    void competingEditsAndConfirmationsHaveOneWinnerAndPreserveTheResidual() throws Exception {
        UUID id = UUID.randomUUID();
        String batch = bootstrap(id, UUID.randomUUID(), setupRequest(), INBOUND, ADMIN)
            .getBody().get("openingBatchId").asText();
        var entry = opening(batch, 1).put("residualPaise", "1").put("incomePaise", "12001")
            .put("cashPaise", "400001");
        var first = CompletableFuture.supplyAsync(() -> openingRequest(id, "", ADMIN, UUID.randomUUID(), entry));
        var second = openingRequest(id, "", ADMIN, UUID.randomUUID(), entry);
        assertThat(List.of(first.join(), second)).extracting(r -> r.getStatusCode().value())
            .containsExactlyInAnyOrder(200, 409);
        assertThat(db.queryForObject("select count(*) from opening_revisions", Integer.class)).isOne();
        var one = CompletableFuture.supplyAsync(() -> agree(id, batch, MEMBER, UUID.randomUUID(), 2));
        var two = agree(id, batch, MEMBER, UUID.randomUUID(), 2);
        assertThat(List.of(one.join(), two)).extracting(r -> r.getStatusCode().value())
            .containsExactlyInAnyOrder(200, 409);
        assertThat(db.queryForObject("select count(*) from opening_confirmations", Integer.class)).isOne();
        assertThat(agree(id, batch, ADMIN, UUID.randomUUID(), 2).getStatusCode().value()).isEqualTo(200);
        assertThat(seal(id, batch, UUID.randomUUID(), ADMIN, 2).getStatusCode().value()).isEqualTo(200);
        assertThat(db.queryForObject("""
            SELECT residual=1 AND opening_net=1000001 AND cash+outstanding_principal=opening_net
            FROM fund_accounts WHERE fund_id=?
            """, Boolean.class, id)).isTrue();
    }

    private String reviewedOpening(UUID id) throws Exception {
        String batch = bootstrap(id, UUID.randomUUID(), setupRequest(), INBOUND, ADMIN)
            .getBody().get("openingBatchId").asText();
        assertThat(openingRequest(id, "", ADMIN, UUID.randomUUID(), opening(batch, 1))
            .getStatusCode().value()).isEqualTo(200);
        for (String token : List.of(ADMIN, MEMBER))
            assertThat(agree(id, batch, token, UUID.randomUUID(), 2).getStatusCode().value()).isEqualTo(200);
        return batch;
    }

    @Test
    void goLiveRequiresMatchingSealBatchAndRoster() throws Exception {
        UUID id = UUID.randomUUID();
        String batch = reviewedOpening(id);
        var receipt = seal(id, batch, UUID.randomUUID(), ADMIN, 2).getBody();
        String sealId = receipt.get("sealId").asText();
        String path = sealId + "?openingBatchId=" + batch + "&batchVersion=2&rosterVersion=1";
        var matched = verify(id, path, INBOUND);
        assertThat(matched.getBody()).isEqualTo(receipt);
        assertThat(matched.getHeaders().getCacheControl()).contains("no-store");
        for (var stale : List.of(path.replace("Version=2", "Version=3"), path.replace("Version=1", "Version=2"),
                path.replace(batch, UUID.randomUUID().toString()))) {
            var denied = verify(id, stale, INBOUND);
            assertThat(denied.getStatusCode().value()).isEqualTo(409);
            assertThat(denied.getBody().path("code").asText()).isEqualTo("STALE_VERSION");
            assertThat(denied.getBody().has("openingNetPaise")).isFalse();
        }
        for (var invalid : List.of(sealId + "?batchVersion=2", path + "&rosterVersion=1",
                path.replace("Version=1", "Version=0"), path + "&unexpected=true"))
            assertThat(verify(id, invalid, INBOUND).getStatusCode().value()).isEqualTo(422);
        assertThat(verify(id, path, MEMBER).getStatusCode().value()).isEqualTo(401);
        assertThat(verify(UUID.randomUUID(), path, INBOUND).getStatusCode().value()).isEqualTo(404);
        assertThat(verify(id, UUID.randomUUID().toString(), INBOUND).getStatusCode().value()).isEqualTo(404);
        assertThat(verify(id, path, INBOUND).getBody()).isEqualTo(receipt);
        assertThat(db.queryForObject("select count(*) from operations", Integer.class)).isEqualTo(5);
    }

    @Test
    void sealRechecksReviewedFiguresEvenIfTheChangedTotalsStillBalance() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        String batch = reviewedOpening(id);
        db.update("update opening_batches set cash=cash+1, declared_net=declared_net+1 where fund_id=?", id);
        var refused = seal(id, batch, key, ADMIN, 2);
        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(refused.getBody().path("code").asText()).isEqualTo("UNBALANCED");
        assertThat(db.queryForObject("select count(*) from opening_seals", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from ledger_entries", Integer.class)).isZero();
        assertThat(db.queryForObject("select version from fund_accounts where fund_id=?", Long.class, id)).isZero();
        db.update("update opening_batches set cash=cash-1, declared_net=declared_net-1 where fund_id=?", id);
        assertThat(seal(id, batch, key, ADMIN, 2).getStatusCode().value()).isEqualTo(200);
    }

    private ResponseEntity<JsonNode> dashboard(UUID id) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(MEMBER);
        return http.exchange("/api/v1/funds/" + id + "/dashboard", HttpMethod.GET,
            new HttpEntity<>(headers), JsonNode.class);
    }

    @Test
    void liveActivityRequiresBothFundLiveAndTheLocalOpeningSeal() throws Exception {
        UUID id = UUID.randomUUID();
        String batch = reviewedOpening(id);
        setupIsLive = true;
        assertThat(dashboard(id).getStatusCode().value()).isEqualTo(404);
        setupIsLive = false;
        var receipt = seal(id, batch, UUID.randomUUID(), ADMIN, 2).getBody();
        assertThat(dashboard(id).getStatusCode().value()).isEqualTo(404);
        setupIsLive = true;
        assertThat(dashboard(id).getBody().path("totalPaise").asText()).isEqualTo("1000000");
        assertThat(seal(id, batch, UUID.randomUUID(), ADMIN, 2).getStatusCode().value()).isEqualTo(404);
        var headers = new HttpHeaders();
        headers.setBearerAuth(MEMBER);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var payment = http.postForEntity("/api/v1/funds/" + id + "/payments",
            new HttpEntity<>(Map.of("amountPaise", "70000", "method", "UPI", "purpose", "DUES",
                "upiRef", value("reference"), "paidOn", "2026-12-11"), headers), JsonNode.class);
        assertThat(payment.getStatusCode().value()).isEqualTo(201);
        assertThat(confirm(ADMIN, id.toString(), payment.getBody().get("id").asText(), UUID.randomUUID().toString())
            .getStatusCode().value()).isEqualTo(200);
        assertThat(dashboard(id).getBody().path("totalPaise").asText()).isEqualTo("1070000");
        assertThat(verify(id, receipt.get("sealId").asText(), INBOUND).getBody()).isEqualTo(receipt);
    }

    @Test
    void concurrentSealRequestsCreateOnlyOneBaseline() throws Exception {
        for (boolean sameKey : List.of(true, false)) {
            UUID id = UUID.randomUUID();
            String batch = reviewedOpening(id);
            String key = UUID.randomUUID().toString();
            var attempts = race(id.toString(), key, sameKey ? key : UUID.randomUUID().toString(),
                k -> seal(id, batch, UUID.fromString(k), ADMIN, 2));
            assertThat(attempts).extracting(d -> d.response().getStatusCode().value())
                .containsExactlyInAnyOrder(200, sameKey ? 200 : 409);
            if (sameKey) assertThat(attempts.getFirst().response().getBody())
                .isEqualTo(attempts.getLast().response().getBody());
            assertThat(db.queryForObject("select count(*) from opening_seals where fund_id=?", Integer.class, id))
                .isOne();
            assertThat(db.queryForList("select amount from ledger_entries where fund_id=?", Long.class, id))
                .containsExactly(1000000L);
            assertThat(db.queryForObject("select version from fund_accounts where fund_id=?", Long.class, id)).isOne();
        }
    }

    private void fixtureSql(String sql) throws Exception {
        var result = PG.execInContainer("psql", "-U", "financial_migration", "-d", "financial_db",
            "-v", "ON_ERROR_STOP=1", "-c", sql);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    @Test
    void failedOpeningJournalRollsBackSealAndKey() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        String batch = reviewedOpening(id);
        // Fail the last write in this disposable database, after the receipt and operation inserts.
        fixtureSql("ALTER TABLE ledger_entries ADD CONSTRAINT fixture_reject_opening CHECK (NOT is_opening)");
        try {
            assertThat(seal(id, batch, key, ADMIN, 2).getStatusCode().value()).isEqualTo(503);
        } finally {
            fixtureSql("ALTER TABLE ledger_entries DROP CONSTRAINT fixture_reject_opening");
        }
        assertThat(db.queryForObject("select count(*) from opening_seals", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from operations where idempotency_key=?", Integer.class, key))
            .isZero();
        assertThat(db.queryForObject("""
            select version=0 and cash=0 and outstanding_principal=0 and opening_net=0 from fund_accounts where fund_id=?
            """, Boolean.class, id)).isTrue();
        var result = seal(id, batch, key, ADMIN, 2);
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        String sealId = result.getBody().get("sealId").asText();
        assertThat(verify(id, sealId, INBOUND).getBody()).isEqualTo(result.getBody());
        db.update("update fund_accounts set opening_net=opening_net+1 where fund_id=?", id);
        assertThat(verify(id, sealId, INBOUND).getBody().path("code").asText()).isEqualTo("UNBALANCED");
    }

    private void assertHidden(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode().value()).isEqualTo(404);
        var body = response.getBody();
        assertThat(body.size()).isEqualTo(3);
        assertThat(body.path("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(body.path("message").asText()).isEqualTo("Resource not found.");
        assertThat(body.hasNonNull("traceId")).isTrue();
    }

    @Test
    void twoFundOpeningReviewAndActivationAreIndependent() throws Exception {
        try (var pair = new TwoFundFixture(this)) {
            var a = pair.a;
            var b = pair.b;
            a.prepare();
            b.prepare();
            assertThat(a.batch).isNotEqualTo(b.batch);
            // The same signed actor is Admin in A and Member in B.
            var mineA = ok(a.get(ADMIN, "opening-balances/" + a.batch));
            var mineB = ok(b.get(ADMIN, "opening-balances/" + b.batch));
            assertThat(mineA.at("/member/membershipId").asText()).endsWith("0013");
            assertThat(mineB.at("/member/membershipId").asText()).endsWith("0022");
            assertThat(mineA.path("rosterVersion").asInt()).isOne();
            assertThat(mineB.path("rosterVersion").asInt()).isEqualTo(7);
            assertHidden(b.get(ADMIN, "opening-balances/" + a.batch));
            assertHidden(a.get(OUTSIDER, "opening-balances/" + a.batch));
            assertHidden(b.agree(a.batch, ADMIN, UUID.randomUUID()));
            assertHidden(a.seal(b.batch, ADMIN, UUID.randomUUID()));
            assertThat(b.seal(b.batch, ADMIN, UUID.randomUUID()).getStatusCode().value()).isEqualTo(403);
            a.finishReview();
            a.startLive();
            a.assertBalances(false);
            assertHidden(b.get(ADMIN, "dashboard"));
            assertThat(ok(b.get(ADMIN, "opening-balances/" + b.batch)).path("confirmed").asBoolean()).isFalse();
            assertThat(db.queryForObject("select count(*) from opening_confirmations where fund_id=?",
                Integer.class, b.id)).isZero();
            assertThat(db.queryForObject("select count(*) from ledger_entries where fund_id=?",
                Integer.class, b.id)).isZero();
            b.finishReview();
            assertHidden(b.verify(a.receipt));
            assertHidden(a.verify(b.receipt));
            assertThat(ok(a.verify(a.receipt))).isEqualTo(a.receipt);
            b.startLive();
            assertHidden(a.get(OUTSIDER, "dashboard"));
            assertHidden(b.get(MEMBER, "payments"));
            assertHidden(b.get(MEMBER, "ledger"));
            b.unavailable = true;
            assertThat(b.get(ADMIN, "dashboard").getStatusCode().value()).isEqualTo(503);
            a.assertBalances(false);
            b.unavailable = false;
            b.assertBalances(false);
        }
    }

    @Test
    void twoFundPaymentKeysReferencesAndAllocationsStayScoped() throws Exception {
        try (var pair = new TwoFundFixture(this)) {
            var a = pair.a;
            var b = pair.b;
            a.activate();
            b.activate();
            var first = ok(a.submit(70000));
            var second = ok(b.submit(50000));
            String paymentA = first.get("id").asText(), paymentB = second.get("id").asText();
            assertThat(paymentA).isNotEqualTo(paymentB);
            assertThat(ok(a.submit(70000))).isEqualTo(first);
            assertThat(ok(b.submit(50000))).isEqualTo(second);
            assertThat(a.submit(50000).getBody().path("code").asText()).isEqualTo("KEY_CONFLICT");
            var viewA = ok(a.get(ADMIN, "payments")).get("items");
            var viewB = ok(b.get(ADMIN, "payments")).get("items");
            assertThat(viewA.size()).isOne();
            assertThat(viewB.size()).isOne();
            assertThat(viewA.at("/0/id").asText()).isEqualTo(paymentA);
            assertThat(viewB.at("/0/id").asText()).isEqualTo(paymentB);
            assertHidden(b.confirm(paymentA));
            assertHidden(a.confirm(paymentB));
            assertThat(confirm(ADMIN, b.id.toString(), paymentB, value("confirmKey")).getStatusCode().value())
                .isEqualTo(403);
            a.assertBalances(false);
            b.assertBalances(false);
            var confirmedA = ok(a.confirm(paymentA));
            a.assertBalances(true);
            b.assertBalances(false);
            assertThat(ok(b.get(ADMIN, "payments")).at("/items/0/status").asText()).isEqualTo("SUBMITTED");
            var confirmedB = ok(b.confirm(paymentB));
            assertThat(ok(a.confirm(paymentA))).isEqualTo(confirmedA);
            assertThat(ok(b.confirm(paymentB))).isEqualTo(confirmedB);
            assertHidden(b.confirm(paymentA));
            for (var group : List.of(a, b)) {
                group.assertBalances(true);
                assertThat(ok(group.verify(group.receipt))).isEqualTo(group.receipt);
                assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class,
                    group.id)).isEqualTo(7);
                assertThat(db.queryForList("""
                    SELECT p.id FROM payments p
                    JOIN payment_allocations x ON (x.fund_id,x.payment_id)=(p.fund_id,p.id)
                    JOIN charges c ON (c.fund_id,c.id)=(x.fund_id,x.charge_id)
                    JOIN ledger_entries l ON (l.fund_id,l.id)=(x.fund_id,x.ledger_entry_id)
                    WHERE p.fund_id=? AND p.membership_id=c.membership_id AND p.membership_id=l.membership_id
                        AND p.id=l.source_id AND p.amount=x.amount AND p.amount=c.paid_amount
                        AND p.amount=l.amount AND p.status='CONFIRMED'
                    """, UUID.class, group.id)).containsExactly(UUID.fromString(group == a ? paymentA : paymentB));
            }
        }
    }

    @Test
    void twoFundBlockedConfirmationAndRollbackDoNotBlockTheOtherFund() throws Exception {
        try (var pair = new TwoFundFixture(this);
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pair.a;
            var b = pair.b;
            a.activate();
            b.activate();
            String paymentA = ok(a.submit(70000)).get("id").asText();
            String paymentB = ok(b.submit(50000)).get("id").asText();
            // Inject a one-paisa mismatch only in A. Prove B commits before A can take its lock.
            db.update("UPDATE fund_accounts SET cash=cash+1 WHERE fund_id=?", a.id);
            Future<ResponseEntity<JsonNode>> pendingA;
            try (var lock = db.getDataSource().getConnection()) {
                lock.setAutoCommit(false);
                try (var statement = lock.prepareStatement("SELECT id FROM fund_accounts WHERE fund_id=? FOR UPDATE")) {
                    statement.setObject(1, a.id);
                    try (var row = statement.executeQuery()) {
                        assertThat(row.next()).isTrue();
                    }
                    pendingA = workers.submit(() -> a.confirm(paymentA));
                    await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(db.queryForObject("""
                            SELECT count(*) FROM pg_stat_activity
                            WHERE datname=current_database() AND usename=current_user
                                AND wait_event_type='Lock' AND query ILIKE '%fund_accounts%for update%'
                            """, Integer.class)).isOne());
                    var completedB = workers.submit(() -> b.confirm(paymentB))
                        .get(10, java.util.concurrent.TimeUnit.SECONDS);
                    assertThat(ok(completedB).get("status").asText()).isEqualTo("CONFIRMED");
                    assertThat(pendingA.isDone()).isFalse();
                    b.assertBalances(true);
                } finally {
                    lock.rollback();
                }
            }
            var refused = pendingA.get();
            assertThat(refused.getStatusCode().value()).isEqualTo(409);
            assertThat(refused.getBody().get("code").asText()).isEqualTo("UNBALANCED");
            assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, a.id))
                .isEqualTo(6);
            assertThat(db.queryForObject("select count(*) from payment_allocations where fund_id=?",
                Integer.class, a.id)).isZero();
            assertThat(ok(a.get(ADMIN, "payments")).at("/items/0/status").asText()).isEqualTo("SUBMITTED");
            db.update("UPDATE fund_accounts SET cash=cash-1 WHERE fund_id=?", a.id);
            a.assertBalances(false);
            b.assertBalances(true);
            assertThat(ok(a.confirm(paymentA)).get("status").asText()).isEqualTo("CONFIRMED");
            a.assertBalances(true);
            b.assertBalances(true);
        }
    }

    @Test
    void twoFundReviewerAuthorityAndReferenceVisibilityFollowTheSelectedFund() throws Exception {
        try (var pair = new TwoFundFixture(this)) {
            var a = pair.a;
            var b = pair.b;
            a.activate();
            b.activate();
            assertHidden(b.submitAs(MEMBER, 50000));
            var paymentA = ok(a.submit(70000)).get("id").asText();
            // B's Admin is the payer. The shared actor has no review assignment in B.
            var paymentB = ok(b.submitAs(OUTSIDER, 50000)).get("id").asText();
            assertThat(ok(a.get(ADMIN, "payments")).at("/items/0/upiRef").asText()).isEqualTo(value("reference"));
            assertThat(ok(b.get(ADMIN, "payments")).at("/items/0/upiRef").asText()).isEqualTo("********0123");
            assertThat(ok(b.get(OUTSIDER, "payments")).at("/items/0/upiRef").asText()).isEqualTo(value("reference"));
            assertThat(ok(a.confirm(paymentA)).get("status").asText()).isEqualTo("CONFIRMED");
            var denied = confirm(ADMIN, b.id.toString(), paymentB, value("confirmKey"));
            assertThat(denied.getStatusCode().value()).isEqualTo(403);
            assertThat(ok(b.get(ADMIN, "payments")).at("/items/0/status").asText()).isEqualTo("SUBMITTED");
            a.assertBalances(true);
            b.assertBalances(false);
        }
    }

    private JsonNode progress(UUID id) {
        var response = openingRequest(id, "", ADMIN, null, null);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        return ok(response);
    }

    @Test
    void setupProgressRecoversBatchAndSealWithoutWriting() throws Exception {
        UUID id = UUID.randomUUID();
        assertHidden(openingRequest(id, "", ADMIN, null, null));
        var account = ok(bootstrap(id, UUID.randomUUID(), setupRequest(), INBOUND, ADMIN));
        String batch = account.get("openingBatchId").asText();
        var draft = progress(id);
        assertThat(draft.get("status").asText()).isEqualTo("DRAFT");
        assertThat(draft.get("openingBatchId").asText()).isEqualTo(batch);
        assertThat(draft.get("sealId").isNull()).isTrue();
        assertThat(openingRequest(id, "", MEMBER, null, null).getStatusCode().value()).isEqualTo(403);
        assertHidden(openingRequest(id, "", OUTSIDER, null, null));
        ok(openingRequest(id, "", ADMIN, UUID.randomUUID(), opening(batch, 1).put("cashPaise", "399999")));
        assertThat(progress(id).get("status").asText()).isEqualTo("UNBALANCED");
        assertThat(progress(id).get("differencePaise").asText()).isEqualTo("-1");
        ok(openingRequest(id, "", ADMIN, UUID.randomUUID(), opening(batch, 2)));
        ok(agree(id, batch, MEMBER, UUID.randomUUID(), 3));
        var partial = progress(id);
        assertThat(partial.get("status").asText()).isEqualTo("CONFIRMATIONS_PENDING");
        assertThat(partial.get("confirmedCount").intValue()).isOne();
        assertThat(partial.get("requiredCount").intValue()).isEqualTo(2);
        ok(agree(id, batch, ADMIN, UUID.randomUUID(), 3));
        assertThat(progress(id).get("status").asText()).isEqualTo("READY_TO_SEAL");
        var receipt = ok(seal(id, batch, UUID.randomUUID(), ADMIN, 3));
        var sealed = progress(id);
        assertThat(sealed.get("status").asText()).isEqualTo("SEALED");
        assertThat(sealed.get("sealId")).isEqualTo(receipt.get("sealId"));
        assertThat(progress(id)).isEqualTo(sealed);
        assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, id))
            .isEqualTo(6);
        accessStatus.set(503);
        assertThat(openingRequest(id, "", ADMIN, null, null).getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void setupImportThroughVerifiedGoLiveKeepsOneFundAndOneOpening() throws Exception {
        try (var fixture = new SetupHandoffFixture()) {
            UUID id = fixture.id, key = UUID.randomUUID();
            var compact = JSON.createObjectNode().put("actorId", value("adminId")).put("rosterVersion", 1);
            assertHidden(bootstrap(UUID.randomUUID(), key, compact, INBOUND, ADMIN));
            assertThat(bootstrap(id, key, compact, INBOUND, MEMBER).getStatusCode().value()).isEqualTo(403);
            var account = ok(bootstrap(id, key, compact, INBOUND, ADMIN));
            assertThat(ok(bootstrap(id, key, compact, INBOUND, ADMIN))).isEqualTo(account);
            var expanded = compact.deepCopy();
            for (String field : List.of("startDate", "contributionPeriods", "rules"))
                expanded.set(field, fixture.setup.get(field));
            assertThat(ok(bootstrap(id, key, expanded, INBOUND, ADMIN))).isEqualTo(account);
            assertThat(db.queryForObject("select start_date from opening_batches where fund_id=?",
                LocalDate.class, id)).isEqualTo(LocalDate.parse("2026-01-15"));
            assertThat(db.queryForList("""
                SELECT contribution FROM fund_rules WHERE fund_id=? AND interest_rate_bps=100
                    AND loan_limit=1000000 AND max_loan_months=12 AND deadline_day=10
                    AND grace_days=2 AND penalty_per_day=5000 AND penalty_monthly_cap IS NULL
                ORDER BY effective_from
                """, Long.class, id)).containsExactly(50000L, 70000L);

            var draft = progress(id);
            String batch = draft.get("openingBatchId").asText();
            var entry = opening(batch, 1).put("cutoff", "2026-12-10").put("cashPaise", "400000")
                .put("incomePaise", "0").put("expensesPaise", "0");
            entry.putArray("members").addObject().put("membershipId", fixture.membership.toString())
                .put("joinedOn", "2026-12-10").put("contributionsPaise", "400000")
                .put("incomeSharePaise", "0").put("advancePaise", "0").put("unpaidDuesPaise", "0")
                .putArray("loans");
            ok(openingRequest(id, "", ADMIN, UUID.randomUUID(), entry));
            assertThat(progress(id).get("status").asText()).isEqualTo("CONFIRMATIONS_PENDING");
            ok(agree(id, batch, ADMIN, UUID.randomUUID(), 2));
            var sealed = ok(seal(id, batch, UUID.randomUUID(), ADMIN, 2));
            fixture.roster = 2;
            var stale = progress(id);
            assertThat(stale.get("status").asText()).isEqualTo("STALE_ROSTER");
            assertThat(stale.get("sealId").isNull()).isTrue();
            fixture.roster = 1;
            var recovered = progress(id);
            String path = recovered.get("sealId").asText() + "?openingBatchId=" + batch
                + "&batchVersion=" + recovered.get("batchVersion").asText() + "&rosterVersion=";
            assertThat(verify(id, path + "2", INBOUND).getStatusCode().value()).isEqualTo(409);
            var headers = new HttpHeaders();
            headers.setBearerAuth(ADMIN);
            String url = "/api/v1/funds/" + id + "/dashboard";
            assertHidden(http.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class));
            var verified = ok(verify(id, path + "1", INBOUND));
            assertThat(verified).isEqualTo(sealed);
            fixture.simulateLive(verified);
            assertHidden(openingRequest(id, "", ADMIN, null, null));
            assertHidden(bootstrap(id, key, compact, INBOUND, ADMIN));
            var dashboard = ok(http.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class));
            assertThat(dashboard.path("cashPaise").asText()).isEqualTo("400000");
            assertThat(dashboard.path("totalPaise").asText()).isEqualTo("400000");
            assertThat(db.queryForList("select amount from ledger_entries where fund_id=?", Long.class, id))
                .containsExactly(400000L);
            assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, id))
                .isEqualTo(4);
        }
    }

    @Test
    void setupRejectsInvalidHistoryAndPartialImportBeforeWriting() throws Exception {
        UUID id = UUID.randomUUID(), key = UUID.randomUUID();
        var input = (ObjectNode) setupRequest();
        var first = (ObjectNode) input.at("/contributionPeriods/0");
        first.put("monthlyContributionPaise", "0");
        assertThat(bootstrap(id, key, input, INBOUND, ADMIN).getStatusCode().value()).isEqualTo(422);
        first.put("monthlyContributionPaise", "50000");
        ((ObjectNode) input.at("/contributionPeriods/1")).put("fromMonth", "2027-01");
        assertThat(bootstrap(id, key, input, INBOUND, ADMIN).getStatusCode().value()).isEqualTo(422);
        input.remove("rules");
        assertThat(bootstrap(id, key, input, INBOUND, ADMIN).getStatusCode().value()).isEqualTo(422);
        assertThat(db.queryForObject("select count(*) from fund_accounts where fund_id=?", Integer.class, id))
            .isZero();
    }

    private ResponseEntity<JsonNode> financialDay(UUID id, String date, long roster, String token) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return http.postForEntity("/internal/v1/funds/" + id + "/daily-jobs/" + date,
            new HttpEntity<>(Map.of("rosterVersion", roster), headers), JsonNode.class);
    }

    private UUID dailyFund(boolean withLoan) throws Exception {
        return dailyFund(withLoan, null);
    }

    private UUID dailyFund(boolean withLoan, String cap) throws Exception {
        UUID id = UUID.randomUUID();
        var setup = (ObjectNode) setupRequest();
        ((ObjectNode) setup.get("rules")).put("deadlineDay", 1).put("graceDays", 0)
            .put("monthlyPenaltyCapPaise", cap);
        String batch = ok(bootstrap(id, UUID.randomUUID(), setup, INBOUND, ADMIN)).get("openingBatchId").asText();
        var entry = opening(batch, 1).put("cutoff", "2026-11-30");
        if (!withLoan) {
            entry.put("cashPaise", "1000000");
            ((ObjectNode) entry.at("/members/0")).putArray("loans");
        }
        ok(openingRequest(id, "", ADMIN, UUID.randomUUID(), entry));
        for (String token : List.of(MEMBER, ADMIN))
            ok(agree(id, batch, token, UUID.randomUUID(), 2));
        ok(seal(id, batch, UUID.randomUUID(), ADMIN, 2));
        return id;
    }

    private com.sun.net.httpserver.HttpContext dailyRoster(UUID id) {
        return fund.createContext("/internal/v1/funds/" + id + "/daily-roster", exchange -> {
            String on = exchange.getRequestURI().getQuery().substring(3);
            var roster = Map.of("fundStatus", "LIVE", "on", on, "firstFinancialDate", "2026-12-01",
                "rosterVersion", 7, "effectiveRoster", List.of(
                    "00000000-0000-0000-0000-000000000012", "00000000-0000-0000-0000-000000000013"));
            byte[] payload = JSON.writeValueAsBytes(roster);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(accessStatus.get(), payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
    }

    @Test
    void dailyJobReplaysAndPostsMonthlyInterestAndContributionsOnce() throws Exception {
        UUID id = dailyFund(true);
        var roster = dailyRoster(id);
        try {
            assertThat(financialDay(id, "2026-12-01", 7, INBOUND).getStatusCode().value()).isEqualTo(401);
            assertThat(financialDay(id, "2026-12-01", 7, ADMIN).getStatusCode().value()).isEqualTo(401);
            assertThat(financialDay(id, "2026-12-02", 7, JOBS).getBody().path("code").asText())
                .isEqualTo("PREDECESSOR_PENDING");
            assertThat(financialDay(id, "2026-12-01", 6, JOBS).getBody().path("code").asText())
                .isEqualTo("STALE_VERSION");
            accessStatus.set(503);
            assertThat(financialDay(id, "2026-12-01", 7, JOBS).getStatusCode().value()).isEqualTo(503);
            accessStatus.set(200);
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = workers.submit(() -> financialDay(id, "2026-12-01", 7, JOBS));
                var second = ok(financialDay(id, "2026-12-01", 7, JOBS));
                assertThat(ok(first.get())).isEqualTo(second);
                assertThat(second.path("contributionsCreated").asInt()).isEqualTo(2);
                assertThat(second.path("interestCreated").asInt()).isOne();
                assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS))).isEqualTo(second);
            }
            assertThat(financialDay(id, "2026-12-01", 8, JOBS).getBody().path("code").asText())
                .isEqualTo("KEY_CONFLICT");
            assertThat(db.queryForList("select amount from charges where fund_id=? order by amount", Long.class, id))
                .containsExactly(7500L, 70000L, 70000L);
            assertThat(db.queryForObject("select count(*) from job_runs where fund_id=?", Integer.class, id)).isOne();
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id))
                .isEqualTo(400000L);

            db.update("update fund_accounts set cash=cash+1 where fund_id=?", id);
            assertThat(financialDay(id, "2026-12-02", 7, JOBS).getBody().path("code").asText())
                .isEqualTo("UNBALANCED");
            assertThat(db.queryForObject("select count(*) from charges where fund_id=?", Integer.class, id))
                .isEqualTo(3);
            db.update("update fund_accounts set cash=cash-1 where fund_id=?", id);
            assertThat(ok(financialDay(id, "2026-12-02", 7, JOBS)).path("penaltiesCreated").asInt()).isEqualTo(2);
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void dailyJobRestoresDeferredDatesAfterPaymentRejection() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        try {
            ok(financialDay(id, "2026-12-01", 7, JOBS));
            // Submit through the existing Financial writer with a dated Fund snapshot.
            UUID actor = UUID.fromString(value("memberId"));
            UUID member = UUID.fromString("00000000-0000-0000-0000-000000000012");
            var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 7, java.util.Set.of(member));
            var pending = submissions.record(id, actor, snapshot, UUID.randomUUID(), 75000, "daily-fixture",
                LocalDate.parse("2026-12-02"));
            assertThat(ok(financialDay(id, "2026-12-02", 7, JOBS)).path("penaltiesCreated").asInt()).isEqualTo(2);
            var receipt = ok(financialDay(id, "2026-12-03", 7, JOBS));
            assertThat(receipt.path("penaltiesCreated").asInt()).isOne();
            assertThat(db.queryForObject("select count(*) from deferred_penalties where fund_id=?",
                Integer.class, id)).isOne();
            fixtureSql("UPDATE payments SET status='REJECTED' WHERE id='" + pending.id() + "'");
            assertThat(ok(financialDay(id, "2026-12-04", 7, JOBS)).path("penaltiesCreated").asInt()).isEqualTo(3);
            assertThat(ok(financialDay(id, "2026-12-03", 7, JOBS))).isEqualTo(receipt);
            assertThat(db.queryForList("""
                SELECT charge_date FROM charges WHERE fund_id=? AND membership_id=? AND type='PENALTY'
                ORDER BY charge_date
                """, LocalDate.class, id, member)).containsExactly(LocalDate.parse("2026-12-02"),
                    LocalDate.parse("2026-12-03"), LocalDate.parse("2026-12-04"));
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void dailyJobConvertsHeldAdvanceToContributionWithoutChangingCash() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        UUID member = UUID.fromString("00000000-0000-0000-0000-000000000012");
        var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 7, java.util.Set.of(member));
        try {
            var pending = submissions.record(id, UUID.fromString(value("memberId")), snapshot, UUID.randomUUID(),
                10000, "advance-before-cycle", LocalDate.parse("2026-11-30"));
            confirmations.confirm(id, UUID.fromString(value("adminId")), UUID.randomUUID(),
                paymentQueries.payment(id, pending.id()));
            var receipt = ok(financialDay(id, "2026-12-01", 7, JOBS));
            assertThat(receipt.path("advancesAppliedPaise").asText()).isEqualTo("10000");
            assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS))).isEqualTo(receipt);
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id))
                .isEqualTo(1010000L);
            assertThat(db.queryForObject("select paid_amount from charges where fund_id=? and membership_id=?",
                Long.class, id, member)).isEqualTo(10000L);
            assertThat(db.queryForList("""
                SELECT entry_type FROM ledger_entries WHERE fund_id=? AND source_type='DAILY_JOB' ORDER BY entry_type
                """, String.class, id)).containsExactly("ADVANCE_USED", "CONTRIBUTION");
            var second = submissions.record(id, UUID.fromString(value("memberId")), snapshot, UUID.randomUUID(),
                60000, "balance-after-advance", LocalDate.parse("2026-12-01"));
            confirmations.confirm(id, UUID.fromString(value("adminId")), UUID.randomUUID(),
                paymentQueries.payment(id, second.id()));
            assertThat(db.queryForObject("select paid_amount from charges where fund_id=? and membership_id=?",
                Long.class, id, member)).isEqualTo(70000L);
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id))
                .isEqualTo(1070000L);
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void dailyJobClipsSameMonthPenaltiesToRemainingCap() throws Exception {
        UUID id = dailyFund(false, "7500");
        var roster = dailyRoster(id);
        try {
            ok(financialDay(id, "2026-12-01", 7, JOBS));
            assertThat(ok(financialDay(id, "2026-12-02", 7, JOBS)).path("penaltiesCreated").asInt()).isEqualTo(2);
            assertThat(ok(financialDay(id, "2026-12-03", 7, JOBS)).path("penaltiesCreated").asInt()).isEqualTo(2);
            assertThat(ok(financialDay(id, "2026-12-04", 7, JOBS)).path("penaltiesCreated").asInt()).isZero();
            assertThat(db.queryForList("""
                SELECT sum(amount) FROM charges WHERE fund_id=? AND type='PENALTY' GROUP BY membership_id
                """, Long.class, id)).containsExactly(7500L, 7500L);
        } finally {
            fund.removeContext(roster);
        }
    }

    private ResponseEntity<JsonNode> catchUp(UUID id, String query, String token) {
        var headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        return http.exchange("/api/v1/funds/" + id + "/catch-up" + query, HttpMethod.GET,
            new HttpEntity<>(headers), JsonNode.class);
    }

    private final class PendingAccess implements AutoCloseable {
        final UUID memberId = UUID.randomUUID();
        final com.sun.net.httpserver.HttpContext context;
        volatile int status = 200;
        volatile String membershipStatus = "CATCH_UP_DUE";
        volatile String fundStatus = "LIVE";
        volatile boolean wrongSubject;
        volatile int calls;

        PendingAccess(UUID id, String joinedOn) throws Exception {
            this(id, joinedOn, null);
        }

        PendingAccess(UUID id, String joinedOn, LiveFundService provider) throws Exception {
            String path = "/internal/v1/funds/" + id + "/catch-up-access";
            if (provider != null) {
                provider.seedPendingMembership(id, memberId, UUID.fromString(value("memberId")), LocalDate.parse(joinedOn));
                context = fund.createContext(path, provider::forward);
                return;
            }
            context = fund.createContext(path, exchange -> {
                calls++;
                var headers = exchange.getRequestHeaders();
                var request = exchange.getRequestURI();
                boolean allowed = ("Bearer " + SERVICE).equals(headers.getFirst("Authorization"))
                    && MEMBER.equals(headers.getFirst("X-Actor-Token"))
                    && ("actorId=" + value("memberId")).equals(request.getQuery());
                int response = allowed ? status : 404;
                var body = response == 200 ? Map.of(
                    "fundId", id, "actorId", value(wrongSubject ? "outsiderId" : "memberId"), "membershipId", memberId,
                    "joinedOn", joinedOn, "status", membershipStatus, "fundStatus", fundStatus) : Map.of();
                byte[] payload = JSON.writeValueAsBytes(body);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response, payload.length);
                exchange.getResponseBody().write(payload);
                exchange.close();
            });
        }

        @Override public void close() {
            fund.removeContext(context);
        }
    }

    @Test
    void catchUpQuotesHistoryAndExtendsAcrossMonthBoundaryWithoutWriting() throws Exception {
        UUID id = dailyFund(false);
        try (var pending = new PendingAccess(id, "2026-03-15", liveFund)) {
            assertHidden(catchUp(id, "?asOf=2026-03-15", OUTSIDER));
            var march = ok(catchUp(id, "?asOf=2026-03-15", MEMBER));
            assertThat(march.path("totalPaise").asText()).isEqualTo("150000");
            assertThat(march.path("periods").size()).isOne();
            assertThat(march.at("/periods/0/subtotalPaise").asText()).isEqualTo("150000");
            var november = ok(catchUp(id, "?asOf=2026-11-30", MEMBER));
            assertThat(november.path("totalPaise").asText()).isEqualTo("650000");
            var response = catchUp(id, "?asOf=2026-12-01", MEMBER);
            var december = ok(response);
            assertThat(response.getHeaders().getCacheControl()).contains("no-store");
            assertThat(december).isEqualTo(JSON.readTree("""
                {
                  "fundId":"%s","membershipId":"%s","asOf":"2026-12-01","joinedOn":"2026-03-15",
                  "fromMonth":"2026-01","throughMonth":"2026-12","totalPaise":"720000",
                  "periods":[
                    {"fromMonth":"2026-01","throughMonth":"2026-06","months":6,
                     "monthlyContributionPaise":"50000","subtotalPaise":"300000"},
                    {"fromMonth":"2026-07","throughMonth":"2026-12","months":6,
                     "monthlyContributionPaise":"70000","subtotalPaise":"420000"}
                  ]
                }
                """.formatted(id, pending.memberId)));
            assertThat(ok(catchUp(id, "?asOf=2026-12-01", MEMBER))).isEqualTo(december);
            assertThat(db.queryForObject("select count(*) from operations where fund_id=?", Integer.class, id))
                .isEqualTo(5);
            assertThat(db.queryForObject("select count(*) from charges where fund_id=?", Integer.class, id)).isZero();
            assertThat(db.queryForObject("select count(*) from payments where fund_id=?", Integer.class, id)).isZero();
            assertThat(db.queryForObject("select count(*) from ledger_entries where fund_id=?", Integer.class, id))
                .isOne();
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id))
                .isEqualTo(1000000L);
        }
    }

    @Test
    void catchUpChecksDelegatedIdentityAndDatesBeforeQuoting() throws Exception {
        UUID id = dailyFund(false);
        try (var pending = new PendingAccess(id, "2026-03-15")) {
            String query = "?asOf=2026-12-01";
            var unauthenticated = catchUp(id, query, null);
            assertThat(unauthenticated.getStatusCode().value()).isEqualTo(401);
            assertThat(unauthenticated.getBody().path("code").asText()).isEqualTo("UNAUTHENTICATED");
            for (String invalid : List.of("", "?asOf=2026-02-30", "?asOf=2026-12-12",
                    query + "&asOf=2026-12-02", query + "&membershipId=" + pending.memberId)) {
                assertThat(catchUp(id, invalid, MEMBER).getStatusCode().value()).isEqualTo(422);
            }
            assertThat(pending.calls).isZero();
            assertHidden(catchUp(id, query, OUTSIDER));
            assertThat(catchUp(id, "?asOf=2026-03-14", MEMBER).getStatusCode().value()).isEqualTo(422);
            pending.membershipStatus = "ACTIVE";
            assertHidden(catchUp(id, query, MEMBER));
            pending.membershipStatus = "CATCH_UP_DUE";
            pending.fundStatus = "SETUP";
            assertHidden(catchUp(id, query, MEMBER));
            pending.fundStatus = "LIVE";
            pending.wrongSubject = true;
            assertThat(catchUp(id, query, MEMBER).getStatusCode().value()).isEqualTo(503);
            pending.wrongSubject = false;
            pending.status = 503;
            var unavailable = catchUp(id, query, MEMBER);
            assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
            assertThat(unavailable.getBody().has("periods")).isFalse();
        }
    }

    @Test
    void catchUpRejectsHistoryGapsAndDoesNotReadAnotherFundsRules() throws Exception {
        UUID id = dailyFund(false), other = dailyFund(false);
        fixtureSql("UPDATE fund_rules SET version=3 WHERE fund_id='" + id + "' AND version=2");
        try (var own = new PendingAccess(id, "2026-04-01");
             var foreign = new PendingAccess(other, "2026-04-01")) {
            var query = "?asOf=2026-12-01";
            var incomplete = catchUp(id, query, MEMBER);
            assertThat(incomplete.getStatusCode().value()).isEqualTo(409);
            assertThat(incomplete.getBody().path("code").asText()).isEqualTo("RULE_HISTORY_INCOMPLETE");
            assertThat(incomplete.getBody().has("totalPaise")).isFalse();
            var independent = ok(catchUp(other, query, MEMBER));
            assertThat(independent.path("totalPaise").asText()).isEqualTo("720000");
            assertThat(independent.path("membershipId").asText()).isEqualTo(foreign.memberId.toString());
            fixtureSql("DELETE FROM fund_rules WHERE fund_id='" + id + "' AND version=1");
            assertThat(catchUp(id, query, MEMBER).getBody().path("code").asText())
                .isEqualTo("RULE_HISTORY_INCOMPLETE");
        }
    }

    @Test
    void catchUpKeepsLargePaiseTotalsExactAndRequiresASealedOpening() throws Exception {
        UUID id = dailyFund(false);
        fixtureSql("UPDATE fund_rules SET contribution=9223372036854775807 WHERE fund_id='" + id + "'");
        try (var pending = new PendingAccess(id, "2026-03-01")) {
            var result = ok(catchUp(id, "?asOf=2026-12-01", MEMBER));
            assertThat(result.path("totalPaise").asText()).isEqualTo("110680464442257309684");
            assertThat(result.at("/periods/0/subtotalPaise").asText()).isEqualTo("55340232221128654842");
            fixtureSql("DELETE FROM opening_seals WHERE fund_id='" + id + "'");
            assertHidden(catchUp(id, "?asOf=2026-12-01", MEMBER));
        }
    }

    private void fundAdvance(UUID fundId, long amount) {
        UUID member = UUID.fromString("00000000-0000-0000-0000-000000000012");
        var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 7, java.util.Set.of(member));
        var pending = submissions.record(fundId, UUID.fromString(value("memberId")), snapshot, UUID.randomUUID(),
            amount, "advance-fixture", LocalDate.parse("2026-12-01"));
        confirmations.confirm(fundId, UUID.fromString(value("adminId")), UUID.randomUUID(),
            paymentQueries.payment(fundId, pending.id()));
    }

    private void advanceCharges(UUID fundId) {
        UUID member = UUID.fromString("00000000-0000-0000-0000-000000000012");
        db.update("""
            INSERT INTO charges(fund_id,membership_id,type,cycle_month,charge_date,amount)
            VALUES (?,?,'CONTRIBUTION','2026-11-01','2026-11-01',20000),
                   (?,?,'PENALTY','2026-11-01','2026-11-30',5001)
            """, fundId, member, fundId, member);
    }

    @Test
    void advanceAllocatesPenaltyInterestAndOldestContributionWithShares() throws Exception {
        UUID id = dailyFund(true), other = dailyFund(false);
        var roster = dailyRoster(id);
        try {
            fundAdvance(id, 50000);
            fundAdvance(other, 20000);
            advanceCharges(id);
            JsonNode result;
            try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = requests.submit(() -> financialDay(id, "2026-12-01", 7, JOBS));
                result = ok(financialDay(id, "2026-12-01", 7, JOBS));
                assertThat(ok(first.get())).isEqualTo(result);
            }
            assertThat(result.path("advancesAppliedPaise").asText()).isEqualTo("50000");
            assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS))).isEqualTo(result);
            assertThat(db.queryForList("""
                SELECT paid_amount FROM charges WHERE fund_id=? AND membership_id='00000000-0000-0000-0000-000000000012'
                ORDER BY type,charge_date
                """, Long.class, id)).containsExactly(20000L, 12499L, 7500L, 5001L, 5000L);
            assertThat(db.queryForList("""
                SELECT entry_type FROM ledger_entries WHERE fund_id=? AND source_type='DAILY_JOB' ORDER BY entry_type
                """, String.class, id)).containsExactly("ADVANCE_USED", "CONTRIBUTION", "INTEREST", "PENALTY");
            assertThat(db.queryForList("""
                SELECT sum(s.amount) FROM income_shares s JOIN ledger_entries l
                  ON (l.fund_id,l.id)=(s.fund_id,s.ledger_entry_id)
                WHERE s.fund_id=? GROUP BY l.entry_type ORDER BY l.entry_type
                """, Long.class, id)).containsExactly(7500L, 10000L);
            assertThat(db.queryForList("""
                SELECT l.entry_type FROM advance_applications a JOIN ledger_entries l
                  ON (l.fund_id,l.id)=(a.fund_id,a.receipt_ledger_entry_id)
                JOIN charges c ON (c.fund_id,c.id)=(a.fund_id,a.charge_id)
                WHERE a.fund_id=? AND l.entry_type=c.type AND l.effective_date=a.business_date
                ORDER BY a.amount
                """, String.class, id)).containsExactly("PENALTY", "PENALTY", "INTEREST",
                    "CONTRIBUTION", "CONTRIBUTION");
            assertThat(db.queryForObject("""
                SELECT cash=450000 AND outstanding_principal=600000 AND residual=1 FROM fund_accounts WHERE fund_id=?
                """, Boolean.class, id)).isTrue();
            assertThat(db.queryForObject("select count(*) from advance_applications where fund_id=?",
                Integer.class, other)).isZero();
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, other))
                .isEqualTo(1020000L);
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void advanceShareFailureRollsBackChargesJournalAndJobReceipt() throws Exception {
        UUID id = dailyFund(true);
        var roster = dailyRoster(id);
        try {
            fundAdvance(id, 50000);
            advanceCharges(id);
            fixtureSql("ALTER TABLE income_shares ADD CONSTRAINT fixture_fail_share CHECK (amount < 0)");
            try {
                assertThat(financialDay(id, "2026-12-01", 7, JOBS).getStatusCode().value()).isEqualTo(503);
            } finally {
                fixtureSql("ALTER TABLE income_shares DROP CONSTRAINT fixture_fail_share");
            }
            assertThat(db.queryForList("select paid_amount from charges where fund_id=?",
                Long.class, id)).containsExactly(0L, 0L);
            assertThat(db.queryForObject("select count(*) from advance_applications where fund_id=?",
                Integer.class, id)).isZero();
            assertThat(db.queryForObject("select count(*) from job_runs where fund_id=?", Integer.class, id)).isZero();
            assertThat(db.queryForObject("select count(*) from ledger_entries where fund_id=? and source_type='DAILY_JOB'",
                Integer.class, id)).isZero();
            assertThat(db.queryForObject("select cash=450000 and residual=0 from fund_accounts where fund_id=?",
                Boolean.class, id)).isTrue();
            assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS)).path("advancesAppliedPaise").asText())
                .isEqualTo("50000");
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void advanceCarriesForwardSurplusAndIgnoresFutureDatedCash() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        try {
            fundAdvance(id, 82000);
            UUID member = UUID.fromString("00000000-0000-0000-0000-000000000012");
            UUID actor = UUID.fromString(value("memberId"));
            var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 7, java.util.Set.of(member));
            var future = submissions.record(id, actor, snapshot, UUID.randomUUID(), 3000, "future-advance",
                LocalDate.parse("2026-12-03"));
            confirmations.confirm(id, UUID.fromString(value("adminId")), UUID.randomUUID(),
                paymentQueries.payment(id, future.id()));
            assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS)).path("advancesAppliedPaise").asText())
                .isEqualTo("70000");
            fixtureSql("UPDATE fund_rules SET penalty_per_day=0 WHERE fund_id='" + id + "'");
            db.update("""
                INSERT INTO charges(fund_id,membership_id,type,cycle_month,charge_date,amount)
                VALUES (?,?,'CONTRIBUTION','2026-11-01','2026-12-02',15000)
                """, id, member);
            assertThat(ok(financialDay(id, "2026-12-02", 7, JOBS)).path("advancesAppliedPaise").asText())
                .isEqualTo("12000");
            // Leave the third-day deposit available until its actual paid date.
            assertThat(ok(financialDay(id, "2026-12-03", 7, JOBS)).path("advancesAppliedPaise").asText())
                .isEqualTo("3000");
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?", Long.class, id))
                .isEqualTo(1085000L);
            assertThat(db.queryForObject("""
                SELECT sum(amount) FROM ledger_entries WHERE fund_id=? AND entry_type='ADVANCE_USED'
                """, Long.class, id)).isEqualTo(85000L);
        } finally {
            fund.removeContext(roster);
        }
    }

    @Test
    void cashRecordedByAdminPostsOnlyAfterThePayerAcknowledges() throws Exception {
        String fundId = value("fundId");
        var body = Map.of("method", "CASH", "purpose", "DUES", "amountPaise", "75000",
            "paidOn", "2026-12-11", "payerMembershipId", "00000000-0000-0000-0000-000000000012");
        var headers = new HttpHeaders();
        headers.setBearerAuth(ADMIN);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var endpoint = "/api/v1/funds/" + fundId + "/payments";
        try (var cash = new CashAccessFixture(fund)) {
            var submitted = http.postForEntity(endpoint, new HttpEntity<>(body, headers), JsonNode.class);
            assertThat(submitted.getStatusCode().value()).as(submitted.toString()).isEqualTo(201);
            assertThat(http.postForEntity(endpoint, new HttpEntity<>(body, headers), JsonNode.class).getBody())
                .isEqualTo(submitted.getBody());
            String id = submitted.getBody().get("id").asText();
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?::uuid",
                Long.class, fundId)).isZero();
            var key = UUID.randomUUID().toString();
            assertThat(confirm(ADMIN, fundId, id, key).getStatusCode().value()).isEqualTo(403);
            var decisions = race(fundId, key, UUID.randomUUID().toString(), k -> confirm(MEMBER, fundId, id, k));
            assertThat(decisions).extracting(d -> d.response().getStatusCode().value())
                .containsExactlyInAnyOrder(200, 409);
            var winner = decisions.stream().filter(d -> d.response().getStatusCode().is2xxSuccessful())
                .findFirst().orElseThrow();
            assertThat(ok(confirm(MEMBER, fundId, id, winner.key()))).isEqualTo(winner.response().getBody());
            assertThat(db.queryForObject("select cash from fund_accounts where fund_id=?::uuid",
                Long.class, fundId)).isEqualTo(75000L);
            assertThat(db.queryForList("select amount from ledger_entries where fund_id=?::uuid order by amount",
                Long.class, fundId)).containsExactly(5000L, 70000L);
        }
    }

    private static final class CashAccessFixture implements AutoCloseable {
        static final String MEMBER_ID = "00000000-0000-0000-0000-000000000012";
        static final String ADMIN_ID = "00000000-0000-0000-0000-000000000013";
        static final String VICE = "00000000-0000-0000-0000-000000000019";
        static final String OFFLINE = "00000000-0000-0000-0000-000000000014";
        private final HttpServer server;
        private final com.sun.net.httpserver.HttpContext context;
        private final boolean demo;
        boolean unavailable;

        CashAccessFixture(HttpServer server) {
            this(server, value("fundId"), List.of(MEMBER_ID, ADMIN_ID, VICE, OFFLINE));
        }

        CashAccessFixture(HttpServer server, String fundId, List<String> roster) {
            this.server = server;
            demo = value("fundId").equals(fundId);
            if (demo) cashFixtureActive = true;
            context = server.createContext("/internal/v1/funds/" + fundId + "/cash-payer", exchange -> {
                var parts = exchange.getRequestURI().getQuery().split("&");
                String actor = parts[0].substring("actorId=".length());
                String membership = parts[1].substring("membershipId=".length());
                String on = parts[2].substring("on=".length());
                var headers = exchange.getRequestHeaders();
                String token = Map.of(value("adminId"), ADMIN, value("memberId"), MEMBER,
                    value("outsiderId"), OUTSIDER).getOrDefault(actor, "");
                int status = 404;
                if (roster.contains(membership)
                        && ("Bearer " + SERVICE).equals(headers.getFirst("Authorization"))
                        && token.equals(headers.getFirst("X-Actor-Token"))) status = unavailable ? 503 : 200;
                byte[] body = JSON.writeValueAsBytes(status == 200 ? Map.of(
                    "fundId", fundId, "membershipId", membership, "on", on, "offline", OFFLINE.equals(membership),
                    "status", "ACTIVE", "fundStatus", "LIVE",
                    "effectiveRoster", roster) : Map.of());
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
        }

        @Override public void close() {
            server.removeContext(context);
            if (demo) cashFixtureActive = false;
        }
    }

    private ResponseEntity<JsonNode> recordCash(String token, String member, String key, String amount, String date) {
        return recordCash(value("fundId"), token, member, key, amount, date);
    }

    private ResponseEntity<JsonNode> recordCash(String fundId, String token, String member, String key,
                                               String amount, String date) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/api/v1/funds/" + fundId + "/payments",
            new HttpEntity<>(Map.of("method", "CASH", "purpose", "DUES", "amountPaise", amount,
                "paidOn", date, "payerMembershipId", member), headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> disputeCash(String token, String id, String key, String reason) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/api/v1/funds/" + value("fundId") + "/payments/" + id + "/dispute",
            new HttpEntity<>(Map.of("reason", reason), headers), JsonNode.class);
    }

    @Test
    void cashFallbackUsesSevenElapsedDaysAndLeavesDisputedRecordsUnposted() throws Exception {
        try (var cash = new CashAccessFixture(fund)) {
            String fundId = value("fundId"), key = UUID.randomUUID().toString();
            String id = ok(recordCash(ADMIN, CashAccessFixture.MEMBER_ID, key, "70000", "2026-12-10"))
                .get("id").asText();
            assertThat(recordCash(ADMIN, CashAccessFixture.MEMBER_ID, key, "70001", "2026-12-10")
                .getBody().path("code").asText()).isEqualTo("KEY_CONFLICT");
            fixtureSql("UPDATE payments SET created_at='2026-12-04 06:30:01+00' WHERE id='" + id + "'");
            assertThat(confirm(OUTSIDER, fundId, id, UUID.randomUUID().toString()).getStatusCode().value())
                .isEqualTo(403);
            fixtureSql("UPDATE payments SET created_at='2026-12-04 06:30:00+00' WHERE id='" + id + "'");
            var disputeKey = UUID.randomUUID().toString();
            var dispute = ok(disputeCash(MEMBER, id, disputeKey, "Receipt differs"));
            assertThat(dispute.path("status").asText()).isEqualTo("DISPUTED");
            assertThat(ok(disputeCash(MEMBER, id, disputeKey, "Receipt differs"))).isEqualTo(dispute);
            assertThat(disputeCash(MEMBER, id, disputeKey, "Another reason").getBody().path("code").asText())
                .isEqualTo("KEY_CONFLICT");
            assertThat(confirm(OUTSIDER, fundId, id, UUID.randomUUID().toString()).getBody().path("code").asText())
                .isEqualTo("ALREADY_DECIDED");
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries", Integer.class)).isZero();

            String unanswered = ok(recordCash(ADMIN, CashAccessFixture.MEMBER_ID, UUID.randomUUID().toString(),
                "70000", "2026-12-10")).get("id").asText();
            fixtureSql("UPDATE payments SET created_at='2026-12-05 06:30:00+00' WHERE id='" + unanswered + "'");
            String decision = UUID.randomUUID().toString();
            assertThat(confirm(OUTSIDER, fundId, unanswered, decision).getStatusCode().value()).isEqualTo(403);
            fixtureSql("UPDATE payments SET created_at='2026-12-04 06:30:00+00' WHERE id='" + unanswered + "'");
            assertThat(ok(confirm(OUTSIDER, fundId, unanswered, decision)).path("status").asText())
                .isEqualTo("CONFIRMED");
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isEqualTo(70000);
        }
    }

    @Test
    void cashOfflineRequiresTheOtherOfficerAndMasksForeignPayers() {
        try (var cash = new CashAccessFixture(fund)) {
            String fundId = value("fundId");
            assertThat(recordCash(MEMBER, CashAccessFixture.OFFLINE, UUID.randomUUID().toString(), "1000", "2026-12-11")
                .getStatusCode().value()).isEqualTo(403);
            assertThat(recordCash(OUTSIDER, CashAccessFixture.MEMBER_ID, UUID.randomUUID().toString(),
                "1000", "2026-12-11").getStatusCode().value()).isEqualTo(403);
            assertHidden(recordCash(ADMIN, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "1000", "2026-12-11"));
            cash.unavailable = true;
            assertThat(recordCash(ADMIN, CashAccessFixture.OFFLINE, UUID.randomUUID().toString(),
                "1000", "2026-12-11").getStatusCode().value()).isEqualTo(503);
            assertThat(db.queryForObject("SELECT count(*) FROM operations", Integer.class)).isZero();
            cash.unavailable = false;
            String viceRecord = ok(recordCash(OUTSIDER, CashAccessFixture.OFFLINE, UUID.randomUUID().toString(),
                "1000", "2026-12-11")).get("id").asText();
            String adminRecord = ok(recordCash(ADMIN, CashAccessFixture.OFFLINE, UUID.randomUUID().toString(),
                "1000", "2026-12-11")).get("id").asText();
            assertThat(confirm(OUTSIDER, fundId, viceRecord, UUID.randomUUID().toString()).getStatusCode().value())
                .isEqualTo(403);
            assertThat(confirm(ADMIN, fundId, adminRecord, UUID.randomUUID().toString()).getStatusCode().value())
                .isEqualTo(403);
            assertThat(confirm(MEMBER, fundId, viceRecord, UUID.randomUUID().toString()).getStatusCode().value())
                .isEqualTo(403);
            assertThat(ok(confirm(ADMIN, fundId, viceRecord, UUID.randomUUID().toString())).path("status").asText())
                .isEqualTo("CONFIRMED");
            assertThat(ok(confirm(OUTSIDER, fundId, adminRecord, UUID.randomUUID().toString())).path("status").asText())
                .isEqualTo("CONFIRMED");
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isEqualTo(2000);
            var masked = read(MEMBER, "payments").path("items").get(0);
            assertThat(masked.path("method").asText()).isEqualTo("CASH");
            assertThat(masked.has("upiRef")).isFalse();
            assertThat(masked.has("payerMembershipId")).isFalse();
            assertThat(read(ADMIN, "payments").path("items").get(0).path("payerMembershipId").asText())
                .isEqualTo(CashAccessFixture.OFFLINE);
        }
    }

    @Test
    void cashReceiptSharesPaidDateIncomeAndRollsBackBeforeRetry() {
        try (var cash = new CashAccessFixture(fund)) {
            String fundId = value("fundId");
            db.update("""
                INSERT INTO charges(fund_id,membership_id,type,cycle_month,charge_date,amount,loan_id)
                VALUES (?::uuid,?::uuid,'PENALTY','2026-12-01','2026-12-10',5001,NULL),
                       (?::uuid,?::uuid,'INTEREST','2026-12-01','2026-12-01',3003,gen_random_uuid()),
                       (?::uuid,?::uuid,'PENALTY','2026-12-01','2026-12-11',999,NULL)
                """, fundId, CashAccessFixture.MEMBER_ID, fundId, CashAccessFixture.MEMBER_ID,
                fundId, CashAccessFixture.MEMBER_ID);
            String id = ok(recordCash(ADMIN, CashAccessFixture.MEMBER_ID, UUID.randomUUID().toString(),
                "7200", "2026-12-10")).get("id").asText();
            String key = UUID.randomUUID().toString();
            db.update("UPDATE fund_accounts SET cash=1");
            assertThat(confirm(MEMBER, fundId, id, key).getBody().path("code").asText()).isEqualTo("UNBALANCED");
            assertThat(db.queryForObject("SELECT count(*) FROM income_shares", Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM payment_allocations", Integer.class)).isZero();
            db.update("UPDATE fund_accounts SET cash=0");
            assertThat(ok(confirm(MEMBER, fundId, id, key)).path("status").asText()).isEqualTo("CONFIRMED");
            assertThat(db.queryForList("""
                SELECT amount FROM payment_allocations WHERE payment_id=?::uuid ORDER BY amount
                """, Long.class, id)).containsExactly(2199L, 5001L);
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isEqualTo(7200);
            assertThat(db.queryForObject("SELECT residual FROM fund_accounts", Long.class)).isEqualTo(4);
            assertThat(db.queryForObject("SELECT sum(amount) FROM income_shares", Long.class)).isEqualTo(7196);
            assertThat(db.queryForList("SELECT DISTINCT effective_date FROM ledger_entries", LocalDate.class))
                .containsExactly(LocalDate.parse("2026-12-10"));
            assertThat(db.queryForObject("SELECT count(*) FROM charges WHERE paid_amount=0", Integer.class)).isEqualTo(2);
        }
    }

    private UUID penalty(String fundId, String member, long amount, long paid) {
        return db.queryForObject("""
            INSERT INTO charges(fund_id,membership_id,type,cycle_month,charge_date,amount,paid_amount)
            VALUES (?::uuid,?::uuid,'PENALTY','2026-12-01','2026-12-10',?,?) RETURNING id
            """, UUID.class, fundId, member, amount, paid);
    }

    private ResponseEntity<JsonNode> waive(String fundId, UUID charge, String token, String key, Object body) {
        var headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        if (key != null) headers.set("Idempotency-Key", key);
        return http.postForEntity("/api/v1/funds/" + fundId + "/charges/" + charge + "/waive",
            new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    void waiverPostsNoCashAndExposesTheReasonToFundMembers() {
        String fundId = value("fundId");
        UUID charge = penalty(fundId, CashAccessFixture.MEMBER_ID, 5000, 1000);
        var request = Map.of("amountPaise", "2000", "reason", "Verified hardship");
        String key = UUID.randomUUID().toString();
        var response = waive(fundId, charge, ADMIN, key, request);
        assertThat(response.getStatusCode().value()).as(response.toString()).isEqualTo(200);
        var partial = response.getBody();
        assertThat(partial.path("remainingPaise").asText()).isEqualTo("2000");
        assertThat(ok(waive(fundId, charge, ADMIN, key, request))).isEqualTo(partial);
        assertThat(waive(fundId, charge, ADMIN, key, Map.of("amountPaise", "2001", "reason", "Verified hardship"))
            .getBody().path("code").asText()).isEqualTo("KEY_CONFLICT");
        var rest = ok(waive(fundId, charge, ADMIN, UUID.randomUUID().toString(), Map.of("reason", "Final approval")));
        assertThat(rest.path("remainingPaise").asText()).isEqualTo("0");
        assertThat(rest.path("status").asText()).isEqualTo("SETTLED");
        assertThat(ok(waive(fundId, charge, ADMIN, key, request))).isEqualTo(partial);
        assertThat(db.queryForObject("SELECT count(*) FROM waivers", Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isZero();
        var item = read(MEMBER, "charges?month=2026-12").path("items").findValuesAsText("reason");
        assertThat(item).containsExactlyInAnyOrder("Verified hardship", "Final approval");
    }

    @Test
    void waiverEnforcesOfficerScopeAndMasksForeignCharges() throws Exception {
        String fundId = value("fundId");
        UUID own = penalty(fundId, CashAccessFixture.ADMIN_ID, 5000, 0);
        UUID member = penalty(fundId, CashAccessFixture.MEMBER_ID, 5000, 0);
        UUID contribution = db.queryForObject("SELECT id FROM charges WHERE type='CONTRIBUTION'", UUID.class);
        UUID foreign = penalty(dailyFund(false).toString(), CashAccessFixture.MEMBER_ID, 5000, 0);
        String key = UUID.randomUUID().toString();
        var request = Map.of("reason", "Verified hardship");
        try (var cash = new CashAccessFixture(fund)) {
            var membership = fund.createContext("/internal/v1/funds/" + fundId + "/waiver-member", exchange -> {
                String query = exchange.getRequestURI().getQuery();
                String target = query.split("&")[1].substring("membershipId=".length());
                var headers = exchange.getRequestHeaders();
                boolean authorized = ("Bearer " + SERVICE).equals(headers.getFirst("Authorization"))
                    && OUTSIDER.equals(headers.getFirst("X-Actor-Token"))
                    && query.equals("actorId=" + value("outsiderId") + "&membershipId=" + target + "&on=2026-12-11");
                int status = authorized ? accessStatus.get() : 404;
                var body = status == 200 ? Map.of("fundId", fundId, "membershipId", target, "on", "2026-12-11",
                    "role", CashAccessFixture.ADMIN_ID.equals(target) ? "ADMIN" : "MEMBER", "status", "ACTIVE",
                    "fundStatus", "LIVE", "rosterVersion", 1) : Map.of();
                byte[] payload = JSON.writeValueAsBytes(body);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, payload.length);
                exchange.getResponseBody().write(payload);
                exchange.close();
            });
            try {
                assertThat(waive(fundId, member, null, key, request).getStatusCode().value()).isEqualTo(401);
                assertThat(waive(fundId, member, MEMBER, key, request).getStatusCode().value()).isEqualTo(403);
                assertThat(waive(fundId, own, ADMIN, key, request).getStatusCode().value()).isEqualTo(403);
                assertThat(waive(fundId, member, OUTSIDER, key, request).getStatusCode().value()).isEqualTo(403);
                assertThat(waive(fundId, contribution, ADMIN, key, request).getBody().path("code").asText())
                    .isEqualTo("CHARGE_NOT_WAIVABLE");
                assertThat(waive(fundId, member, ADMIN, key, Map.of("reason", "   ")).getStatusCode().value())
                    .isEqualTo(422);
                assertThat(waive(fundId, member, ADMIN, key, Map.of("reason", "Review", "amountPaise", "5001"))
                    .getBody().path("code").asText()).isEqualTo("WAIVER_EXCEEDS_DUE");
                assertHidden(waive(fundId, foreign, ADMIN, key, request));
                assertHidden(waive(fundId, UUID.randomUUID(), ADMIN, key, request));
                assertThat(db.queryForObject("SELECT count(*) FROM waivers", Integer.class)).isZero();
                assertThat(ok(waive(fundId, own, OUTSIDER, key, request)).path("amountPaise").asText())
                    .isEqualTo("5000");
            } finally {
                fund.removeContext(membership);
            }
        }
    }

    @Test
    void concurrentWaiversSerializeAndRollBackOnReconciliationFailure() throws Exception {
        String fundId = value("fundId");
        UUID charge = penalty(fundId, CashAccessFixture.MEMBER_ID, 5000, 0);
        var request = Map.of("reason", "Review", "amountPaise", "4000");
        String key = UUID.randomUUID().toString();
        db.update("UPDATE fund_accounts SET cash=1 WHERE fund_id=?::uuid", fundId);
        assertThat(waive(fundId, charge, ADMIN, key, request).getBody().path("code").asText())
            .isEqualTo("UNBALANCED");
        assertThat(db.queryForObject("SELECT count(*) FROM waivers", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT waived_amount FROM charges WHERE id=?", Long.class, charge)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM operations", Integer.class)).isZero();
        db.update("UPDATE fund_accounts SET cash=0 WHERE fund_id=?::uuid", fundId);
        var outcomes = race(fundId, key, UUID.randomUUID().toString(), k -> waive(fundId, charge, ADMIN, k, request));
        assertThat(outcomes).extracting(x -> x.response().getStatusCode().value()).containsExactlyInAnyOrder(200, 409);
        var winner = outcomes.stream().filter(x -> x.response().getStatusCode().is2xxSuccessful())
            .findFirst().orElseThrow();
        assertThat(ok(waive(fundId, charge, ADMIN, winner.key(), request))).isEqualTo(winner.response().getBody());
        assertThat(db.queryForObject("SELECT waived_amount FROM charges WHERE id=?", Long.class, charge))
            .isEqualTo(4000L);
        assertThat(db.queryForObject("SELECT count(*) FROM waivers", Integer.class)).isOne();
    }

    @Test
    void dailyJobUsesDatedWaiversWithoutRewritingHistoricAssessments() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        setupIsLive = true;
        try {
            UUID member = UUID.fromString(CashAccessFixture.MEMBER_ID);
            UUID actor = UUID.fromString(value("memberId"));
            var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 1, java.util.Set.of(member));
            UUID charge = db.queryForObject("""
                INSERT INTO charges(fund_id,membership_id,type,cycle_month,charge_date,amount)
                VALUES (?,?,'PENALTY','2026-12-01','2026-12-02',5000) RETURNING id
                """, UUID.class, id, member);
            ok(waive(id.toString(), charge, ADMIN, UUID.randomUUID().toString(), Map.of("reason", "Review")));
            submissions.record(id, actor, snapshot, UUID.randomUUID(), 70000, "historical-waiver-fixture",
                LocalDate.parse("2026-12-02"));
            for (int day = 1; day <= 10; day++) {
                var receipt = ok(financialDay(id, "2026-12-%02d".formatted(day), 7, JOBS));
                if (day == 3) assertThat(receipt.path("penaltiesCreated").asInt()).isEqualTo(2);
            }
            submissions.record(id, actor, snapshot, UUID.randomUUID(), 110000, "current-waiver-fixture",
                LocalDate.parse("2026-12-10"));
            var current = ok(financialDay(id, "2026-12-11", 7, JOBS));
            assertThat(current.path("penaltiesCreated").asInt()).isOne();
            assertThat(db.queryForList("SELECT business_date FROM deferred_penalties WHERE fund_id=? AND membership_id=?",
                LocalDate.class, id, member)).containsExactly(LocalDate.parse("2026-12-11"));
        } finally {
            setupIsLive = false;
            fund.removeContext(roster);
        }
    }

    private ResponseEntity<JsonNode> reverse(String fundId, UUID entry, String token, String key, String reason) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.set("Idempotency-Key", key);
        String path = "/api/v1/funds/" + fundId + "/ledger/" + entry + "/reverse";
        return reason == null
            ? http.postForEntity(path + "/confirm", new HttpEntity<>(headers), JsonNode.class)
            : http.postForEntity(path, new HttpEntity<>(Map.of("reason", reason), headers), JsonNode.class);
    }

    private UUID paymentEntry(String id, String type) {
        return db.queryForObject("SELECT id FROM ledger_entries WHERE source_type='PAYMENT' AND source_id=?::uuid "
            + "AND entry_type=?", UUID.class, id, type);
    }

    @Test
    void reversalRestoresDuesAndUnusedAdvanceWithOneCorrectionPerReceipt() {
        String fundId = value("fundId");
        String payment = pending("75000");
        ok(confirm(ADMIN, fundId, payment, UUID.randomUUID().toString()));
        UUID original = paymentEntry(payment, "CONTRIBUTION");
        String key = UUID.randomUUID().toString();
        var response = reverse(fundId, original, ADMIN, key, "Duplicate cashbook record");
        assertThat(response.getStatusCode().value()).as(response.toString()).isEqualTo(200);
        assertThat(response.getBody().path("status").asText()).isEqualTo("POSTED");
        assertThat(ok(reverse(fundId, original, ADMIN, key, "Duplicate cashbook record")))
            .isEqualTo(response.getBody());
        assertThat(reverse(fundId, original, ADMIN, key, "Changed reason").getBody().path("code").asText())
            .isEqualTo("KEY_CONFLICT");
        assertThat(reverse(fundId, paymentEntry(payment, "ADVANCE_IN"), ADMIN, UUID.randomUUID().toString(),
            "Same payment").getBody().path("code").asText()).isEqualTo("ALREADY_REVERSED");
        assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isZero();
        assertThat(db.queryForObject("SELECT paid_amount FROM charges", Long.class)).isZero();
        assertThat(db.queryForObject("SELECT status FROM payments", String.class)).isEqualTo("REVERSED");
        assertThat(db.queryForObject("SELECT count(*) FROM payment_allocations", Integer.class)).isEqualTo(2);
        assertThat(db.queryForList("""
            SELECT r.amount FROM ledger_entries r JOIN ledger_entries l ON (r.fund_id,r.reverses_id)=(l.fund_id,l.id)
            WHERE r.direction='OUT' AND r.amount=l.amount AND l.direction='IN' ORDER BY r.amount
            """, Long.class)).containsExactly(5000L, 70000L);
        assertThat(read(MEMBER, "ledger").path("items").findValuesAsText("reason"))
            .containsExactly("Duplicate cashbook record", "Duplicate cashbook record");
    }

    @Test
    void reversalOfAdminPaymentNeedsIndependentViceAdmin() throws Exception {
        String fundId = value("fundId");
        try (var cash = new CashAccessFixture(fund)) {
            String payment = ok(post(ADMIN, UUID.randomUUID().toString(), Map.of("amountPaise", "12000")))
                .get("id").asText();
            ok(confirm(OUTSIDER, fundId, payment, UUID.randomUUID().toString()));
            UUID original = paymentEntry(payment, "ADVANCE_IN");
            String key = UUID.randomUUID().toString();
            assertThat(reverse(fundId, original, MEMBER, key, "Wrong receipt").getStatusCode().value()).isEqualTo(403);
            var proposed = ok(reverse(fundId, original, ADMIN, key, "Wrong receipt"));
            assertThat(proposed.path("status").asText()).isEqualTo("PENDING");
            assertThat(read(OUTSIDER, "ledger").path("items").findValuesAsText("reversalStatus"))
                .containsExactly("PENDING");
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isEqualTo(12000L);
            assertThat(reverse(fundId, original, ADMIN, UUID.randomUUID().toString(), null)
                .getStatusCode().value()).isEqualTo(403);

            var decisions = race(fundId, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                k -> reverse(fundId, original, OUTSIDER, k, null));
            assertThat(decisions).extracting(d -> d.response().getStatusCode().value())
                .containsExactlyInAnyOrder(200, 409);
            var winner = decisions.stream().filter(d -> d.response().getStatusCode().is2xxSuccessful())
                .findFirst().orElseThrow();
            assertThat(winner.response().getBody().path("status").asText()).isEqualTo("POSTED");
            assertThat(ok(reverse(fundId, original, OUTSIDER, winner.key(), null)))
                .isEqualTo(winner.response().getBody());
            assertThat(ok(reverse(fundId, original, ADMIN, key, "Wrong receipt"))).isEqualTo(proposed);
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts", Long.class)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries WHERE entry_type='REVERSAL'",
                Integer.class)).isOne();
        }
    }

    @Test
    void reversalCancelsOriginalIncomeSharesAndRollsBackOnImbalance() {
        String fundId = value("fundId");
        try (var cash = new CashAccessFixture(fund)) {
            penalty(fundId, CashAccessFixture.MEMBER_ID, 5001, 0);
            String payment = ok(recordCash(ADMIN, CashAccessFixture.MEMBER_ID, UUID.randomUUID().toString(),
                "5001", "2026-12-10")).get("id").asText();
            ok(confirm(MEMBER, fundId, payment, UUID.randomUUID().toString()));
            UUID original = paymentEntry(payment, "PENALTY");
            String key = UUID.randomUUID().toString();
            cashFixtureActive = false;
            assertThat(reverse(fundId, original, ADMIN, key, "Cash record error").getBody().path("code").asText())
                .isEqualTo("REVERSAL_REVIEW_REQUIRED");
            cashFixtureActive = true;
            db.update("UPDATE fund_accounts SET reserved=1");
            assertThat(reverse(fundId, original, ADMIN, key, "Cash record error").getBody().path("code").asText())
                .isEqualTo("INSUFFICIENT_CASH");
            db.update("UPDATE fund_accounts SET reserved=0,cash=cash+1");
            assertThat(reverse(fundId, original, ADMIN, key, "Cash record error").getBody().path("code").asText())
                .isEqualTo("UNBALANCED");
            assertThat(db.queryForObject("SELECT count(*) FROM payment_reversals", Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT sum(amount) FROM income_shares", Long.class)).isEqualTo(5000L);
            assertThat(db.queryForObject("SELECT residual FROM fund_accounts", Long.class)).isEqualTo(1L);
            db.update("UPDATE fund_accounts SET cash=cash-1");
            assertThat(ok(reverse(fundId, original, ADMIN, key, "Cash record error")).path("effectiveOn").asText())
                .isEqualTo("2026-12-11");
            assertThat(db.queryForObject("SELECT sum(amount) FROM income_shares", Long.class)).isZero();
            assertThat(db.queryForObject("SELECT residual FROM fund_accounts", Long.class)).isZero();
            assertThat(db.queryForList("SELECT effective_date FROM ledger_entries ORDER BY effective_date",
                LocalDate.class)).containsExactly(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-11"));
        }
    }

    @Test
    void reversalStopsWhenPooledAdvanceMayHaveBeenSpentAndMasksForeignTargets() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        setupIsLive = true;
        try {
            fundAdvance(id, 50000);
            UUID advance = db.queryForObject("SELECT id FROM ledger_entries WHERE fund_id=? AND entry_type='ADVANCE_IN'",
                UUID.class, id);
            ok(financialDay(id, "2026-12-01", 7, JOBS));
            assertHidden(reverse(value("fundId"), advance, ADMIN, UUID.randomUUID().toString(), "Foreign receipt"));
            assertThat(reverse(id.toString(), advance, ADMIN, UUID.randomUUID().toString(), "Wrong receipt")
                .getBody().path("code").asText()).isEqualTo("REVERSAL_REVIEW_REQUIRED");
            assertThat(db.queryForObject("SELECT count(*) FROM payment_reversals", Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts WHERE fund_id=?", Long.class, id))
                .isEqualTo(1050000L);
            assertThat(db.queryForObject("SELECT sum(amount) FROM advance_applications WHERE fund_id=?",
                Long.class, id)).isEqualTo(50000L);
        } finally {
            setupIsLive = false;
            fund.removeContext(roster);
        }
    }

    @Test
    void historicalDailyJobsKeepOriginalPaymentEffectiveAndNeverSpendCanceledAdvance() throws Exception {
        UUID id = dailyFund(false);
        var roster = dailyRoster(id);
        setupIsLive = true;
        try {
            ok(financialDay(id, "2026-12-01", 7, JOBS));
            UUID member = UUID.fromString(CashAccessFixture.MEMBER_ID);
            var snapshot = new FundAccess.Snapshot(member, "MEMBER", "ACTIVE", "LIVE", 7, java.util.Set.of(member));
            var payment = submissions.record(id, UUID.fromString(value("memberId")), snapshot, UUID.randomUUID(),
                75000, "reversal-date-fixture", LocalDate.parse("2026-12-02"));
            confirmations.confirm(id, UUID.fromString(value("adminId")), UUID.randomUUID(),
                paymentQueries.payment(id, payment.id()));
            UUID original = paymentEntry(payment.id().toString(), "CONTRIBUTION");
            ok(reverse(id.toString(), original, ADMIN, UUID.randomUUID().toString(), "Wrong receipt"));
            for (int day = 2; day <= 11; day++) {
                var run = ok(financialDay(id, "2026-12-%02d".formatted(day), 7, JOBS));
                assertThat(run.path("advancesAppliedPaise").asText()).isEqualTo("0");
                assertThat(run.path("penaltiesCreated").asInt()).isEqualTo(day == 2 || day == 11 ? 2 : 1);
            }
            assertThat(db.queryForList("""
                SELECT charge_date FROM charges WHERE fund_id=? AND membership_id=? AND type='PENALTY'
                ORDER BY charge_date
                """, LocalDate.class, id, member)).containsExactly(LocalDate.parse("2026-12-02"),
                    LocalDate.parse("2026-12-11"));
            assertThat(db.queryForObject("SELECT cash FROM fund_accounts WHERE fund_id=?", Long.class, id))
                .isEqualTo(1000000L);
        } finally {
            setupIsLive = false;
            fund.removeContext(roster);
        }
    }

    @Test
    void financialLifecycleReconcilesDailyDuesWaiverCashAndReversal() throws Exception {
        UUID id = dailyFund(false, "10000");
        String fundId = id.toString();
        String member = CashAccessFixture.MEMBER_ID;
        String date = "2026-12-11";
        var roster = dailyRoster(id);
        setupIsLive = true;
        try (var cash = new CashAccessFixture(fund, fundId, List.of(member, CashAccessFixture.ADMIN_ID))) {
            var otherDashboard = read(MEMBER, "dashboard");
            var otherLedger = read(MEMBER, "ledger");
            var monthly = ok(financialDay(id, "2026-12-01", 7, JOBS));
            assertThat(monthly.path("contributionsCreated").asInt()).isEqualTo(2);
            assertThat(ok(financialDay(id, "2026-12-01", 7, JOBS))).isEqualTo(monthly);
            for (String day : List.of("2026-12-02", "2026-12-03")) {
                var daily = ok(financialDay(id, day, 7, JOBS));
                assertThat(daily.path("penaltiesCreated").asInt()).isEqualTo(2);
                assertThat(ok(financialDay(id, day, 7, JOBS))).isEqualTo(daily);
            }
            assertDashboard(fundId, "1000000", "80000");
            UUID charge = db.queryForObject("""
                SELECT id FROM charges WHERE fund_id=? AND membership_id=?::uuid
                AND type='PENALTY' AND charge_date='2026-12-02'
                """, UUID.class, id, member);

            String waiverKey = UUID.randomUUID().toString();
            var waiver = Map.of("reason", "Verified hardship", "amountPaise", "2000");
            assertHidden(waive(value("fundId"), charge, ADMIN, waiverKey, waiver));
            var waived = ok(waive(fundId, charge, ADMIN, waiverKey, waiver));
            assertThat(waived.path("remainingPaise").asText()).isEqualTo("3000");
            assertThat(ok(waive(fundId, charge, ADMIN, waiverKey, waiver))).isEqualTo(waived);
            assertDashboard(fundId, "1000000", "78000");
            var ledgerBeforeCash = read(fundId, MEMBER, "ledger").path("items");

            String cashKey = UUID.randomUUID().toString();
            var pending = ok(recordCash(fundId, ADMIN, member, cashKey, "83000", date));
            String payment = pending.path("id").asText();
            assertThat(pending.path("status").asText()).isEqualTo("SUBMITTED");
            assertThat(ok(recordCash(fundId, ADMIN, member, cashKey, "83000", date))).isEqualTo(pending);
            assertDashboard(fundId, "1000000", "78000");
            assertThat(read(fundId, MEMBER, "ledger").path("items")).isEqualTo(ledgerBeforeCash);

            String confirmKey = UUID.randomUUID().toString();
            assertHidden(confirm(MEMBER, value("fundId"), payment, confirmKey));
            assertThat(confirm(ADMIN, fundId, payment, confirmKey).getStatusCode().value()).isEqualTo(403);
            var confirmed = ok(confirm(MEMBER, fundId, payment, confirmKey));
            assertThat(confirmed.path("id").asText()).isEqualTo(payment);
            assertThat(confirmed.path("status").asText()).isEqualTo("CONFIRMED");
            assertThat(ok(confirm(MEMBER, fundId, payment, confirmKey))).isEqualTo(confirmed);
            assertDashboard(fundId, "1083000", "0");
            var ledgerAfterCash = read(fundId, MEMBER, "ledger").path("items");
            assertThat(ledgerAfterCash.size()).isEqualTo(ledgerBeforeCash.size() + 3);
            assertThat(db.queryForList("SELECT amount FROM income_shares WHERE fund_id=? ORDER BY amount",
                Long.class, id)).containsExactly(4000L, 4000L);

            UUID contribution = paymentEntry(payment, "CONTRIBUTION");
            UUID penalty = paymentEntry(payment, "PENALTY");
            UUID advance = paymentEntry(payment, "ADVANCE_IN");
            String reversalKey = UUID.randomUUID().toString();
            String reason = "Duplicate cash receipt";
            assertHidden(reverse(value("fundId"), contribution, ADMIN, reversalKey, reason));
            var reversed = ok(reverse(fundId, contribution, ADMIN, reversalKey, reason));
            assertThat(reversed.path("paymentId").asText()).isEqualTo(payment);
            assertThat(reversed.path("status").asText()).isEqualTo("POSTED");
            assertThat(reversed.path("amountPaise").asText()).isEqualTo("83000");
            assertThat(ok(reverse(fundId, contribution, ADMIN, reversalKey, reason))).isEqualTo(reversed);
            assertDashboard(fundId, "1000000", "78000");
            var ledgerAfterReversal = read(fundId, MEMBER, "ledger").path("items");
            assertThat(ledgerAfterReversal.size()).isEqualTo(ledgerAfterCash.size() + 3);
            assertThat(ledgerAfterReversal.findValuesAsText("reversesId"))
                .containsExactlyInAnyOrder(contribution.toString(), penalty.toString(), advance.toString());
            assertThat(db.queryForList("""
                SELECT r.amount FROM ledger_entries r JOIN ledger_entries l
                    ON (r.fund_id,r.reverses_id)=(l.fund_id,l.id)
                WHERE r.fund_id=? AND r.direction='OUT' AND l.direction='IN' AND r.amount=l.amount
                ORDER BY r.amount
                """, Long.class, id)).containsExactly(5000L, 8000L, 70000L);
            assertThat(db.queryForList("SELECT amount FROM income_shares WHERE fund_id=? ORDER BY amount",
                Long.class, id)).containsExactly(-4000L, -4000L, 4000L, 4000L);
            assertThat(db.queryForObject("SELECT status FROM payments WHERE fund_id=? AND id=?::uuid",
                String.class, id, payment)).isEqualTo("REVERSED");
            assertThat(read(MEMBER, "dashboard")).isEqualTo(otherDashboard);
            assertThat(read(MEMBER, "ledger")).isEqualTo(otherLedger);
        } finally {
            setupIsLive = false;
            fund.removeContext(roster);
        }
    }

    private void assertDashboard(String fundId, String cash, String due) {
        var dashboard = read(fundId, MEMBER, "dashboard");
        assertThat(dashboard.path("cashPaise").asText()).isEqualTo(cash);
        assertThat(dashboard.path("totalPaise").asText()).isEqualTo(cash);
        assertThat(dashboard.path("duesPaise").asText()).isEqualTo(due);
    }
}
