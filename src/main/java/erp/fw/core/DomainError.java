package erp.fw.core;

import java.util.Map;
import java.util.Objects;

/**
 * Sealed domain error hierarchy triggering clean transaction rollback and localized HTML error mapping.
 */
public sealed interface DomainError {

    record ValidationFailed(Map<String, String> fieldErrors) implements DomainError {
        public ValidationFailed {
            Objects.requireNonNull(fieldErrors, "fieldErrors must not be null");
            fieldErrors = Map.copyOf(fieldErrors);
        }
    }

    record Unauthorized(String messageKey) implements DomainError {
        public Unauthorized {
            Objects.requireNonNull(messageKey, "messageKey must not be null");
        }
    }

    record Forbidden(String messageKey) implements DomainError {
        public Forbidden {
            Objects.requireNonNull(messageKey, "messageKey must not be null");
        }
    }

    record NotFound(String entity, String id) implements DomainError {
        public NotFound {
            Objects.requireNonNull(entity, "entity must not be null");
            Objects.requireNonNull(id, "id must not be null");
        }
    }

    record Conflict(String messageKey) implements DomainError {
        public Conflict {
            Objects.requireNonNull(messageKey, "messageKey must not be null");
        }
    }

    record RateLimited(String messageKey) implements DomainError {
        public RateLimited {
            Objects.requireNonNull(messageKey, "messageKey must not be null");
        }
    }
}
