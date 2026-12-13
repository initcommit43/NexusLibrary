package dev.nexus.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.nexus.core.importing.UpstreamUnavailableException;
import dev.nexus.core.web.UpstreamClient;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** What every source's calls have in common, pinned once rather than per client. */
class UpstreamClientTest {

    private static final String URL = "https://upstream.test/thing";

    private MockRestServiceServer server;
    private RestClient restClient;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        restClient = builder.build();
    }

    @AfterEach
    void verify() {
        server.verify();
    }

    private UpstreamClient.Builder upstream() {
        return UpstreamClient.forService("Upstream", restClient, 1000)
                .wordsIn(body -> body.get("status_message"));
    }

    private static UpstreamClient retrying(UpstreamClient.Builder builder) {
        return builder.retrying(3, attempt -> Duration.ZERO).build();
    }

    @Test
    void readsAJsonObject() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"id\":7}", MediaType.APPLICATION_JSON));

        assertThat(upstream().build().fetch(rest -> rest.get().uri(URL))).contains(Map.of("id", 7));
    }

    @Test
    void readsAJsonArray() {
        server.expect(requestTo(URL)).andRespond(withSuccess("[{\"id\":7}]", MediaType.APPLICATION_JSON));

        assertThat(upstream().build().fetchList(rest -> rest.get().uri(URL))).contains(List.of(Map.of("id", 7)));
    }

    /** Not an outage: the thing is gone, and the caller wants an empty. */
    @Test
    void aNotFoundIsEmpty() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(upstream().build().fetch(rest -> rest.get().uri(URL))).isEmpty();
    }

    @Test
    void aRefusalIsAnOutageNamingTheServiceInItsOwnWords() {
        server.expect(requestTo(URL))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status_message\":\"Invalid API key\"}"));

        assertThatThrownBy(() -> upstream().build().fetch(rest -> rest.get().uri(URL)))
                .isInstanceOfSatisfying(UpstreamUnavailableException.class, e -> {
                    assertThat(e.serviceName()).isEqualTo("Upstream");
                    assertThat(e.getMessage()).isEqualTo("Upstream responded with 401");
                    assertThat(e.serviceSays()).contains("Invalid API key");
                    assertThat(e.status()).hasValue(401);
                });
    }

    /** An HTML page is the gateway talking, not the service. */
    @Test
    void aGatewayErrorPageSaysNothing() {
        server.expect(requestTo(URL))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                        .contentType(MediaType.TEXT_HTML)
                        .body("<html>502 Bad Gateway</html>"));

        assertThatThrownBy(() -> upstream().build().fetch(rest -> rest.get().uri(URL)))
                .isInstanceOfSatisfying(
                        UpstreamUnavailableException.class, e -> assertThat(e.serviceSays()).isEmpty());
    }

    @Test
    void theServicesWordsAreCappedRatherThanPastedWhole() {
        server.expect(requestTo(URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status_message\":\"" + "x".repeat(400) + "\"}"));

        assertThatThrownBy(() -> upstream().build().fetch(rest -> rest.get().uri(URL)))
                .isInstanceOfSatisfying(UpstreamUnavailableException.class, e -> assertThat(e.serviceSays())
                        .hasValueSatisfying(words -> assertThat(words).hasSize(301).endsWith("…")));
    }

    @Test
    void aDroppedConnectionIsAnOutage() {
        server.expect(requestTo(URL)).andRespond(withException(new IOException("connection reset")));

        assertThatThrownBy(() -> upstream().build().fetch(rest -> rest.get().uri(URL)))
                .isInstanceOfSatisfying(UpstreamUnavailableException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("Upstream request failed");
                    assertThat(e.status()).isEmpty();
                });
    }

    @Test
    void withoutARetryPolicyOneFailureIsFinal() {
        server.expect(times(1), requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThatThrownBy(() -> upstream().build().fetch(rest -> rest.get().uri(URL)))
                .isInstanceOf(UpstreamUnavailableException.class);
    }

    @Test
    void retriesAGatewayErrorAThrottleAndADroppedConnection() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"id\":7}", MediaType.APPLICATION_JSON));

        assertThat(retrying(upstream()).fetch(rest -> rest.get().uri(URL))).contains(Map.of("id", 7));
    }

    @Test
    void retriesADroppedConnection() {
        server.expect(requestTo(URL)).andRespond(withException(new IOException("connection reset")));
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"id\":7}", MediaType.APPLICATION_JSON));

        assertThat(retrying(upstream()).fetch(rest -> rest.get().uri(URL))).contains(Map.of("id", 7));
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        server.expect(times(3), requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> retrying(upstream()).fetch(rest -> rest.get().uri(URL)))
                .isInstanceOfSatisfying(
                        UpstreamUnavailableException.class, e -> assertThat(e.status()).hasValue(503));
    }

    /** A malformed request fails the same way every time; retrying only spends the budget. */
    @Test
    void doesNotRetryARefusalOfTheRequestItself() {
        server.expect(times(1), requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> retrying(upstream()).fetch(rest -> rest.get().uri(URL)))
                .isInstanceOf(UpstreamUnavailableException.class);
    }

    @Test
    void waitsTheBackoffForTheAttemptThatFailed() {
        List<Integer> waitedAfter = new ArrayList<>();
        server.expect(times(2), requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        upstream()
                .retrying(3, attempt -> {
                    waitedAfter.add(attempt);
                    return Duration.ZERO;
                })
                .build()
                .fetch(rest -> rest.get().uri(URL));

        assertThat(waitedAfter).containsExactly(1, 2);
    }

    @Test
    void anInterruptedBackoffStopsAndKeepsTheInterrupt() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        UpstreamClient client = upstream().retrying(3, attempt -> Duration.ofMinutes(1)).build();

        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> client.fetch(rest -> rest.get().uri(URL)))
                    .isInstanceOf(UpstreamUnavailableException.class)
                    .hasMessage("Interrupted while waiting to retry Upstream");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aStatusParticularToTheServiceIsHandledItsOwnWay() {
        server.expect(times(1), requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        UpstreamClient client = retrying(upstream().onStatus(403, response -> Map.of("private", true)));

        assertThat(client.fetch(rest -> rest.get().uri(URL))).contains(Map.of("private", true));
    }

    @Test
    void aStatusHandlerCanRefuseInItsOwnTerms() {
        server.expect(times(1), requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        UpstreamClient client = retrying(upstream().onStatus(401, response -> {
            throw new IllegalStateException("reconnect");
        }));

        assertThatThrownBy(() -> client.fetch(rest -> rest.get().uri(URL)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("reconnect");
    }
}
