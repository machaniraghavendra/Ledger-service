package com.acme.ledger.util;

import com.acme.ledger.service.WebhookService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodically retries webhook notifications that were stored but not yet turned into journal entries. */
@Component
@ConditionalOnProperty(name = "webhook.replay.enabled", havingValue = "true", matchIfMissing = true)
public class WebhookReplayJob {

    private final WebhookService webhooks;

    public WebhookReplayJob(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @Scheduled(initialDelayString = "${webhook.replay.interval-ms}", fixedDelayString = "${webhook.replay.interval-ms}")
    public void run() {
        try {
            webhooks.replayPending();
        } catch (Exception e) {
            // e.g. database still down: try again at the next tick
        }
    }
}
