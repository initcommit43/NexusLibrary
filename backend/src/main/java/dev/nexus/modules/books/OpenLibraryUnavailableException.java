package dev.nexus.modules.books;

import dev.nexus.core.importing.UpstreamUnavailableException;

/** Open Library could not be reached or answered with something unusable. */
public class OpenLibraryUnavailableException extends UpstreamUnavailableException {

    public OpenLibraryUnavailableException(String message) {
        super("Open Library", message);
    }

    public OpenLibraryUnavailableException(String message, String upstreamMessage) {
        super("Open Library", message, 0, upstreamMessage);
    }

    public OpenLibraryUnavailableException(String message, Throwable cause) {
        super("Open Library", message, cause);
    }
}
