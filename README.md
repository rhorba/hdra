# Hdra · هضرة

[![CI](https://github.com/rhorba/hdra/actions/workflows/ci.yml/badge.svg)](https://github.com/rhorba/hdra/actions/workflows/ci.yml)

A real-time chat platform in the shape of WhatsApp: 1:1 and group conversations, delivery and read receipts, presence,
multi-device, offline sync, media, and an AI catch-up summary. *Hdra* is Moroccan Darija for "talk".

**Status:** v1.0.0. The chat works on the local stack, with two API replicas. Not deployed yet: there is no public demo, the load
target is not met, and presence and typing are API only (groups reached the web app after v1.0.0). What is open: [`docs/release-notes-v1.0.0.md`](docs/release-notes-v1.0.0.md).

## Stack

Java 21 · Spring Boot 4 (Spring Modulith, raw WebSocket, virtual threads) · MongoDB 7 (replica set) · Redis · Kafka ·
Keycloak · React 19 + TypeScript + Vite + Tailwind · Testcontainers · GitHub Actions + SonarCloud + Trivy.

## Architecture

```mermaid
flowchart TB
    spa["React SPA<br/>IndexedDB cache + pending-send queue"]
    ingress["Ingress (Traefik on k3s)<br/>no sticky sessions"]
    subgraph app["hdra-app × N — modular monolith, every replica runs every module"]
        direction LR
        gateway["gateway<br/>WebSocket sessions"]
        messaging["messaging<br/>seq · dedupe · persist · ack"]
        fanout["fanout<br/>Kafka → node:{id}"]
        receipts["receipts<br/>$max cursors"]
        presence["presence<br/>Redis"]
        media["media"]
        ai["ai<br/>catch-up summary"]
        jobs["jobs<br/>cleanup"]
    end
    mongo[("MongoDB<br/>replica set")]
    redis[("Redis<br/>presence · routing · pub/sub")]
    kafka[["Kafka<br/>chat.messages keyed by conversationId"]]
    s3[("S3 + CloudFront")]
    kc["Keycloak (OIDC)"]

    spa -- "wss:// frames" --> ingress
    spa -- "https:// REST, sync" --> ingress
    ingress --> app
    app --> mongo
    app --> redis
    app --> kafka
    app --> s3
    spa -. "login (PKCE)" .-> kc
    app -. "JWKS" .-> kc
```

How one message travels: the phone sends `send {clientMsgId}` → the receiving node assigns the next `seq` and
membership check in one atomic Mongo update, stores the encrypted body and **acks** → publishes to Kafka → a fan-out
consumer looks up the recipients' online devices in Redis and publishes to each owning node's `node:{id}` channel →
those nodes push the frame. Offline devices catch up with `sync` from their per-device cursor; a seq gap triggers the
same repair.

## Design in five steps

The full write-up is [`docs/system-design-hdra.md`](docs/system-design-hdra.md).

1. **Requirements.** 1:1 and groups up to 256, receipts, presence, multi-device, offline sync, media, AI summary.
   Targets: ack p99 < 200 ms, no lost or reordered messages after an acknowledgement.
2. **Data and API.** One append-only log per conversation with a server-assigned `seq` (`$inc`), per-device cursors
   advanced with `$max`, dedupe on `clientMsgId`. A typed JSON frame protocol over `/ws` plus REST under `/api/v1`.
3. **Architecture.** A horizontally scaled modular monolith; Kafka gives durable, per-conversation-ordered fan-out
   input and Redis pub/sub gives the last hop to whichever node holds the socket.
4. **Scale and reliability.** At-least-once delivery + dedupe + seq gap repair; Bucket4j rate limits; envelope
   encryption at rest; sharding by hashed `conversationId`; OpenTelemetry traces through Kafka headers.
5. **Trade-offs.** MongoDB over Cassandra, server-side encryption over Signal E2E (it would rule out the AI summary),
   Kafka → Redis over node-to-node gRPC, a monolith before separate gateway services.

## Run it locally

Prerequisites: Docker, Java 21, Node 22.

```bash
docker compose up -d                       # Mongo (rs0), Redis, Kafka, Keycloak
cd api && ./mvnw spring-boot:run           # API on :8080, defaults match compose (see .env.example)
cd web && npm ci && npm run dev            # SPA on :5173
```

The dev server proxies `/api` and `/ws` to `HDRA_API_TARGET` (default `http://localhost:8080`; set it in the shell to
point at a compose replica). Client settings are in `web/.env.example`.

Two API replicas, to exercise cross-node behaviour:

```bash
(cd api && ./mvnw -q jib:dockerBuild -Djib.to.image=hdra-api:local)
docker compose --profile app up -d --scale app=2
docker ps --filter name=hdra-app           # each replica gets its own host port
```

Keycloak: http://localhost:8181 (admin/admin). Test users `amina@hdra.local` / `amina` and `youssef@hdra.local` / `youssef`.
Host ports are offset from the sibling project Nuzul (Redis 6380, Kafka 9094, Keycloak 8181) so both stacks run together.

## Tests

```bash
cd api && ./mvnw verify        # unit + Testcontainers ITs, JaCoCo gate ≥ 80 %
cd web && npm run lint && npm run test:coverage
cd web && npm run e2e          # Playwright, needs the stack above
```

The cross-node e2e needs both replicas: set `HDRA_API_TARGET` and `HDRA_API_TARGET_2` to their URLs
(`http://localhost:<port>`). Without them it is skipped locally; in CI it fails.

## Docs

PRD · system design · architecture · security · database · UX · UI · test strategy · DevOps · stories — all in [`docs/`](docs/).
