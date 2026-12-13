package dev.nexus.modules.games;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.nexus.core.importing.UpstreamUnavailableException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Pins the queries actually sent to IGDB.
 *
 * <p>These exist because a wrong-but-valid query fails silently: IGDB answers an empty list
 * rather than an error, so every lookup simply finds nothing and the fault surfaces as
 * "no matches" far from its cause.
 */
class IgdbClientTest {

    private MockRestServiceServer server;
    private IgdbClient client;
    private IgdbAuthClient auth;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        auth = mock(IgdbAuthClient.class);
        when(auth.accessToken()).thenReturn("test-token");

        client = new IgdbClient(
                builder,
                auth,
                new IgdbProperties("test-client-id", "test-secret", "https://igdb.test/v4", "https://twitch.test", 1000));
    }

    /**
     * IGDB retired {@code category} on these rows in favour of {@code external_game_source};
     * filtering on the old field matches nothing at all.
     */
    @Test
    void steamCrossReferenceFiltersOnExternalGameSource() {
        server.expect(requestTo("https://igdb.test/v4/external_games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("external_game_source = 1")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("category"))))
                .andRespond(withSuccess("[{\"game\":231,\"uid\":\"70\"}]", MediaType.APPLICATION_JSON));

        List<Map<String, Object>> rows = client.findGamesBySteamAppIds(List.of("70"));

        assertThat(rows).hasSize(1);
        server.verify();
    }

    @Test
    void steamAppIdsAreQuotedBecauseIgdbStoresThemAsStrings() {
        server.expect(requestTo("https://igdb.test/v4/external_games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("uid = (\"70\",\"440\")")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.findGamesBySteamAppIds(List.of("70", "440"));

        server.verify();
    }

    @Test
    void bulkGameLookupUsesUnquotedNumericIds() {
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("where id = (7346,113112)")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.findGamesByIds(List.of("7346", "113112"));

        server.verify();
    }

    @Test
    void searchQueriesTheGamesEndpoint() {
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("search \"zelda\";")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.searchGames("zelda", 10, true);

        server.verify();
    }

    @Test
    void searchLeavesTheEroticThemeOutUnlessAskedAndKeepsThemelessGames() {
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "where (themes = null | themes != (42));")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.searchGames("zelda", 10, false);

        server.verify();
    }

    @Test
    void everyShelfLeavesTheEroticThemeOut() {
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("(themes = null | themes != (42))")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.browseGames("total_rating_count > 10", "total_rating desc", 0, 20);

        server.verify();
    }

    @Test
    void partitionSplitsAtIgdbsRowCap() {
        List<String> ids =
                java.util.stream.IntStream.rangeClosed(1, 1001).mapToObj(String::valueOf).toList();

        assertThat(IgdbClient.partition(ids)).hasSize(3);
        assertThat(IgdbClient.partition(List.of("1"))).hasSize(1);
        assertThat(IgdbClient.partition(List.of())).isEmpty();
    }

    /** Without the sub-field IGDB answers with the category's id, and there is no label to show. */
    @Test
    void gameDetailAsksForTheAgeRatingLabelAndTheCurrentStatusField() {
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("age_ratings.rating_category.rating")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("game_status.status")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        client.findGameDetail("1942");

        server.verify();
    }

    @Test
    void timeToBeatIsAskedOfItsOwnEndpointByGameId() {
        server.expect(requestTo("https://igdb.test/v4/game_time_to_beats"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("where game_id = 1942;")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertThat(client.findTimeToBeat("1942")).isEmpty();

        server.verify();
    }

    /** An expired app token is mended here, not reported: drop it, mint another, ask again. */
    @Test
    void aRejectedTokenIsReplacedAndTheQueryAskedAgain() {
        server.expect(requestTo("https://igdb.test/v4/games")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo("https://igdb.test/v4/games"))
                .andRespond(withSuccess("[{\"id\":1}]", MediaType.APPLICATION_JSON));

        assertThat(client.searchGames("zelda", 5, false)).hasSize(1);
        verify(auth).invalidate();
        server.verify();
    }

    /** A fresh token refused too is not an expiry; asking a third time would not end differently. */
    @Test
    void aSecondRefusalIsAnOutage() {
        server.expect(requestTo("https://igdb.test/v4/games")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo("https://igdb.test/v4/games")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.searchGames("zelda", 5, false))
                .isInstanceOfSatisfying(UpstreamUnavailableException.class, e -> {
                    assertThat(e.serviceName()).isEqualTo(IgdbClient.SERVICE);
                    assertThat(e.status()).hasValue(401);
                });
        server.verify();
    }
}
