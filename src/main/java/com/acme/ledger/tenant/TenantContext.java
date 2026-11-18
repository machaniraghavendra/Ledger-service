package com.acme.ledger.tenant;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Holds the tenant of the current thread. Set by TenantFilter (HTTP) or callAs (webhook, replay job, tests). */
public final class TenantContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");

    private TenantContext() { }

    public static Optional<String> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static void set(String tenantId) {
        CURRENT.set(tenantId);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static boolean isValid(String tenantId) {
        return tenantId != null && VALID.matcher(tenantId).matches();
    }

    /** Runs the supplier as the given tenant and restores the previous context afterwards. */
    public static <T> T callAs(String tenantId, Supplier<T> supplier) {
        String previous = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            return supplier.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
