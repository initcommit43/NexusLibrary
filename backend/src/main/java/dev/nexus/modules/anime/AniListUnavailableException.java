package dev.nexus.modules.anime;

import dev.nexus.core.importing.UpstreamUnavailableException;

/**
 * AniList could not be reached or answered with something unusable.
 *
 * <p>Carries whether the failure is worth another attempt. AniList sits behind Cloudflare
 * and answers 502 or 504 intermittently under no load at all, and rate limiting is a wait
 * rather than a refusal — but a malformed query fails identically every time, and retrying
 * it only spends the budget three times over.
 */
public class AniListUnavailableException extends UpstreamUnavailableException {

    private final boolean worthRetrying;

    public AniListUnavailableException(String message) {
        this(message, false);
    }

    public AniListUnavailableException(String message, boolean worthRetrying) {
        super("AniList", message);
        this.worthRetrying = worthRetrying;
    }

    public AniListUnavailableException(String message, int status, String upstreamMessage) {
        super("AniList", message, status, upstreamMessage);
        // 429 is "wait"; 5xx is the gateway, not the query. Everything else is our fault.
        this.worthRetrying = status == 429 || status >= 500;
    }

    public AniListUnavailableException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public AniListUnavailableException(String message, Throwable cause, boolean worthRetrying) {
        super("AniList", message, cause);
        this.worthRetrying = worthRetrying;
    }

    public boolean isWorthRetrying() {
        return worthRetrying;
    }
}
