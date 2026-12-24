# Load Test: Hdra (story 6.4)

Owner: Test Architect · Runs of 2026-12-23 and 2026-12-24 · Harness: `load/run.sh`, `load/chat.js`, `compose.load.yaml`

## Result
**The target is not met.** The target is 2 000 sockets and 1 000 msg/s with ack p99 < 200 ms and delivery p99 < 500 ms.
One API replica on a laptop now holds 2 000 sockets, but no message rate measured at 2 000 sockets met both latency limits.

| 2 000 sockets, one replica, 1.5 GiB | 100 msg/s | 200 msg/s | 1 000 msg/s | Limit |
|---|---|---|---|---|
| Messages sent in the hold | 5 946 | 11 974 | 299 621 | |
| Acknowledged | all | all | 190 185 | all |
| Lost live deliveries | 0 | 0 | 243 027 ¹ | 0 |
| Out of order, refused, dropped sockets | 0 | 0 | 0 | 0 |
| Ack, median / p99 | 27 / **291 ms** | 55 / **336 ms** | 79 / **139 s** | p99 < 200 ms |
| Delivery, median / p99 | 40 / **608 ms** | 1.19 / **5.88 s** | none in the hold | p99 < 500 ms |
| API memory, highest sample | 1.15 GiB | 1.21 GiB | 1.31 GiB | 1.5 GiB |
| GC overhead at the end | 0.3 % | 0.6 % | 1.8 % | |

¹ Acknowledged, so stored, but not pushed live before the test ended. The script counts ramp messages too.

At 100 msg/s the misses are small. The server's own histograms for that run, ramp included, show 99.4 % of deliveries within 500 ms
and 97.8 % of acks within 200 ms: the PRD's *server-side* delivery limit holds at this rate, the ack limit does not. k6 is stricter,
as it times from the sender's `send` to the recipient's socket.

## What was measured
- Users in 1:1 pairs, one socket each; every recipient answers with a DELIVERED receipt. No groups, media or summaries.
- Sockets open evenly over the ramp and send at once, so the ramp warms the JVM up. Only messages sent in the hold count.
  Ramp / hold: 180 / 60 s at 100 and 200 msg/s, 120 / 300 s at 1 000 msg/s.
- The API runs with production rate limits, memory limit and JVM flags. The one difference: it trusts a throwaway signing key instead of Keycloak.

## What limits it
1. **Heap (fixed).** At 768 Mi the API collapsed during the ramp: live heap rose from 150 to 376 MB of 384, mostly Tomcat's per-socket
   buffers, under a SerialGC the JVM had picked by itself. Now: binary buffer 16 KB → 1 KB (the protocol is text only), G1 set
   explicitly, 1.5 GiB limit, 1 400 Mi request.
2. **Mongo connection pool (open).** At 1 000 msg/s all 100 connections were in use and 1 897 operations waited. Sends and the fan-out
   share the pool, so the fan-out starved: 4 507 messages fanned out against 251 142 acks sent.
3. **Fan-out lag (open).** At 200 msg/s one fan-out call took 26 ms on average (9 ms at 100 msg/s), so the six consumers were about
   85 % busy and records queued: the Kafka lag averaged 1.4 s. About 4 ms of a call was its Mongo read. At 1 000 msg/s a call took
   about 550 ms, nearly all of it waiting for a Mongo connection.
4. **Two durable writes per send (open).** The seq increment and the insert each wait for the journal, one after the other: 31 of
   the 40 ms a send took on average at 100 msg/s, and 137 ms of Mongo time per send at 1 000 msg/s.

The fan-out now has one consumer per Kafka partition (6) instead of one in all. Four warmed-up runs at 200 sockets and 100 msg/s, two per
version, showed **no provable gain**: delivery p99 was 1.98 s and 469 ms before, 252 ms and 1.85 s after.

## How far to trust the numbers
- API, Mongo, Kafka, Redis, SeaweedFS and k6 shared one laptop (i7-1165G7, 8 threads, 10 GB for Docker). At 1 000 msg/s the API used
  2–2.5 cores and Mongo 2.5–3. The cluster's own limit is unknown, and may be higher or lower.
- One run per rate at 2 000 sockets. The spread between equal runs above is large, so differences of a few hundred milliseconds mean little.
- One replica was tested; production runs two. Whether two double the capacity was not measured.

## Next steps, not part of 6.4
- Give the fan-out its own Mongo capacity, or read less per message, then repeat the 200 and 1 000 msg/s runs.
- Run the test against the k3s node with k6 on another machine before quoting any capacity.

## Reproduce
```
(cd api && ./mvnw -q -DskipTests package jib:dockerBuild -Djib.to.image=hdra-api:local)
SOCKETS=2000 RATE=100 RAMP=180 HOLD=60 load/run.sh   # 200: RATE=200
load/run.sh                                          # the full target, about 9 minutes
```
Raw output goes to `load/.out/`, which is not committed. A non-zero exit code means a limit was missed.
