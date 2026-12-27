package dev.apna.fund;

import java.net.http.HttpClient;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "fund.calendar.enabled", havingValue = "true")
class DailyCalendar {
    private static final Logger log = LoggerFactory.getLogger(DailyCalendar.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final Clock clock;
    private final JdbcClient db;
    private final RestClient financial;

    DailyCalendar(Clock clock, JdbcClient db, SslBundles bundles, @Value("${FINANCIAL_URL}") String url,
                  @Value("${FINANCIAL_JOBS_TOKEN}") String token,
                  @Value("${FINANCIAL_BOOTSTRAP_TOKEN:}") String bootstrap,
                  @Value("${FUND_SERVICE_TOKEN}") String service) {
        if (!url.startsWith("https://") || token.isBlank() || token.equals(bootstrap) || token.equals(service))
            throw new IllegalArgumentException("Calendar requires TLS and a distinct scheduler credential");
        this.clock = clock;
        this.db = db;
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .sslContext(bundles.getBundle("financial").createSslContext())
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(10000);
        financial = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + token).build();
    }

    static LocalDate first(LocalDate live, LocalDate cutoff) {
        return live.isAfter(cutoff) ? live : cutoff.plusDays(1);
    }

    static LocalDate through(Instant instant) {
        var now = instant.atZone(IST);
        var day = now.toLocalDate();
        return day.getDayOfMonth() == 1 && now.toLocalTime().isBefore(LocalTime.of(0, 5))
                ? day.minusDays(1) : day;
    }

    record Receipt(UUID fundId, LocalDate businessDate, UUID runId, long rosterVersion) {
        boolean matches(UUID id, LocalDate date, long version) {
            return id.equals(fundId) && date.equals(businessDate) && runId != null && version == rosterVersion;
        }
    }
    private record Due(UUID id, LocalDate date) {}
    private record Failure(String code) {}

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Kolkata")
    void tick() {
        var last = through(clock.instant());
        var funds = db.sql("""
                SELECT id, next_financial_date FROM funds
                WHERE status = 'LIVE' AND next_financial_date <= :last ORDER BY next_financial_date, id
                """).param("last", last)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class))).list();
        for (var due : funds) {
            var date = due.date();
            try {
                // Bound catch-up per fund so one long outage cannot monopolize a tick.
                for (int i = 0; i < 31 && !date.isAfter(last); i++, date = date.plusDays(1)) {
                    if (!dispatch(due.id(), date)) break;
                }
            } catch (RuntimeException failure) {
                log.warn("Daily job deferred for fund {} on {} ({})", due.id(), date, failure.getClass().getSimpleName());
            }
        }
    }

    // Each SQL statement commits independently. Never hold a Fund lock during the Financial callback.
    private boolean dispatch(UUID fund, LocalDate day) {
        var pending = db.sql("""
                UPDATE funds SET dispatch_version = COALESCE(dispatch_version, roster_version)
                WHERE id = :fund AND status = 'LIVE' AND next_financial_date = :day
                RETURNING dispatch_version
                """).param("fund", fund).param("day", day).query(Long.class).optional();
        if (pending.isEmpty()) return false;
        long version = pending.get();
        try {
            var response = financial.post().uri("/internal/v1/funds/{fund}/daily-jobs/{day}", fund, day)
                    .body(Map.of("rosterVersion", version)).retrieve().toEntity(Receipt.class);
            if (response.getStatusCode().value() != 200 || response.getBody() == null
                    || !response.getBody().matches(fund, day, version)) throw new IllegalStateException("Invalid receipt");
        } catch (HttpClientErrorException.Conflict conflict) {
            var error = conflict.getResponseBodyAs(Failure.class);
            // Only an explicitly uncommitted stale run may acquire a new fingerprint.
            if (error != null && "STALE_VERSION".equals(error.code())) {
                db.sql("""
                        UPDATE funds SET dispatch_version = NULL WHERE id = :fund AND next_financial_date = :day
                        AND dispatch_version = :version AND roster_version <> :version
                        """).param("fund", fund).param("day", day).param("version", version).update();
            }
            throw conflict;
        }
        return db.sql("""
                UPDATE funds SET next_financial_date = next_financial_date + 1, dispatch_version = NULL
                WHERE id = :fund AND status = 'LIVE' AND next_financial_date = :day AND dispatch_version = :version
                """).param("fund", fund).param("day", day).param("version", version).update() == 1;
    }
}
