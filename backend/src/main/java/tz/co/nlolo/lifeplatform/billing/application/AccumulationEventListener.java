package tz.co.nlolo.lifeplatform.billing.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import tz.co.nlolo.lifeplatform.DomainEventEnvelope;
import tz.co.nlolo.lifeplatform.TenantContext;

import java.util.Map;
import java.util.UUID;

/**
 * Savings brought across at migration (2026-12-21): a single-premium policy's opening premium was paid in the old
 * system, so billing waives the invoice issuance raised for it. The same mechanics as billing's PolicyEventListener --
 * AFTER_COMMIT, a REQUIRES_NEW transaction, the tenant set and restored.
 */
@Component("billingAccumulationEventListener")
public class AccumulationEventListener {

    private static final Logger log = LoggerFactory.getLogger(AccumulationEventListener.class);

    private final BillingApiImpl billing;
    private final TransactionTemplate requiresNew;

    public AccumulationEventListener(BillingApiImpl billing, PlatformTransactionManager transactionManager) {
        this.billing = billing;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT,
        condition = "{'accumulation.BalanceBroughtAcross'}.contains(#p0.eventType())")
    public void onDomainEvent(DomainEventEnvelope<?> envelope) {
        UUID previous = TenantContext.getOrNull();
        TenantContext.set(envelope.tenantId());
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> p = (Map<String, Object>) envelope.payload();
            requiresNew.executeWithoutResult(status -> billing.waiveOpeningPremiumBroughtAcross(envelope.tenantId(),
                (String) p.get("policyNumber"), (String) p.get("broughtBy")));
        } catch (Exception e) {
            log.error("billing failed to process {} for tenant {}", envelope.eventType(), envelope.tenantId(), e);
            tz.co.nlolo.lifeplatform.ListenerFailures.retryUnlessRefused(e);
        } finally {
            if (previous != null) TenantContext.set(previous); else TenantContext.clear();
        }
    }
}
