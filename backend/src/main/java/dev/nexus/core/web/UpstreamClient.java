package dev.nexus.core.web;

import dev.nexus.core.importing.UpstreamUnavailableException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

/**
 * One external service, called the way every source here is called: spaced to its rate
 * limit, a 404 read as "nothing there", any other refusal or a dropped connection turned
 * into an {@link UpstreamUnavailableException} that names the service and carries its own
 * words, and — where the service is flaky enough to need it — retried with backoff.
 *
 * <p>A client builds one of these and hands it requests; what is particular to a source
 * (where it explains itself in an error body, a status that means something only to it)
 * is declared once when building.
 */
public final class UpstreamClient {

    private static final Logger log = LoggerFactory.getLogger(UpstreamClient.class);

    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST =
            new ParameterizedTypeReference<>() {};

    private final String serviceName;
    private final RestClient restClient;
    private final OutboundRateLimiter rateLimiter;
    private final Function<Map<String, Object>, Object> wordsIn;
    private final int maxAttempts;
    private final IntFunction<Duration> backoffAfter;
    private final Map<Integer, Function<ConvertibleClientHttpResponse, Object>> statusHandlers;

    private UpstreamClient(Builder builder) {
        this.serviceName = builder.serviceName;
        this.restClient = builder.restClient;
        this.rateLimiter = new OutboundRateLimiter(builder.requestsPerSecond);
        this.wordsIn = builder.wordsIn;
        this.maxAttempts = builder.maxAttempts;
        this.backoffAfter = builder.backoffAfter;
        this.statusHandlers = Map.copyOf(builder.statusHandlers);
    }

    /**
     * @param serviceName the service as a reader knows it, fit for the start of a sentence
     */
    public static Builder forService(String serviceName, RestClient restClient, double requestsPerSecond) {
        return new Builder(serviceName, restClient, requestsPerSecond);
    }

    public String serviceName() {
        return serviceName;
    }

    /** Sends the request and reads a JSON object; empty on a 404 or an empty body. */
    public Optional<Map<String, Object>> fetch(Function<RestClient, RestClient.RequestHeadersSpec<?>> request) {
        return call(request, MAP);
    }

    /** As {@link #fetch}, for a service that answers with a JSON array. */
    public Optional<List<Map<String, Object>>> fetchList(Function<RestClient, RestClient.RequestHeadersSpec<?>> request) {
        return call(request, LIST);
    }

    private <T> Optional<T> call(
            Function<RestClient, RestClient.RequestHeadersSpec<?>> request, ParameterizedTypeReference<T> type) {
        for (int attempt = 1; ; attempt++) {
            rateLimiter.acquire();
            try {
                return Optional.ofNullable(attempt(request, type));
            } catch (UpstreamUnavailableException e) {
                if (attempt >= maxAttempts || !worthRetrying(e)) {
                    throw e;
                }
                log.debug("{} attempt {} failed ({}), retrying", serviceName, attempt, e.getMessage());
                pause(backoffAfter.apply(attempt));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T attempt(Function<RestClient, RestClient.RequestHeadersSpec<?>> request, ParameterizedTypeReference<T> type) {
        try {
            return request.apply(restClient).exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                Function<ConvertibleClientHttpResponse, Object> special = statusHandlers.get(status);
                if (special != null) {
                    return (T) special.apply(response);
                }
                if (status == 404) {
                    // Not an outage: the thing asked for is gone, and the caller wants an empty.
                    return null;
                }
                if (response.getStatusCode().isError()) {
                    throw new UpstreamUnavailableException(
                            serviceName, serviceName + " responded with " + status, status, wordsFrom(response));
                }
                return response.bodyTo(type);
            });
        } catch (RestClientException e) {
            throw new UpstreamUnavailableException(serviceName, serviceName + " request failed", e);
        }
    }

    /**
     * A 429 is "wait", a 5xx is the gateway, a dropped connection is the network: each can
     * end differently next time. Any other refusal is about the request and will not.
     */
    private static boolean worthRetrying(UpstreamUnavailableException e) {
        return e.status().stream().allMatch(status -> status == 429 || status >= 500);
    }

    /**
     * The service's own words from an error body, or null. Only parsed JSON counts: an HTML
     * error page is the gateway talking, not the service, and is not worth repeating.
     */
    private String wordsFrom(ConvertibleClientHttpResponse response) {
        if (wordsIn == null) {
            return null;
        }
        try {
            Map<String, Object> body = response.bodyTo(MAP);
            Object words = body == null ? null : wordsIn.apply(body);
            return words == null ? null : words.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamUnavailableException(serviceName, "Interrupted while waiting to retry " + serviceName, e);
        }
    }

    public static final class Builder {

        private final String serviceName;
        private final RestClient restClient;
        private final double requestsPerSecond;
        private Function<Map<String, Object>, Object> wordsIn;
        private int maxAttempts = 1;
        private IntFunction<Duration> backoffAfter = attempt -> Duration.ZERO;
        private final Map<Integer, Function<ConvertibleClientHttpResponse, Object>> statusHandlers = new HashMap<>();

        private Builder(String serviceName, RestClient restClient, double requestsPerSecond) {
            this.serviceName = serviceName;
            this.restClient = restClient;
            this.requestsPerSecond = requestsPerSecond;
        }

        /** Where in an error body the service explains itself, such as TMDB's {@code status_message}. */
        public Builder wordsIn(Function<Map<String, Object>, Object> wordsIn) {
            this.wordsIn = wordsIn;
            return this;
        }

        /**
         * Retries a 429, a 5xx or a dropped connection, up to {@code maxAttempts} calls in all.
         *
         * @param backoffAfter the wait after a failed attempt, given that attempt's number
         */
        public Builder retrying(int maxAttempts, IntFunction<Duration> backoffAfter) {
            this.maxAttempts = maxAttempts;
            this.backoffAfter = backoffAfter;
            return this;
        }

        /**
         * A status that means something particular to this service. The handler's result is
         * the call's body (null for empty); it may throw instead. Never retried.
         */
        public Builder onStatus(int status, Function<ConvertibleClientHttpResponse, Object> handler) {
            statusHandlers.put(status, handler);
            return this;
        }

        public UpstreamClient build() {
            return new UpstreamClient(this);
        }
    }
}
