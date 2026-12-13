package dev.nexus.modules.games;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** The game database could not be reached or answered with something unusable. */
public class IgdbUnavailableException extends UpstreamUnavailableException {

    public IgdbUnavailableException(String message) {
        super("The game database", message);
    }

    public IgdbUnavailableException(String message, Throwable cause) {
        super("The game database", message, cause);
    }
}
