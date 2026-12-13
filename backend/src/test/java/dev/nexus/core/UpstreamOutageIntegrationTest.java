package dev.nexus.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import dev.nexus.modules.books.OpenLibraryClient;
import dev.nexus.modules.books.OpenLibraryUnavailableException;
import dev.nexus.support.AuthenticatedTest;
import dev.nexus.support.HttpTestClient;
import dev.nexus.support.HttpTestClient.Response;
import dev.nexus.support.PostgresIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** A source's outage reaches the reader as a 503 naming the source, never as a generic 500. */
class UpstreamOutageIntegrationTest extends PostgresIntegrationTest {

    @LocalServerPort
    int port;

    @MockitoBean
    OpenLibraryClient openLibraryClient;

    private HttpTestClient http;
    private String token;

    @BeforeEach
    void setUp() {
        resetDatabase();
        http = new HttpTestClient(port);
        token = AuthenticatedTest.registerAndGetToken(http, "reader@example.com", "reader");
    }

    @Test
    void anOpenLibraryOutageIsReportedAsThatServiceBeingDown() {
        when(openLibraryClient.search(anyString(), anyInt()))
                .thenThrow(new OpenLibraryUnavailableException("Open Library responded with 502"));

        Response response = http.get("/catalog/search?mediaType=BOOK&q=dune", "Authorization", "Bearer " + token);

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.body()).containsEntry("unavailableService", "Open Library");
    }
}
