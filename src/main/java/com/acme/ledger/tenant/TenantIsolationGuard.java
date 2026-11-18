package com.acme.ledger.tenant;

import com.acme.ledger.exception.TenantIsolationException;
import jakarta.persistence.PostLoad;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Second, independent safety net. Even if some query somehow bypassed Hibernate's @TenantId
 * restriction, no entity that belongs to a different tenant can ever be handed to application code.
 */
public class TenantIsolationGuard {

    private static final Logger log = LoggerFactory.getLogger(TenantIsolationGuard.class);

    @PostLoad
    void verify(Object entity) {
        if (entity instanceof TenantOwned owned) {
            String current = TenantContext.current().orElse(null);
            if (current == null || !current.equals(owned.getTenantId())) {
                log.error("Tenant isolation violation: {} belongs to another tenant than the current one",
                        entity.getClass().getSimpleName());
                throw new TenantIsolationException("Entity does not belong to the current tenant");
            }
        }
    }
}
