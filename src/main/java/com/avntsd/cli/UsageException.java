package com.avntsd.cli;

/** Signals a malformed command line or configuration; the dispatcher maps it to exit status 2. */
public final class UsageException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public UsageException(String message) { super(message); }
}
