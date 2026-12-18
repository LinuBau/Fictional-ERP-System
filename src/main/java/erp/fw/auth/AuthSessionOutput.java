package erp.fw.auth;

import erp.fw.core.Role;

import java.util.UUID;

/**
 * Immutable output produced when a user logs in or registers and a new fw.sessions row is created.
 */
public record AuthSessionOutput(
        UUID userId,
        String username,
        Role role,
        String locale,
        String rawSessionToken,
        String csrfSecret
) {
}
