package dev.apna.fund;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
class OpeningBootstrap {
    record Receipt(UUID fundId, UUID accountId, UUID openingBatchId, int batchVersion,
                   String cashPaise, String outstandingPrincipalPaise) {
        boolean validFor(UUID fund) {
            return fund.equals(fundId) && accountId != null && openingBatchId != null && batchVersion == 1
                    && "0".equals(cashPaise) && "0".equals(outstandingPrincipalPaise);
        }
    }

    static class Failure extends RuntimeException {
        final int status;
        Failure(int status) { this.status = status; }
    }

    private final JdbcClient db;
    private final RestClient client;

    OpeningBootstrap(JdbcClient db, SslBundles bundles, @Value("${FINANCIAL_URL:}") String url,
                     @Value("${FINANCIAL_BOOTSTRAP_TOKEN:}") String token) {
        this.db = db;
        if (url.isBlank() || token.isBlank()) {
            client = null;
            return;
        }
        if (!url.startsWith("https://")) throw new IllegalArgumentException("Financial requires TLS");
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .sslContext(bundles.getBundle("financial").createSslContext())
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(10000);
        client = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + token).build();
    }

    record Member(UUID membershipId, long rosterVersion) {}
    record Target(UUID sealId, UUID openingBatchId, long batchVersion, long rosterVersion) {}
    record Verified(UUID fundId, UUID sealId, UUID openingBatchId, long batchVersion, long rosterVersion,
                    LocalDate cutoff) {}
    record Live(UUID fundId, String status) {}

    private static final String AUTHORIZED = """
                FROM setup_requests s JOIN memberships m ON m.fund_id = s.fund_id AND m.user_id = s.actor_id
                WHERE s.fund_id = f.id AND s.actor_id = :actor AND m.role = 'ADMIN' AND m.status = 'ACTIVE'
                  AND m.active_from <= :today AND (m.ended_on IS NULL OR m.ended_on > :today)
                """;

    private record State(String status, long roster, UUID key, Target target) {}

    private State state(UUID fund, UUID actor, LocalDate today) {
        return db.sql("""
                SELECT status, roster_version, activation_key, opening_seal, opening_batch, opening_version, opening_roster
                FROM funds f WHERE id = :fund AND EXISTS (SELECT 1
                """ + AUTHORIZED + ")").param("actor", actor).param("today", today).param("fund", fund)
                .query((r, i) -> new State(r.getString(1), r.getLong(2), r.getObject(3, UUID.class),
                        new Target(r.getObject(4, UUID.class), r.getObject(5, UUID.class), r.getLong(6), r.getLong(7))))
                .optional().orElseThrow(FundController.Missing::new);
    }

    Live activate(UUID fund, UUID actor, UUID key, Target target, java.time.Clock clock) {
        State before = state(fund, actor, LocalDate.now(clock));
        if (target.sealId == null || target.openingBatchId == null || target.batchVersion < 2 || target.rosterVersion < 1)
            throw new Failure(422);
        if ("SETUP".equals(before.status)) {
            if (target.rosterVersion != before.roster) throw new Failure(409);
            var cutoff = verify(fund, target);
            var today = LocalDate.now(clock);
            // Recheck authorization and roster in the same write. No locks held during REST.
            db.sql("""
                    UPDATE funds f SET status = 'LIVE', activation_key = :key, opening_seal = :seal,
                        first_financial_date = :first, next_financial_date = :first,
                        opening_batch = :batch, opening_version = :version, opening_roster = :roster
                    WHERE id = :fund AND status = 'SETUP' AND roster_version = :roster AND EXISTS (SELECT 1
                    """ + AUTHORIZED + ")").param("actor", actor).param("today", today)
                    .param("first", DailyCalendar.first(today, cutoff))
                    .param("fund", fund).param("key", key).param("seal", target.sealId)
                    .param("batch", target.openingBatchId).param("version", target.batchVersion)
                    .param("roster", target.rosterVersion).update();
        }
        State after = state(fund, actor, LocalDate.now(clock));
        if (!"LIVE".equals(after.status) || !key.equals(after.key) || !target.equals(after.target))
            throw new Failure(409);
        return new Live(fund, "LIVE");
    }

    private LocalDate verify(UUID fund, Target target) {
        if (client == null) throw new Failure(503);
        try {
            var receipt = client.get().uri("/internal/v1/funds/{fund}/opening-seals/{seal}"
                    + "?openingBatchId={batch}&batchVersion={version}&rosterVersion={roster}",
                    fund, target.sealId, target.openingBatchId, target.batchVersion, target.rosterVersion)
                    .retrieve().toEntity(Verified.class);
            var verified = receipt.getBody();
            if (receipt.getStatusCode().value() != 200 || verified == null || verified.cutoff == null
                    || !fund.equals(verified.fundId) || !target.equals(new Target(verified.sealId,
                    verified.openingBatchId, verified.batchVersion, verified.rosterVersion))) throw new Failure(503);
            return verified.cutoff;
        } catch (RestClientResponseException ex) {
            throw new Failure(switch (ex.getStatusCode().value()) {
                case 404, 409, 422 -> 409;
                default -> 503;
            });
        } catch (RestClientException ex) {
            throw new Failure(503);
        }
    }

    Member member(UUID fund, UUID actor, LocalDate today) {
        return db.sql("""
                SELECT m.id AS membership_id, f.roster_version FROM funds f
                JOIN setup_requests s ON s.fund_id = f.id
                JOIN memberships m ON m.fund_id = f.id AND m.user_id = s.actor_id
                WHERE f.id = :fund AND s.actor_id = :actor AND f.status = 'SETUP'
                  AND m.role = 'ADMIN' AND m.status = 'ACTIVE'
                  AND m.active_from <= :today AND (m.ended_on IS NULL OR m.ended_on > :today)
                """).param("fund", fund).param("actor", actor).param("today", today)
                .query(Member.class).optional().orElseThrow(FundController.Missing::new);
    }

    Receipt prepare(UUID fund, UUID actor, String jwt, LocalDate today) {
        long version = member(fund, actor, today).rosterVersion;
        if (client == null) throw new Failure(503);

        // Commit before Financial calls back to Fund. Concurrent submissions share the winning key.
        db.sql("INSERT INTO opening_requests(fund_id, actor_id, roster_version) VALUES (?, ?, ?) ON CONFLICT (fund_id) DO NOTHING")
                .params(fund, actor, version).update();
        UUID key = db.sql("SELECT request_key FROM opening_requests WHERE fund_id = ? AND actor_id = ? AND roster_version = ?")
                .params(fund, actor, version).query(UUID.class).optional().orElseThrow(() -> new Failure(409));
        try {
            var result = client.post().uri("/internal/v1/funds/{id}/bootstrap", fund)
                    .header("X-Actor-Token", jwt).header("Idempotency-Key", key.toString())
                    .body(Map.of("actorId", actor, "rosterVersion", version))
                    .retrieve().toEntity(Receipt.class);
            Receipt receipt = result.getBody();
            if (result.getStatusCode().value() != 201 || receipt == null || !receipt.validFor(fund))
                throw new Failure(503);
            return receipt;
        } catch (RestClientResponseException e) {
            throw new Failure(switch (e.getStatusCode().value()) {
                case 404 -> 404;
                case 409 -> 409;
                case 422 -> 422;
                default -> 503;
            });
        } catch (RestClientException e) {
            throw new Failure(503);
        }
    }
}
