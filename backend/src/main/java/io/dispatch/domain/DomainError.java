package io.dispatch.domain;

public final class DomainError extends RuntimeException {
    private final int status;

    public DomainError(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }
}
