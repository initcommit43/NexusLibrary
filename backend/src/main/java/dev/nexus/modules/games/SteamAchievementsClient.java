package dev.nexus.modules.games;

import dev.nexus.core.importing.UpstreamUnavailableException;
import dev.nexus.core.web.UpstreamClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Reads a user's achievements for one game.
 *
 * <p>There is no bulk form of this endpoint: it takes exactly one appid, so syncing a
 * library means one request per game. That is why achievements run as a background job
 * rather than inside a request, and why this client backs off rather than giving up when
 * Steam starts throttling.
 */
@Component
public class SteamAchievementsClient {

    private static final Logger log = LoggerFactory.getLogger(SteamAchievementsClient.class);

    private static final int MAX_ATTEMPTS = 4;
    private static final Duration INITIAL_BACKOFF = Duration.ofSeconds(2);

    /** Steam's own wording when the profile itself is not public. */
    private static final String PRIVATE_PROFILE = "Profile is not public";

    private final UpstreamClient upstream;
    private final SteamProperties properties;

    @Autowired
    public SteamAchievementsClient(RestClient.Builder builder, SteamProperties properties) {
        this(builder, properties, INITIAL_BACKOFF);
    }

    /** Lets tests exercise the retry path without waiting out the real delays. */
    SteamAchievementsClient(RestClient.Builder builder, SteamProperties properties, Duration initialBackoff) {
        // Spaced out before every call, not only after a rejection: reacting to 429s alone
        // means every sync trips Steam's undocumented per-method limits before it behaves.
        this.upstream = UpstreamClient.forService("Steam", builder.build(), properties.achievementRequestsPerSecond())
                .retrying(MAX_ATTEMPTS, attempt -> initialBackoff.multipliedBy(1L << (attempt - 1)))
                // A 400 is an app with no stats at all, which is expected. A 403 is usually a
                // profile whose game details are private, and Steam says so in the body — so
                // the body is read, or the one failure a reader can fix would pass as a
                // library of games without achievements.
                .onStatus(400, SteamAchievementsClient::refusal)
                .onStatus(403, SteamAchievementsClient::refusal)
                .build();
        this.properties = properties;
    }

    /**
     * @return the achievement list, or empty when the game simply has no achievements —
     *     which is normal for tools, demos and plenty of games, and is not an error
     * @throws SteamProfileNotPublicException when Steam will not reveal the data at all
     */
    public Optional<List<Map<String, Object>>> fetch(String appId, String steamId) {
        if (!StringUtils.hasText(properties.apiKey())) {
            throw new UpstreamUnavailableException("Steam", "Steam API key is not configured; set STEAM_API_KEY");
        }

        Map<String, Object> stats = requestWithBackoff(appId, steamId);
        if (stats == null) {
            return Optional.empty();
        }

        if (Boolean.FALSE.equals(stats.get("success"))) {
            String error = String.valueOf(stats.getOrDefault("error", ""));
            if (PRIVATE_PROFILE.equalsIgnoreCase(error)) {
                throw new SteamProfileNotPublicException();
            }
            // "Requested app has no stats" and friends: a fact about the game, not a fault.
            log.debug("No achievement stats for appid {}: {}", appId, error);
            return Optional.empty();
        }

        return Optional.ofNullable(achievementsOf(stats));
    }

    /**
     * The game's achievement list, with icons and the hidden flag.
     *
     * <p>Carries no user context, so it is the same for every player and worth caching once
     * per game forever. It is also readable regardless of profile privacy, unlike a player's
     * own unlocks.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> fetchSchema(String appId) {
        Map<String, Object> body;
        try {
            body = upstream.fetch(rest -> rest.get()
                            .uri(
                                    properties.apiBaseUrl()
                                            + "/ISteamUserStats/GetSchemaForGame/v2/?key={key}&appid={appid}&l=english",
                                    properties.apiKey(),
                                    appId))
                    .orElse(Map.of());
        } catch (UpstreamUnavailableException e) {
            // A refused schema is a game without one; only Steam not answering is an outage.
            if (e.status().isEmpty()) {
                throw e;
            }
            body = Map.of();
        }

        if (!(body.get("game") instanceof Map<?, ?> game)
                || !(((Map<String, Object>) game).get("availableGameStats") instanceof Map<?, ?> stats)
                || !(((Map<String, Object>) stats).get("achievements") instanceof List<?> achievements)) {
            return List.of();
        }
        return (List<Map<String, Object>>) achievements;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> achievementsOf(Map<String, Object> stats) {
        return stats.get("achievements") instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    /** A refusal's body when it carries player stats; otherwise the plain "no stats" answer. */
    @SuppressWarnings("unchecked")
    private static Object refusal(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        Map<String, Object> body;
        try {
            body = (Map<String, Object>) response.bodyTo(Map.class);
        } catch (RuntimeException e) {
            body = null;
        }
        return body != null && body.get("playerstats") instanceof Map<?, ?>
                ? body
                : Map.<String, Object>of("success", false, "error", "no stats");
    }

    /**
     * Steam applies undocumented per-method limits and answers 429 when they are hit, so
     * the call backs off with a doubling delay rather than failing a whole sync over one
     * throttled request. Throttling that outlasts the backoff is its own failure: the
     * advice is to wait minutes, not for Steam to come back.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> requestWithBackoff(String appId, String steamId) {
        Map<String, Object> body;
        try {
            body = upstream.fetch(rest -> rest.get()
                            .uri(
                                    properties.apiBaseUrl()
                                            + "/ISteamUserStats/GetPlayerAchievements/v1/"
                                            + "?appid={appid}&key={key}&steamid={steamid}&l=english",
                                    appId,
                                    properties.apiKey(),
                                    steamId))
                    .orElse(null);
        } catch (UpstreamUnavailableException e) {
            if (e.status().orElse(0) == 429) {
                throw new SteamThrottledException();
            }
            throw e;
        }
        if (body == null) {
            return null;
        }
        return body.get("playerstats") instanceof Map<?, ?> stats ? (Map<String, Object>) stats : body;
    }
}
