# Communications Log
<!-- Tracks key questions, user preferences, handoffs -->
<!-- Format: ### [YYYY-MM-DD HH:MM] PREFERENCE/HANDOFF/QUESTION — Title -->


### [2026-11-30] [UNDERSTAND] — Sprint 0 kickoff ("lets cook")
- Track: Full (new codebase, multi-specialist). Env vars: Sprint 0 uses local compose defaults only.
- Open: Nuzul gate (3.4 not shipped), Spring Boot 3 vs 4 (Nuzul is on 4.1.2), Sprint 0 scope.

### [2026-11-30] [UNDERSTAND] — Story 1.1 Mongo migrations (validators + indexes + integrity tests)
- Track: Standard (data migration → never Quick; docs already exist). Branch feature/1.1-mongo-migrations from merged main.
- Scope: $jsonSchema validators (messages, conversations), 6 indexes (database doc §2), integrity ITs (§4). No new env vars.
- Finding: Mongock dormant (last release 5.5.1, 2025-03), no Spring Data 5 / Boot 4 driver → approach decision needed.

### [2026-11-30] [UNDERSTAND] — Story 1.2 REST: conversations + members
- Track: Standard (API + authz + schema, multi-specialist). No new env vars.
- Scope (system design §REST): POST /conversations (direct|group), GET /conversations, PATCH /conversations/{id}/members.
- Authz (security §4): membership + group ADMIN for member management. Users = Keycloak `sub`.
- Gap found: UX flow 1 "search users by name" needs a user directory; no story owns it.
