# Tasks for add-groups-web

## Batch 1: API
- [x] 1.1 Make-admin endpoint, guarded by `membersVersion` — backend — covers: Make an admin (all); authz test
- [x] 1.2 `conversation` frame: event after a stored change, fan-out, node payload — backend — covers: Learning about a change (server side); test on two nodes

## Batch 2: web
- [x] 2.1 API client, frame handling, list refresh, removed-while-open notice — frontend — covers: Learning about a change (client side)
- [x] 2.2 New group in the Start-a-chat dialog — frontend — covers: create in the app
- [x] 2.3 Info panel; AI summaries switch moves into it — frontend — covers: admin panel, member panel, leaving, leaving is not possible, the server refuses

## Batch 3: verify and ship
- [x] 3.1 e2e: create in the UI, added live, removed live, hand over and leave; helpers stop using the API; summary test follows the switch — tester
- [x] 3.2 Browser check: phone, dark mode, keyboard — tester
- [x] 3.3 Docs (system design, security, UX, UI, PRD), spec check, full suites, coverage, Trivy, PR, CI — tester, devops
