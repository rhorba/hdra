# Risk Log
<!-- Tracks risks identified and their mitigations -->
<!-- Format: ### [YYYY-MM-DD HH:MM] SECURITY/PERFORMANCE/DEPENDENCY — Title -->


### [2026-11-30] [EXECUTE] — Mongock on Spring Boot 4
- Story 1.1 plans Mongock migrations; Boot 4 support unverified. Check before Sprint 1; fallback = small hand-rolled migration runner on MongoTemplate.
- Likelihood: medium · Impact: low
- [2026-11-30] Materialised: no Mongock driver for Boot 4 / Spring Data 5 (last release 2025-03). See decisions.md for 1.1.

### [2026-12-01] Member ids are not checked against real users until story 3.0
- 🟢 choice for 1.2: any well-formed id can be added to a group or DIRECT. Impact low (no data leak; a typo creates an orphan member). Mitigation: story 3.0 user directory.

### [2026-12-01] OCI LB timeout risk does not apply today
- No OCI load balancer exists; WebSockets reach Traefik on the node directly. The spike measures Traefik + OCI conntrack instead; devops doc's "LB idle timeout ≥ 120 s" note to be corrected with spike results.

### [2026-12-01] [CLOSED] WebSocket idle timeouts behind Traefik on k3s
- Spike 0.4 passed: 10 min with 25 s pings and 10 min fully idle, no drop. Re-run if a load balancer is added.

### [2026-12-02] [RISK] — Anonymous socket flood (from 1.3 quality review, L5)
- Unauthenticated sockets live up to 5 s each with no per-IP or global cap; a flood can exhaust Tomcat maxConnections and starve REST.
- Mitigation: per-IP handshake limit with Bucket4j in story 4.3. Severity: low until public exposure.
