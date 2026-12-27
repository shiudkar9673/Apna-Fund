package dev.apna.fund;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.bind.annotation.*;

@RestController
class FundController {
    private final OpeningBootstrap opening;
    private final Invitations invitations;
    private final FundSetup setup;
    record Access(UUID membershipId, String role, String status, String fundStatus,
                  long rosterVersion, List<UUID> effectiveRoster) {}
    record ErrorBody(String code, String message, UUID traceId) {}
    static class Denied extends RuntimeException {}
    static class Missing extends RuntimeException {}

    private final JdbcClient db;
    private final Clock clock;
    private final JwtDecoder decoder;
    private final byte[] serviceBearer;

    FundController(JdbcClient db, Clock clock, JwtDecoder decoder, FundSetup setup, Invitations invitations, OpeningBootstrap opening,
                   @Value("${FUND_SERVICE_TOKEN}") String token) {
        if (token.isBlank()) throw new IllegalArgumentException("Missing Financial service credential");
        this.opening = opening;
        this.invitations = invitations;
        this.setup = setup;
        this.db = db;
        this.clock = clock;
        this.decoder = decoder;
        this.serviceBearer = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }

    private UUID actor(String token) {
        if (token.isBlank()) throw new Denied();
        String subject = decoder.decode(token).getSubject();
        if (subject == null) throw new Denied();
        return UUID.fromString(subject);
    }

    @GetMapping("/api/v1/funds")
    Map<String, List<FundSetup.Summary>> list(
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestParam(defaultValue = "false") boolean includeSetup) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return Map.of("items", setup.list(actor(auth.substring(7)), includeSetup));
    }

    @PostMapping("/api/v1/funds")
    @ResponseStatus(HttpStatus.CREATED)
    FundSetup.Summary create(@RequestHeader(value = "Authorization", defaultValue = "") String auth,
                             @RequestHeader("Idempotency-Key") UUID key,
                             @RequestBody com.fasterxml.jackson.databind.JsonNode body) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return setup.create(actor(auth.substring(7)), key, body);
    }

    @PostMapping("/api/v1/funds/{fundId}/members/offline")
    @ResponseStatus(HttpStatus.CREATED)
    Invitations.Added addOffline(@RequestHeader(value = "Authorization", defaultValue = "") String auth,
                                 @PathVariable UUID fundId, @RequestHeader("Idempotency-Key") UUID key,
                                 @RequestBody Invitations.OfflineInput input) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return invitations.add(actor(auth.substring(7)), fundId, key, input);
    }

    @GetMapping("/api/v1/funds/{fundId}/members/offline")
    Map<String, List<Invitations.Member>> offline(
            @RequestHeader(value = "Authorization", defaultValue = "") String auth, @PathVariable UUID fundId) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return Map.of("items", invitations.offline(actor(auth.substring(7)), fundId));
    }

    @ExceptionHandler(Invitations.InvalidName.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    ErrorBody invalidName() {
        return new ErrorBody("INVALID_NAME", "Check the member name.", UUID.randomUUID());
    }

    @PostMapping("/api/v1/funds/{fundId}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    Invitations.Receipt invite(@RequestHeader(value = "Authorization", defaultValue = "") String auth,
                               @PathVariable UUID fundId, @RequestHeader("Idempotency-Key") UUID key,
                               @RequestBody Invitations.Issue input) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return invitations.issue(actor(auth.substring(7)), fundId, key, input);
    }

    @PostMapping("/api/v1/invitations/{code}/accept")
    Invitations.Joined accept(@RequestHeader(value = "Authorization", defaultValue = "") String auth,
                              @PathVariable UUID code, @RequestHeader("Idempotency-Key") UUID key) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        var jwt = decoder.decode(auth.substring(7));
        String emailHash = jwt.getClaimAsString("inviteEmailHash");
        if (jwt.getSubject() == null || emailHash == null || !emailHash.matches("[a-f0-9]{64}")) throw new Denied();
        UUID actor = UUID.fromString(jwt.getSubject());
        invitations.countAttempt(actor);
        return invitations.accept(actor, emailHash, code, key);
    }

    @ExceptionHandler(Invitations.Invalid.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    ErrorBody invalidInvitation() {
        return new ErrorBody("INVALID_INVITATION", "Check the invitation details.", UUID.randomUUID());
    }

    @ExceptionHandler(Invitations.Forbidden.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    ErrorBody forbidden() {
        return new ErrorBody("FORBIDDEN", "Admin required.", UUID.randomUUID());
    }

    @ExceptionHandler(Invitations.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    ErrorBody duplicate() {
        return new ErrorBody("INVITATION_CONFLICT", "Check your funds before retrying.", UUID.randomUUID());
    }

    @ExceptionHandler(Invitations.Limited.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    ErrorBody limited() {
        return new ErrorBody("RATE_LIMITED", "Try again in a minute.", UUID.randomUUID());
    }

    @ExceptionHandler(SetupInput.Invalid.class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    ErrorBody invalidSetup() {
        return new ErrorBody("INVALID_SETUP", "Check the fund details and rules.", UUID.randomUUID());
    }

    @ExceptionHandler(FundSetup.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    ErrorBody conflict() {
        return new ErrorBody("KEY_CONFLICT", "Setup request already used.", UUID.randomUUID());
    }

    @PostMapping("/api/v1/funds/{fundId}/prepare-opening")
    @ResponseStatus(HttpStatus.CREATED)
    OpeningBootstrap.Receipt prepare(@PathVariable UUID fundId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestBody Map<String, Object> body) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        String jwt = auth.substring(7);
        UUID user = actor(jwt);
        if (!body.isEmpty()) throw new OpeningBootstrap.Failure(422);
        return opening.prepare(fundId, user, jwt, LocalDate.now(clock));
    }

    @GetMapping("/api/v1/funds/{fundId}/opening-member")
    OpeningBootstrap.Member openingMember(@PathVariable UUID fundId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return opening.member(fundId, actor(auth.substring(7)), LocalDate.now(clock));
    }

    @PostMapping("/api/v1/funds/{fundId}/go-live")
    OpeningBootstrap.Live activate(@PathVariable UUID fundId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody OpeningBootstrap.Target target) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        return opening.activate(fundId, actor(auth.substring(7)), key, target, clock);
    }

    @ExceptionHandler(OpeningBootstrap.Failure.class)
    org.springframework.http.ResponseEntity<ErrorBody> openingFailed(OpeningBootstrap.Failure error) {
        return org.springframework.http.ResponseEntity.status(error.status)
                .body(new ErrorBody("OPENING_UNAVAILABLE", "Check opening progress.", UUID.randomUUID()));
    }

    record UpiRecipient(UUID fundId, String upiId, String payeeName, boolean demo) {}

    @GetMapping("/api/v1/funds/{fundId}/upi-recipient")
    org.springframework.http.ResponseEntity<UpiRecipient> upiRecipient(@PathVariable UUID fundId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        UUID user = actor(auth.substring(7));
        var destination = db.sql("""
                SELECT d.upi_id, d.payee_name, d.demo
                FROM funds f JOIN memberships m ON m.fund_id = f.id
                LEFT JOIN upi_recipients d ON d.fund_id = f.id AND EXISTS (
                    SELECT 1 FROM memberships a WHERE a.id = d.admin_membership AND a.fund_id = f.id
                    AND a.role = 'ADMIN' AND a.status = 'ACTIVE' AND a.active_from <= :today
                    AND (a.ended_on IS NULL OR a.ended_on > :today))
                WHERE f.id = :fund AND f.status = 'LIVE' AND m.user_id = :user AND m.status = 'ACTIVE'
                  AND m.active_from <= :today AND (m.ended_on IS NULL OR m.ended_on > :today)
                """).param("fund", fundId).param("user", user).param("today", LocalDate.now(clock))
                .query((rs, n) -> new UpiRecipient(fundId, rs.getString(1), rs.getString(2), rs.getBoolean(3)))
                .optional().orElseThrow(Missing::new);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(destination);
    }

    record DailyRoster(String fundStatus, LocalDate firstFinancialDate, LocalDate on,
                       long rosterVersion, List<UUID> effectiveRoster) {}

    @GetMapping("/internal/v1/funds/{fundId}/daily-roster")
    org.springframework.http.ResponseEntity<DailyRoster> dailyRoster(@PathVariable UUID fundId,
            @RequestParam LocalDate on, @RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (!MessageDigest.isEqual(serviceBearer, auth.getBytes(StandardCharsets.UTF_8))) throw new Denied();
        if (on.isAfter(LocalDate.now(clock))) throw new Missing();
        var snapshot = db.sql("""
                SELECT first_financial_date, roster_version, ARRAY(
                    SELECT m.id FROM memberships m WHERE m.fund_id = f.id AND m.status = 'ACTIVE'
                    AND m.active_from <= :day AND (m.ended_on IS NULL OR m.ended_on > :day) ORDER BY m.id
                ) AS roster
                FROM funds f WHERE f.id = :fund AND f.status = 'LIVE' AND first_financial_date <= :day
                """).param("fund", fundId).param("day", on)
                .query((rs, n) -> new DailyRoster("LIVE", rs.getObject(1, LocalDate.class), on,
                        rs.getLong(2), List.of((UUID[]) rs.getArray(3).getArray())))
                .optional().orElseThrow(Missing::new);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(snapshot);
    }

    record WaiverMember(UUID fundId, UUID membershipId, LocalDate on, String role, String status,
                        String fundStatus, long rosterVersion) {}

    @GetMapping("/internal/v1/funds/{fundId}/waiver-member")
    org.springframework.http.ResponseEntity<WaiverMember> waiverMember(@PathVariable UUID fundId,
            @RequestParam UUID actorId, @RequestParam UUID membershipId, @RequestParam LocalDate on,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestHeader(value = "X-Actor-Token", defaultValue = "") String delegated) {
        verifyDelegation(actorId, auth, delegated);
        var member = db.sql("""
                SELECT m.role, f.roster_version FROM funds f
                JOIN memberships a ON a.fund_id = f.id
                JOIN memberships m ON m.fund_id = f.id AND m.id <> a.id
                WHERE f.id = :fund AND f.status = 'LIVE' AND a.user_id = :actor AND a.role = 'VICE_ADMIN'
                  AND m.id = :target AND a.status = 'ACTIVE' AND m.status = 'ACTIVE'
                  AND a.active_from <= LEAST(:day, :today) AND m.active_from <= LEAST(:day, :today)
                  AND (a.ended_on IS NULL OR a.ended_on > GREATEST(:day, :today))
                  AND (m.ended_on IS NULL OR m.ended_on > GREATEST(:day, :today))
                """).param("fund", fundId).param("actor", actorId).param("target", membershipId)
                .param("day", on).param("today", LocalDate.now(clock))
                .query((rs, n) -> new WaiverMember(fundId, membershipId, on, rs.getString("role"),
                        "ACTIVE", "LIVE", rs.getLong("roster_version"))).optional().orElseThrow(Missing::new);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(member);
    }

    record CashMember(UUID id, String role, boolean offline, String displayName) {}
    record CashMembers(UUID self, List<CashMember> items) {}
    record CashPayer(UUID fundId, UUID membershipId, LocalDate on, String fundStatus, String status,
                     boolean offline, List<UUID> effectiveRoster) {}

    private static final String CASH_ACCESS = """
            FROM funds f
            JOIN memberships a ON a.fund_id = f.id
            JOIN memberships p ON p.fund_id = f.id
            LEFT JOIN invitations i ON i.id = p.link_invitation AND i.fund_id = f.id
            WHERE f.id = :fund AND f.status = 'LIVE' AND a.user_id = :actor
              AND a.status = 'ACTIVE' AND a.active_from <= :today AND (a.ended_on IS NULL OR a.ended_on > :today)
              AND (a.role IN ('ADMIN', 'VICE_ADMIN') OR a.id = p.id)
              AND p.status = 'ACTIVE' AND p.active_from <= :day AND (p.ended_on IS NULL OR p.ended_on > :day)
            """;

    @GetMapping("/api/v1/funds/{fundId}/cash-members")
    org.springframework.http.ResponseEntity<CashMembers> cashMembers(@PathVariable UUID fundId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (!auth.startsWith("Bearer ")) throw new Denied();
        UUID user = actor(auth.substring(7));
        LocalDate today = LocalDate.now(clock);
        record Row(UUID self, CashMember member) {}
        var rows = db.sql("""
                SELECT a.id AS self, p.id, p.role, p.user_id IS NULL AS offline, p.display_name
                """ + CASH_ACCESS + " ORDER BY p.display_name, p.id")
                .param("fund", fundId).param("actor", user).param("today", today).param("day", today)
                .query((rs, n) -> new Row(rs.getObject("self", UUID.class),
                        new CashMember(rs.getObject("id", UUID.class), rs.getString("role"),
                                rs.getBoolean("offline"), rs.getString("display_name")))).list();
        if (rows.isEmpty()) throw new Missing();
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(new CashMembers(rows.getFirst().self(), rows.stream().map(Row::member).toList()));
    }

    @GetMapping("/internal/v1/funds/{fundId}/cash-payer")
    org.springframework.http.ResponseEntity<CashPayer> cashPayer(@PathVariable UUID fundId,
            @RequestParam UUID actorId, @RequestParam UUID membershipId, @RequestParam LocalDate on,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestHeader(value = "X-Actor-Token", defaultValue = "") String delegated) {
        verifyDelegation(actorId, auth, delegated);
        // Use the link date and the complete paid-date roster from a single snapshot.
        var payer = db.sql("""
                SELECT p.user_id IS NULL OR (i.accepted_at IS NOT NULL AND (i.accepted_at AT TIME ZONE 'Asia/Kolkata')::date > :day) AS offline,
                       ARRAY(SELECT r.id FROM memberships r WHERE r.fund_id = f.id AND r.status = 'ACTIVE'
                             AND r.active_from <= :day AND (r.ended_on IS NULL OR r.ended_on > :day)
                             ORDER BY r.id) AS roster
                """ + CASH_ACCESS + " AND p.id = :payer")
                .param("fund", fundId).param("actor", actorId).param("today", LocalDate.now(clock))
                .param("day", on).param("payer", membershipId)
                .query((rs, n) -> new CashPayer(fundId, membershipId, on, "LIVE", "ACTIVE",
                        rs.getBoolean("offline"), List.of((UUID[]) rs.getArray("roster").getArray())))
                .optional().orElseThrow(Missing::new);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(payer);
    }

    record Pending(UUID fundId, UUID actorId, UUID membershipId, LocalDate joinedOn,
                   String status, String fundStatus) {}

    private void verifyDelegation(UUID actorId, String auth, String delegated) {
        if (!MessageDigest.isEqual(serviceBearer, auth.getBytes(StandardCharsets.UTF_8))
                || !actorId.equals(actor(delegated))) throw new Denied();
    }

    @GetMapping("/internal/v1/funds/{fundId}/catch-up-access")
    org.springframework.http.ResponseEntity<Pending> catchUp(@PathVariable UUID fundId,
            @RequestParam UUID actorId,
            @RequestHeader(value = "Authorization", defaultValue = "") String auth,
            @RequestHeader(value = "X-Actor-Token", defaultValue = "") String delegated) {
        verifyDelegation(actorId, auth, delegated);
        Pending member = db.sql("""
                SELECT f.id AS fund_id, m.user_id AS actor_id, m.id AS membership_id,
                       m.joined_on, m.status, f.status AS fund_status
                FROM funds f JOIN memberships m ON m.fund_id = f.id
                WHERE f.id = :fund AND f.status = 'LIVE' AND m.user_id = :actor
                  AND m.status = 'CATCH_UP_DUE' AND m.active_from IS NULL
                  AND m.joined_on <= :today AND (m.ended_on IS NULL OR m.ended_on > :today)
                """).param("fund", fundId).param("actor", actorId).param("today", LocalDate.now(clock))
                .query(Pending.class).optional().orElseThrow(Missing::new);
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore()).body(member);
    }

    @GetMapping("/internal/v1/funds/{fundId}/access")
    Access access(@PathVariable UUID fundId, @RequestParam UUID actorId, @RequestParam LocalDate on,
                  @RequestHeader(value = "Authorization", defaultValue = "") String auth,
                  @RequestHeader(value = "X-Actor-Token", defaultValue = "") String delegated) {
        verifyDelegation(actorId, auth, delegated);

        // Read the actor and the dated roster from the same PostgreSQL snapshot.
        return db.sql("""
                SELECT m.id, m.role, f.status, f.roster_version,
                       array_agg(r.id ORDER BY r.id) AS roster
                FROM funds f JOIN memberships m ON m.fund_id = f.id
                JOIN memberships r ON r.fund_id = f.id
                WHERE f.id = :fund AND f.status IN ('LIVE', 'SETUP') AND m.user_id = :actor
                  AND m.active_from <= :today AND (m.ended_on IS NULL OR m.ended_on > :today)
                  AND m.active_from <= :day AND (m.ended_on IS NULL OR m.ended_on > :day)
                  AND r.active_from <= :day AND (r.ended_on IS NULL OR r.ended_on > :day)
                GROUP BY f.id, m.id
                """).param("fund", fundId).param("actor", actorId).param("day", on)
                .param("today", LocalDate.now(clock))
                .query((rs, row) -> new Access(rs.getObject("id", UUID.class), rs.getString("role"),
                        "ACTIVE", rs.getString("status"), rs.getLong("roster_version"),
                        List.of((UUID[]) rs.getArray("roster").getArray())))
                .optional().orElseThrow(Missing::new);
    }

    @ExceptionHandler({Denied.class, JwtException.class, IllegalArgumentException.class})
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    ErrorBody denied() {
        return new ErrorBody("UNAUTHORIZED", "Authentication required.", UUID.randomUUID());
    }

    @ExceptionHandler(Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    ErrorBody missing() {
        return new ErrorBody("NOT_FOUND", "Resource not found.", UUID.randomUUID());
    }

    @ExceptionHandler(DataAccessException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    ErrorBody unavailable() {
        return new ErrorBody("UNAVAILABLE", "Fund access unavailable.", UUID.randomUUID());
    }
}
