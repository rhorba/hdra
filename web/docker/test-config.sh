#!/bin/sh
# Story 6.1: checks 40-hdra-config.sh without Docker: what it writes and the inputs it must refuse.
# Run from anywhere: sh web/docker/test-config.sh
set -u

SCRIPT="$(dirname "$0")/40-hdra-config.sh"
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
FAILED=0

# run AUTHORITY MEDIA [API] [WS] [CDN] -> exit status of the script, output files in $OUT
run() {
  rm -f "$OUT"/*
  HDRA_CONFIG_DIR="$OUT" HDRA_WEB_OIDC_AUTHORITY="$1" HDRA_WEB_OIDC_CLIENT_ID=hdra-web HDRA_WEB_MEDIA_ORIGIN="$2" \
    HDRA_WEB_API_URL="${3:-}" HDRA_WEB_WS_URL="${4:-}" HDRA_WEB_CDN_ORIGIN="${5:-}" sh "$SCRIPT" >/dev/null 2>&1
}

fail() {
  echo "FAIL: $*"
  FAILED=1
}

has() {
  grep -qF -- "$2" "$OUT/$1" || fail "$1 lacks: $2"
}

if run "https://auth.nuzul.example/realms/hdra" "https://media.hdra.example"; then
  has config.js 'window.__HDRA_CONFIG__ = {"oidcAuthority":"https://auth.nuzul.example/realms/hdra","oidcClientId":"hdra-web","apiUrl":"","wsUrl":""}'
  has csp.conf "default-src 'self'; script-src 'self'; style-src 'self';"
  has csp.conf "img-src 'self' blob: data: https://media.hdra.example;"
  has csp.conf "connect-src 'self' https://auth.nuzul.example https://media.hdra.example;"
  has csp.conf "frame-src 'none'; frame-ancestors 'none'"
  has csp.conf "form-action 'self' https://auth.nuzul.example\" always;"
else
  fail "valid production settings were refused"
fi

if run "http://localhost:8181/realms/hdra" "http://localhost:8333" "https://api.example/v" "wss://ws.example:8443/ws"; then
  has csp.conf "connect-src 'self' http://localhost:8181 http://localhost:8333 https://api.example wss://ws.example:8443;"
else
  fail "absolute API and socket URLs were refused"
fi

if run "https://auth.nuzul.example/realms/hdra" "https://media.hdra.example" "" "" "https://d111.cloudfront.net/"; then
  has csp.conf "img-src 'self' blob: data: https://media.hdra.example https://d111.cloudfront.net;"
  has csp.conf "connect-src 'self' https://auth.nuzul.example https://media.hdra.example;"
else
  fail "a CDN origin was refused"
fi
run "https://auth.example/realms/hdra" "https://media.example" "" "" "http://d111.cloudfront.net" && fail "http CDN origin accepted"
run "https://auth.example/realms/hdra" "https://media.example" "" "" "https://d111.cloudfront.net;x" && fail "CDN origin with a semicolon accepted"

for bad in \
  "https://auth.example/realms/hdra\"" \
  "https://auth.example/realms/hdra;" \
  "https://auth.example/realms/hdra x" \
  "https://auth.example/</script>" \
  "javascript:alert(1)" \
  "https://*.example" \
  "https://user@auth.example/realms/hdra"; do
  run "$bad" "https://media.hdra.example" && fail "authority accepted: $bad"
done
run "https://auth.example/realms/hdra" "ftp://media.example" && fail "non-http media origin accepted"
run "https://auth.example/realms/hdra" "https://media.example" "https://api.example" "https://ws.example" && fail "http socket URL accepted"
run "https://auth.example/realms/hdra" "https://media.example" "/api" && fail "relative API URL accepted"
HDRA_CONFIG_DIR="$OUT" HDRA_WEB_OIDC_CLIENT_ID=x HDRA_WEB_MEDIA_ORIGIN=https://m.example sh "$SCRIPT" >/dev/null 2>&1 \
  && fail "missing authority accepted"

[ "$FAILED" -eq 0 ] && echo "test-config.sh: all checks passed"
exit "$FAILED"
