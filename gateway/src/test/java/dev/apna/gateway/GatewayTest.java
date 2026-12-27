package dev.apna.gateway;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.ssl.enabled=false")
class GatewayTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.security.oauth2.jwt.ReactiveJwtDecoder decoder;

    @Autowired WebTestClient client;
    @Autowired RouteLocator routes;

    @Test
    void everyWeekOneOperationHasExactlyOneOwner() throws IOException {
        var contract = new ObjectMapper().readTree(Path.of("../contracts/week1.json").toFile());
        var paths = contract.required("paths");
        assertThat(paths.size()).isPositive();
        paths.fields().forEachRemaining(path -> {
            String url = "/api/v1" + path.getKey()
                    .replace("{fundId}", "00000000-0000-0000-0000-000000000001")
                    .replace("{paymentId}", "00000000-0000-0000-0000-000000000004");
            path.getValue().fields().forEachRemaining(operation -> {
                String owner = switch (operation.getValue().required("operationId").asText()) {
                    case "SignIn" -> "identity";
                    case "Funds" -> "fund";
                    case "Dashboard", "Review", "Ledger" -> "financial-read";
                    case "Submit", "Confirm" -> "financial-write";
                    default -> throw new AssertionError("Review new operation with the provider");
                };
                var method = HttpMethod.valueOf(operation.getKey().toUpperCase(java.util.Locale.ROOT));
                var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, url));
                var matches = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                        .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
                assertThat(matches).as("%s %s", method, url).containsExactly(owner);
            });
        });
    }

    @Test
    void liveRulesAreLimitedToFinancialReadsAndWrites() {
        String url = "/api/v1/funds/00000000-0000-0000-0000-000000000001/rules";
        for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.DELETE)) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, url));
            var matches = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                    .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
            if (method == HttpMethod.DELETE) assertThat(matches).isEmpty();
            else assertThat(matches).containsExactly(method == HttpMethod.GET ? "financial-read" : "financial-write");
        }
    }

    @Test
    void catchUpPublishesOnlyTheFinancialRead() {
        String id = "00000000-0000-0000-0000-000000000001";
        for (String path : java.util.List.of("/api/v1/funds/" + id + "/catch-up",
                "/internal/v1/funds/" + id + "/catch-up-access")) {
            for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST)) {
                var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path));
                var matched = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                        .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
                if (path.startsWith("/api/") && method == HttpMethod.GET)
                    assertThat(matched).containsExactly("financial-read");
                else assertThat(matched).isEmpty();
            }
        }
    }

    @Test
    void onlyPublishChargeHistoryAndWaiverApproval() {
        String id = "00000000-0000-0000-0000-000000000001";
        String list = "/api/v1/funds/" + id + "/charges";
        String approve = list + "/" + id + "/waive";
        for (String path : java.util.List.of(list, approve, "/internal/v1/funds/" + id + "/waiver-member")) {
            for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.DELETE)) {
                var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path));
                var matched = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                        .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
                if (path.equals(list) && method == HttpMethod.GET) assertThat(matched).containsExactly("financial-read");
                else if (path.equals(approve) && method == HttpMethod.POST) assertThat(matched).containsExactly("financial-write");
                else assertThat(matched).isEmpty();
            }
        }
    }

    @Test
    void reversalActionsOnlyAcceptPost() {
        String id = "00000000-0000-0000-0000-000000000001";
        String reverse = "/api/v1/funds/" + id + "/ledger/" + id + "/reverse";
        for (String path : java.util.List.of(reverse, reverse + "/confirm", reverse + "/other")) {
            for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.DELETE)) {
                var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path));
                var matched = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                        .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
                if (method == HttpMethod.POST && !path.endsWith("/other")) assertThat(matched).containsExactly("financial-write");
                else assertThat(matched).isEmpty();
            }
        }
    }

    @Test
    void calendarRoutesAreNeverPublic() {
        String root = "/internal/v1/funds/00000000-0000-0000-0000-000000000001";
        for (String path : java.util.List.of(root + "/daily-roster", root + "/daily-jobs/2026-12-01")) {
            for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST)) {
                var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path));
                var matched = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                        .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
                assertThat(matched).isEmpty();
            }
        }
    }

    @Test
    void upiRecipientIsReadOnly() {
        String path = "/api/v1/funds/00000000-0000-0000-0000-000000000001/upi-recipient";
        for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path));
            var matched = routes.getRoutes().filterWhen(route -> route.getPredicate().apply(exchange))
                    .map(route -> route.getId()).collectList().block(Duration.ofSeconds(5));
            if (method == HttpMethod.GET) assertThat(matched).containsExactly("upi-recipient");
            else assertThat(matched).isEmpty();
        }
    }

    @Test
    void profileRequiresAuthenticationEvenWithSpoofedActor() {
        client.get().uri("/api/v1/me").header("X-Actor-Id", "00000000-0000-0000-0000-000000000003")
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void healthIsPublic() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void internalAccessIsNeverPublished() {
        client.get().uri("/internal/v1/funds/00000000-0000-0000-0000-000000000001/access")
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void spoofedIdentityDoesNotGrantAccess() {
        client.get().uri("/api/v1/funds").header("X-Actor-Id", "00000000-0000-0000-0000-000000000003")
                .exchange().expectStatus().isUnauthorized();
    }
}
