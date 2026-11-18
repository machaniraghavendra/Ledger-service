package com.acme.ledger.tenant;

import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.stereotype.Component;

/**
 * Tells Hibernate which tenant the current thread belongs to. Hibernate then adds
 * "tenant_id = ?" to every query on a @TenantId entity and writes it on every insert.
 *
 * Fail-closed: with no tenant in context we return a sentinel that matches no row, and the
 * database CHECK constraints reject the sentinel on insert.
 */
@Component
public class TenantIdentifierResolver implements CurrentTenantIdentifierResolver<String> {

    public static final String NO_TENANT = "__NO_TENANT__";

    @Override
    public String resolveCurrentTenantIdentifier() {
        return TenantContext.current().orElse(NO_TENANT);
    }

    @Override
    public boolean validateExistingCurrentSessions() {
        return false;
    }
}
