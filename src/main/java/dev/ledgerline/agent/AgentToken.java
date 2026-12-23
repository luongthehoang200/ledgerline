package dev.ledgerline.agent;

import java.time.Instant;

/** Permission for an AI agent to spend, limited to one shop, one currency, an amount and a time. */
public record AgentToken(
        String id,
        String walletId,
        String merchantId,
        String currency,
        long maxAmount,
        long used,
        Long askMeAbove,
        Instant expiresAt,
        Instant revokedAt) {

    long left() {
        return maxAmount - used;
    }
}
