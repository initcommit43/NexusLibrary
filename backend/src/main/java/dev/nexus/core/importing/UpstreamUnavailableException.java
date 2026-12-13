package dev.nexus.core.importing;

import java.util.Optional;
import java.util.OptionalInt;

/**
 * An external service stopped answering — the counterpart of {@link UserFixableException}
 * for failures nobody on this side can do anything about.
 *
 * <p>The two must stay distinct because they call for opposite advice. "Please try again"
 * on an outage tells a reader to retry something that cannot succeed; what they need to
 * hear is whose fault it is and that waiting is the fix.
 *
 * <p>One class for every source, carrying the source's name as data, so the web layer and
 * background jobs handle any outage by catching this — a new module cannot be left off a
 * list of exception classes it was never added to.
 */
public class UpstreamUnavailableException extends RuntimeException {

    /** A service's refusal explains itself; past this length it is pasting a document. */
    private static final int MAX_SERVICE_WORDS = 300;

    private final String serviceName;
    private final String serviceSays;
    private final Integer status;

    public UpstreamUnavailableException(String serviceName, String message) {
        this(serviceName, message, null, null, null);
    }

    public UpstreamUnavailableException(String serviceName, String message, Throwable cause) {
        this(serviceName, message, null, null, cause);
    }

    /** A refusal with a status, and the service's own words about it when it gave any. */
    public UpstreamUnavailableException(String serviceName, String message, int status, String serviceSays) {
        this(serviceName, message, status, serviceSays, null);
    }

    private UpstreamUnavailableException(
            String serviceName, String message, Integer status, String serviceSays, Throwable cause) {
        super(message, cause);
        this.serviceName = serviceName;
        this.status = status;
        this.serviceSays = trimmed(serviceSays);
    }

    private static String trimmed(String words) {
        if (words == null || words.isBlank()) {
            return null;
        }
        String stripped = words.strip();
        return stripped.length() <= MAX_SERVICE_WORDS ? stripped : stripped.substring(0, MAX_SERVICE_WORDS) + "…";
    }

    /** The service's name as a reader knows it, fit for the start of a sentence. */
    public String serviceName() {
        return serviceName;
    }

    /**
     * What the service said for itself, when it said anything a person could read.
     *
     * <p>AniList once answered every call with "temporarily disabled due to severe
     * stability issues" — a message that explains everything, and that we were throwing
     * away while telling readers to try again. Gateway noise stays absent: a Cloudflare
     * error page is not the service speaking.
     */
    public Optional<String> serviceSays() {
        return Optional.ofNullable(serviceSays);
    }

    /** The HTTP status the service refused with; empty when it was never reached. */
    public OptionalInt status() {
        return status == null ? OptionalInt.empty() : OptionalInt.of(status);
    }
}
