/**
 * Catch-up summary behind AiSummaryPort (ADR-6, story 5.2): {@code POST /api/v1/conversations/{id}/summary}. Reads
 * the unread window only through messaging's public {@link ma.hdra.messaging.CatchUp}, gated by the {@code ai-summary}
 * flag, a daily per-user quota in Redis, and a circuit breaker and time limit around the provider. Nothing is stored.
 */
package ma.hdra.ai;
