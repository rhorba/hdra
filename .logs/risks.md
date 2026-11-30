# Risk Log
<!-- Tracks risks identified and their mitigations -->
<!-- Format: ### [YYYY-MM-DD HH:MM] SECURITY/PERFORMANCE/DEPENDENCY — Title -->


### [2026-11-30] [EXECUTE] — Mongock on Spring Boot 4
- Story 1.1 plans Mongock migrations; Boot 4 support unverified. Check before Sprint 1; fallback = small hand-rolled migration runner on MongoTemplate.
- Likelihood: medium · Impact: low
- [2026-11-30] Materialised: no Mongock driver for Boot 4 / Spring Data 5 (last release 2025-03). See decisions.md for 1.1.
