package erp.fw.core;

import java.util.Objects;

/**
 * Exception thrown inside a Workflow to abort and roll back the current PostgreSQL transaction cleanly.
 */
public final class DomainException extends RuntimeException {

    private final DomainError error;

    public DomainException(DomainError error) {
        super(Objects.requireNonNull(error, "error must not be null").toString());
        this.error = error;
    }

    public DomainError error() {
        return error;
    }
}
