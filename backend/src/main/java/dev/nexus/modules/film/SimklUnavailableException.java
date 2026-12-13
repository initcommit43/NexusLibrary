package dev.nexus.modules.film;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** Simkl could not be reached or answered with something unusable. */
public class SimklUnavailableException extends UpstreamUnavailableException {

    public SimklUnavailableException(String message) {
        super("Simkl", message);
    }

    public SimklUnavailableException(String message, String upstreamMessage) {
        super("Simkl", message, 0, upstreamMessage);
    }

    public SimklUnavailableException(String message, Throwable cause) {
        super("Simkl", message, cause);
    }
}
