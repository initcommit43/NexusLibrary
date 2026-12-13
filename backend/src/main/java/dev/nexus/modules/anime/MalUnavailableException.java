package dev.nexus.modules.anime;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** MyAnimeList could not be reached or answered with something unusable. */
public class MalUnavailableException extends UpstreamUnavailableException {

    public MalUnavailableException(String message) {
        super("MyAnimeList", message);
    }

    public MalUnavailableException(String message, Throwable cause) {
        super("MyAnimeList", message, cause);
    }
}
