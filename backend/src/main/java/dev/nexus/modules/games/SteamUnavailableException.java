package dev.nexus.modules.games;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** Steam could not be reached or answered with something unusable. */
public class SteamUnavailableException extends UpstreamUnavailableException {

    public SteamUnavailableException(String message) {
        super("Steam", message);
    }

    public SteamUnavailableException(String message, Throwable cause) {
        super("Steam", message, cause);
    }
}
