package dev.apna.financial;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.jwk.RSAKey;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

/** Optional B1-O5 Live access provider. No shared Compose project, credentials or database. */
final class LiveFundService implements AutoCloseable {
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> server;
    private final HttpClient client;
    final RSAKey signer;

    LiveFundService(Path jar, String password, String serviceToken) throws Exception {
        if (!Files.isRegularFile(jar)) throw new IOException("Package fund-service before running b1.liveFund");
        var identity = store(password);
        signer = RSAKey.load(identity, "fixture", password.toCharArray());
        var tls = store(password);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(tls);
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trust.getTrustManagers(), null);
        client = HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(2)).build();
        var bytes = new java.io.ByteArrayOutputStream();
        tls.store(bytes, password.toCharArray());
        server = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(network)
            .withCopyFileToContainer(MountableFile.forHostPath(jar), "/app/fund.jar")
            .withCopyToContainer(Transferable.of(bytes.toByteArray()), "/app/fund-service.p12")
            .withCopyToContainer(Transferable.of(identity.getCertificate("fixture").getEncoded()), "/app/signing.pem")
            .withEnv("FUND_KEYSTORE_PASSWORD", password)
            .withEnv("FUND_RUNTIME_PASSWORD", password)
            .withEnv("FUND_MIGRATION_PASSWORD", password)
            .withEnv("FUND_SERVICE_TOKEN", serviceToken)
            .withEnv("SPRING_PROFILES_ACTIVE", "local")
            .withCommand("java", "-jar", "/app/fund.jar")
            .withExposedPorts(8082)
            .waitingFor(Wait.forLogMessage(".*Started Fund in .*", 1));
    }

    private static KeyStore store(String password) throws Exception {
        Path directory = Files.createTempDirectory("b1-o5-");
        Path file = directory.resolve("fixture.p12");
        try {
            String tool = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", tool).toString(),
                "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass:env", "FIXTURE_PASSWORD");
            builder.environment().put("FIXTURE_PASSWORD", password);
            if (builder.inheritIO().start().waitFor() != 0) throw new IOException("Test key generation failed");
            return KeyStore.getInstance(file.toFile(), password.toCharArray());
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
    }

    void connect(GenericContainer<?> postgres) {
        postgres.withNetwork(network).withNetworkAliases("postgres");
    }

    void start() {
        server.start();
    }

    void seed(UUID id, int roster, java.time.LocalDate start, UUID member, UUID memberActor,
              UUID admin, UUID adminActor) throws Exception {
        // Fixture setup only. The Financial runtime has no access to fund_db.
        var result = SubmissionTest.PG.execInContainer("psql", "-U", "fund_migration", "-d", "fund_db",
            "-v", "ON_ERROR_STOP=1", "-c", """
            INSERT INTO funds(id,name,status,roster_version) VALUES ('%s','Synthetic group','LIVE',%d);
            INSERT INTO memberships(id,fund_id,user_id,role,active_from) VALUES
              ('%s','%s','%s','MEMBER','%s'), ('%s','%s','%s','ADMIN','%s');
            """.formatted(id, roster, member, id, memberActor, start, admin, id, adminActor, start));
        if (result.getExitCode() != 0) throw new IOException(result.getStderr());
    }

    void seedPendingMembership(UUID fund, UUID member, UUID actor, LocalDate joinedOn) throws Exception {
        var result = SubmissionTest.PG.execInContainer("psql", "-U", "fund_migration", "-d", "fund_db",
            "-v", "ON_ERROR_STOP=1", "-c", """
            INSERT INTO funds(id,name,status,roster_version) VALUES ('%s','Synthetic catch-up','LIVE',7);
            INSERT INTO memberships(id,fund_id,user_id,role,status,joined_on)
            VALUES ('%s','%s','%s','MEMBER','CATCH_UP_DUE','%s');
            """.formatted(fund, member, fund, actor, joinedOn));
        if (result.getExitCode() != 0) throw new IOException(result.getStderr());
    }

    JsonNode createSetup(String actor, UUID key, JsonNode body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("https://localhost:" + server.getMappedPort(8082)
                + "/api/v1/funds")).timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer " + actor)
            .header("Idempotency-Key", key.toString())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 201) throw new IOException("Setup creation returned " + response.statusCode());
        return SubmissionTest.JSON.readTree(response.body());
    }

    // These two fixture operations only touch the disposable Fund container. No Financial
    // runtime code reads fund_db. Replace them when Fund supplies Setup access and activation.
    UUID setupAdmin(UUID id, UUID actor) throws Exception {
        var result = SubmissionTest.PG.execInContainer("psql", "-U", "fund_migration", "-d", "fund_db",
            "-At", "-v", "ON_ERROR_STOP=1", "-c", """
            SELECT m.id FROM memberships m JOIN funds f ON f.id=m.fund_id
            WHERE f.id='%s' AND f.status='SETUP' AND m.user_id='%s' AND m.role='ADMIN'
            """.formatted(id, actor));
        if (result.getExitCode() != 0) throw new IOException(result.getStderr());
        return UUID.fromString(result.getStdout().strip());
    }

    void simulateLive(UUID id, long roster) throws Exception {
        var result = SubmissionTest.PG.execInContainer("psql", "-U", "fund_migration", "-d", "fund_db",
            "-At", "-v", "ON_ERROR_STOP=1", "-c", """
            UPDATE funds SET status='LIVE' WHERE id='%s' AND status='SETUP' AND roster_version=%d
            """.formatted(id, roster));
        if (result.getExitCode() != 0 || !"UPDATE 1".equals(result.getStdout().strip()))
            throw new IOException("Fixture did not transition the expected Setup fund");
    }

    // Relay actor-authorized reads and Live membership checks without rewriting identity.
    void forward(HttpExchange exchange) throws IOException {
        var url = URI.create("https://localhost:" + server.getMappedPort(8082) + exchange.getRequestURI());
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5));
        for (String header : new String[]{"Authorization", "X-Actor-Token"}) {
            var value = exchange.getRequestHeaders().getFirst(header);
            if (value != null) request.header(header, value);
        }
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.statusCode(), response.body().length);
            exchange.getResponseBody().write(response.body());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } finally {
            exchange.close();
        }
    }

    @Override public void close() {
        client.close();
        server.stop();
        network.close();
    }
}
