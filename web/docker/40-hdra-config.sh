#!/bin/sh
# Story 6.1: writes /config.js for the SPA (window.__HDRA_CONFIG__) and the Content-Security-Policy snippet from
# HDRA_WEB_* env vars. Exits non-zero (the container does not start) when a required one is missing or any holds a
# character that could break out of the JS string or the nginx header. Same approach as Nuzul's web image.
set -eu

: "${HDRA_WEB_OIDC_AUTHORITY:?HDRA_WEB_OIDC_AUTHORITY is required}"
: "${HDRA_WEB_OIDC_CLIENT_ID:?HDRA_WEB_OIDC_CLIENT_ID is required}"
: "${HDRA_WEB_MEDIA_ORIGIN:?HDRA_WEB_MEDIA_ORIGIN is required}"
HDRA_WEB_API_URL=${HDRA_WEB_API_URL:-}
HDRA_WEB_WS_URL=${HDRA_WEB_WS_URL:-}
# Story 6.2: the CloudFront origin images are read from (signed URLs); empty while views are S3 presigned GETs
HDRA_WEB_CDN_ORIGIN=${HDRA_WEB_CDN_ORIGIN:-}

# Overridable so test-config.sh can run this script outside the image
CONFIG_DIR=${HDRA_CONFIG_DIR:-/usr/share/nginx/config}
NEWLINE='
'

for name in HDRA_WEB_OIDC_AUTHORITY HDRA_WEB_OIDC_CLIENT_ID HDRA_WEB_MEDIA_ORIGIN HDRA_WEB_API_URL HDRA_WEB_WS_URL HDRA_WEB_CDN_ORIGIN; do
  eval "value=\${$name}"
  # grep reads line by line, so an embedded newline would split the value and slip past it
  case "$value" in
    *"$NEWLINE"*)
      echo "40-hdra-config.sh: $name contains a newline" >&2
      exit 1
      ;;
  esac
  if printf '%s' "$value" | grep -q "[[:cntrl:][:space:]\"';\\<>\`]"; then
    echo "40-hdra-config.sh: $name contains a quote, backslash, angle bracket, semicolon, space or control character" >&2
    exit 1
  fi
done

# scheme://host[:port] of a URL with one of the schemes in $2, nothing else (no user info, wildcard); empty if not one
origin_of() {
  printf '%s' "$1" | sed -n -E "s#^(($2)://[A-Za-z0-9.-]+(:[0-9]{1,5})?)([/?\#].*)?\$#\\1#p"
}

AUTHORITY_ORIGIN=$(origin_of "$HDRA_WEB_OIDC_AUTHORITY" 'https?')
if [ -z "$AUTHORITY_ORIGIN" ]; then
  echo "40-hdra-config.sh: HDRA_WEB_OIDC_AUTHORITY must be an http(s) URL with a plain host" >&2
  exit 1
fi
MEDIA_ORIGIN=$(origin_of "$HDRA_WEB_MEDIA_ORIGIN" 'https?')
if [ -z "$MEDIA_ORIGIN" ]; then
  echo "40-hdra-config.sh: HDRA_WEB_MEDIA_ORIGIN must be an http(s) URL with a plain host" >&2
  exit 1
fi
# Only <img> loads come from the CDN (no fetch), so it joins img-src and nothing else; https only (signed URLs)
CDN_ORIGIN=""
if [ -n "$HDRA_WEB_CDN_ORIGIN" ]; then
  CDN_ORIGIN=$(origin_of "$HDRA_WEB_CDN_ORIGIN" 'https')
  [ -n "$CDN_ORIGIN" ] || { echo "40-hdra-config.sh: HDRA_WEB_CDN_ORIGIN must be empty or an https URL with a plain host" >&2; exit 1; }
  CDN_ORIGIN=" $CDN_ORIGIN"
fi

# Empty API / socket URLs mean the page's own origin ('self'); absolute ones add their origin to connect-src.
EXTRA=""
if [ -n "$HDRA_WEB_API_URL" ]; then
  origin=$(origin_of "$HDRA_WEB_API_URL" 'https?')
  [ -n "$origin" ] || { echo "40-hdra-config.sh: HDRA_WEB_API_URL must be empty or an http(s) URL" >&2; exit 1; }
  EXTRA="$EXTRA $origin"
fi
if [ -n "$HDRA_WEB_WS_URL" ]; then
  origin=$(origin_of "$HDRA_WEB_WS_URL" 'wss?')
  [ -n "$origin" ] || { echo "40-hdra-config.sh: HDRA_WEB_WS_URL must be empty or a ws(s) URL" >&2; exit 1; }
  EXTRA="$EXTRA $origin"
fi

printf 'window.__HDRA_CONFIG__ = {"oidcAuthority":"%s","oidcClientId":"%s","apiUrl":"%s","wsUrl":"%s"}\n' \
  "$HDRA_WEB_OIDC_AUTHORITY" "$HDRA_WEB_OIDC_CLIENT_ID" "$HDRA_WEB_API_URL" "$HDRA_WEB_WS_URL" > "$CONFIG_DIR/config.js"
echo "40-hdra-config.sh: wrote $CONFIG_DIR/config.js"

# Media: presigned PUT for uploads on the store's origin; <img> from the store (presigned GET) or the CDN (signed
# URLs, story 6.2); blob: for local previews. No iframe anywhere (no silent-renew frame), so frames are refused both ways.
CSP="default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data: $MEDIA_ORIGIN$CDN_ORIGIN; font-src 'self'"
CSP="$CSP; connect-src 'self' $AUTHORITY_ORIGIN $MEDIA_ORIGIN$EXTRA; frame-src 'none'; frame-ancestors 'none'"
CSP="$CSP; object-src 'none'; base-uri 'self'; form-action 'self' $AUTHORITY_ORIGIN"
printf 'add_header Content-Security-Policy "%s" always;\n' "$CSP" > "$CONFIG_DIR/csp.conf"
echo "40-hdra-config.sh: wrote $CONFIG_DIR/csp.conf"
