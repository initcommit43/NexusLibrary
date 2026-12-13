package dev.nexus.modules.film;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** TMDB could not be reached or answered with something unusable. */
public class TmdbUnavailableException extends UpstreamUnavailableException {

    public TmdbUnavailableException(String message) {
        super("TMDB", message);
    }

    public TmdbUnavailableException(String message, String upstreamMessage) {
        super("TMDB", message, 0, upstreamMessage);
    }

    public TmdbUnavailableException(String message, Throwable cause) {
        super("TMDB", message, cause);
    }
}
