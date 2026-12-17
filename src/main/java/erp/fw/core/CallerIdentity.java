package erp.fw.core;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable authenticated caller identity verified in-transaction from fw.sessions JOIN fw.users.
 */
public record CallerIdentity(
        UUID userId,
        String username,
        Set<Role> roles
) {
    public CallerIdentity {
        Objects.requireNonNull(userId, "userId must not be null");
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        Objects.requireNonNull(roles, "roles must not be null");
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("roles must not be empty");
        }
        roles = Set.copyOf(roles);
    }

    public boolean hasRole(Role role) {
        return roles.contains(role);
    }

    public boolean hasAnyRole(Set<Role> allowedRoles) {
        if (allowedRoles.isEmpty()) {
            return true;
        }
        for (Role allowed : allowedRoles) {
            if (roles.contains(allowed)) {
                return true;
            }
        }
        return false;
    }
}
