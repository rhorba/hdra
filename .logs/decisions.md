# Decision Log
<!-- Tracks architecture decisions, approach selections, tool choices -->
<!-- Format: ### [YYYY-MM-DD HH:MM] ARCHITECTURE/APPROACH/TOOL — Title -->


### [2026-11-16] [BRAINSTORM] Scope and stack (shared gate with nuzul)
Owner picked 🟡 Balanced; chat UI React + TS. Key design choices: MongoDB per-conversation log + device cursors,
raw WebSocket protocol (not STOMP), Kafka→Redis node channels for fan-out, server-side envelope encryption (not E2E — conflicts with AI summary).
