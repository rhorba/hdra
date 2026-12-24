#!/usr/bin/env bash
# Load test (story 6.4): fresh stack, k6 at the target, server metrics and container CPU/memory beside it, stack removed.
#   (cd api && ./mvnw -q -DskipTests package jib:dockerBuild -Djib.to.image=hdra-api:local)
#   load/run.sh                                        # 2 000 sockets, 1 000 msg/s, 2 min ramp, 5 min hold
#   SOCKETS=20 RATE=10 RAMP=10 HOLD=20 load/run.sh     # smoke
#   PROFILE=1 load/run.sh                              # also a JFR recording with a heap histogram every 30 s
#                                                      # (load/.out/jfr/) and the GC log (in app.log)
# Exit code: k6's (0 = every threshold met). Results in load/.out/.
set -euo pipefail
cd "$(dirname "$0")/.."
export SOCKETS="${SOCKETS:-2000}" RATE="${RATE:-1000}" RAMP="${RAMP:-120}" HOLD="${HOLD:-300}"
HDRA_MASTER_KEY="$(openssl rand -base64 32)"
export HDRA_MASTER_KEY
export MSYS_NO_PATHCONV=1 MSYS2_ENV_CONV_EXCL=PROFILE_OPTS # Git Bash: keep /tmp a container path
export PROFILE_OPTS="${PROFILE:+-XX:StartFlightRecording=filename=/tmp/app.jfr,settings=profile,dumponexit=true,jdk.ObjectCount#enabled=true,jdk.ObjectCount#period=30s -Xlog:gc*=info:stdout}"
dc() { docker compose -f compose.yaml -f compose.load.yaml --profile app "$@"; }
sampler=
watchdog=
cleanup() {
  for job in $sampler $watchdog; do kill "$job" 2>/dev/null || true; done
  dc --profile load down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

mkdir -p load/.out
rm -rf load/.out/{k6.txt,stats.txt,prometheus.txt,app.log,jfr}
node load/tokens.mjs "$SOCKETS"
dc up -d --wait mongo redis kafka seaweedfs jwks app
port="$(dc port app 8080 | sed 's/.*://')"
for i in $(seq 1 60); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:$port/actuator/health/readiness" || true)" = 200 ] && break
  [ "$i" -lt 60 ] || { echo "API did not come up"; dc logs app | tail -50; exit 1; }
  sleep 2
done

while true; do
  date +%T
  docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' | grep hdra-load || true
  sleep 10
done >load/.out/stats.txt &
sampler=$!

# Server-side view (msg_ack_latency, msg_delivery_latency, fanout_lag buckets); it includes the ramp.
scrape() { curl -s -m 20 "http://localhost:$port/actuator/prometheus" >load/.out/prometheus.txt || true; }

# An overloaded API may never answer the close handshake, and k6 then waits for ever, without its summary. Once k6 has
# run out of time, keep the server's numbers and take the API away: the sockets end and k6 reports.
(
  until grep -qs "iteration was interrupted" load/.out/k6.txt; do sleep 5; done
  scrape
  dc kill app
) >/dev/null 2>&1 &
watchdog=$!

status=0
dc --profile load run --rm -T k6 2>&1 | tee load/.out/k6.txt | grep -v "was stopped because" || status=$?
if kill "$watchdog" 2>/dev/null; then scrape; fi
dc logs --no-color app >load/.out/app.log 2>&1 || true
if [ -n "${PROFILE:-}" ]; then
  dc stop app >/dev/null 2>&1 || true
  # All of /tmp: a killed JVM writes no app.jfr, but its finished chunks are still in the JFR repository there.
  dc cp app:/tmp load/.out/jfr || echo "no JFR recording"
fi
exit "$status"
