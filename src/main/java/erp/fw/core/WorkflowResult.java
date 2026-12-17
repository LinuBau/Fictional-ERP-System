package erp.fw.core;

import java.util.Objects;

/**
 * Sealed outcome returned by WorkflowEngine after transaction commit, idempotency replay, or rollback.
 */
public sealed interface WorkflowResult<O> {

    record Success<O>(O value, boolean replayedFromIdempotency) implements WorkflowResult<O> {
    }

    record Failure<O>(DomainError error) implements WorkflowResult<O> {
        public Failure {
            Objects.requireNonNull(error, "error must not be null");
        }
    }
}
