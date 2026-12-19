package org.metastatic.rsync;

import java.io.IOException;

/** A signature or delta is malformed, truncated, or does not match the basis. */
public class RsyncFormatException extends IOException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is wrong
     */
    public RsyncFormatException(String message) {
        super(message);
    }
}
