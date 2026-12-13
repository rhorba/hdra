/**
 * Per-user rate limits (story 4.3): {@link ma.hdra.shared.ratelimit.RateLimiter} keeps one Bucket4j bucket per named
 * limit ("scope") and user in Redis, so the allowance is global across nodes, and falls back to per-node buckets while
 * Redis is unreachable.
 */
@org.springframework.modulith.NamedInterface("ratelimit")
package ma.hdra.shared.ratelimit;
