package dev.nexus.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import dev.nexus.core.importing.UpstreamUnavailableException;
import dev.nexus.modules.books.OpenLibraryClient;
import dev.nexus.modules.film.TmdbClient;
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

    @MockitoBean
    TmdbClient tmdbClient;

    private HttpTestClient http;
    private String token;

    @BeforeEach
    void setUp() {
        resetDatabase();
        http = new HttpTestClient(port);
        token = AuthenticatedTest.registerAndGetToken(http, "reader@example.com", "reader");
    }

    private Response search(String mediaType) {
        return http.get("/catalog/search?mediaType=" + mediaType + "&q=dune", "Authorization", "Bearer " + token);
    }

    @Test
    void anOpenLibraryOutageIsReportedAsThatServiceBeingDown() {
        when(openLibraryClient.search(anyString(), anyInt()))
                .thenThrow(new UpstreamUnavailableException("Open Library", "Open Library responded with 502"));

        Response response = search("BOOK");

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.body()).containsEntry("unavailableService", "Open Library");
    }

    /** The service's own words travel to the reader; it explains itself better than a status code. */
    @Test
    void anOutageQuotesWhatTheServiceSaidForItself() {
        when(tmdbClient.search(any(), anyString(), anyInt(), anyBoolean()))
                .thenThrow(new UpstreamUnavailableException("TMDB", "TMDB responded with 401", 401, "Invalid API key"));

        Response response = search("MOVIE");

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.body()).containsEntry("unavailableService", "TMDB");
        assertThat(String.valueOf(response.body().get("message"))).contains("Invalid API key");
    }
}
