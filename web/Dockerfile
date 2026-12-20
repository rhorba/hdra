# Story 6.1: the SPA on unprivileged nginx. Build stage on the build machine's own platform: the output is static files,
# the same for every architecture (building under QEMU for arm64 is slow for nothing; Nuzul hit the 6 h job limit).
FROM --platform=$BUILDPLATFORM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# The placeholder config.js is replaced at container start (docker/40-hdra-config.sh).
RUN npm run build && rm -f dist/config.js

# Runtime: listens on 8080, runs as uid 101.
FROM nginxinc/nginx-unprivileged:1.29-alpine
# Alpine security fixes newer than the base image; a runtime-config dir nginx may write (read-only root in k8s mounts
# an emptyDir here).
USER root
RUN apk upgrade --no-cache && mkdir -p /usr/share/nginx/config && chown 101:101 /usr/share/nginx/config
USER 101
COPY docker/default.conf /etc/nginx/conf.d/default.conf
COPY docker/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --chmod=0555 docker/40-hdra-config.sh /docker-entrypoint.d/40-hdra-config.sh
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
