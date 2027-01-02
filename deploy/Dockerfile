# syntax=docker/dockerfile:1

ARG BUN_VERSION=1.4.5

FROM --platform=$BUILDPLATFORM oven/bun:${BUN_VERSION}-alpine AS manifests
WORKDIR /app
ENV HUSKY=0
COPY package.json bun.lock ./
COPY apps/server/package.json apps/server/package.json
COPY apps/page/package.json apps/page/package.json
COPY tests/e2e/package.json tests/e2e/package.json

FROM manifests AS page
RUN bun install --frozen-lockfile --ignore-scripts --filter @telesim/page --filter @telesim/server
COPY tsconfig.json ./
COPY apps apps
RUN bun run build

# Runs on the build platform; only the library for Telegram calls is native.
FROM manifests AS dependencies
ARG TARGETARCH
RUN bun install --frozen-lockfile --ignore-scripts --production --filter @telesim/server \
  --os linux --cpu "$([ "$TARGETARCH" = amd64 ] && echo x64 || echo "$TARGETARCH")"

FROM oven/bun:${BUN_VERSION}-alpine
LABEL org.opencontainers.image.licenses="PolyForm-Noncommercial-1.0.0"
WORKDIR /app
ENV NODE_ENV=production DATA_DIR=/data PAGE_DIR=/app/page PORT=8787
RUN mkdir -p /data && chown bun:bun /data

COPY --from=dependencies /app/node_modules node_modules
COPY --from=dependencies /app/apps/server/node_modules apps/server/node_modules
COPY --from=page /app/apps/page/dist page
COPY package.json tsconfig.json LICENSE NOTICE THIRD_PARTY_NOTICES.md ./
COPY apps/server apps/server

USER bun
VOLUME /data
EXPOSE 8787
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -q -O /dev/null "http://127.0.0.1:${PORT}/healthz" || exit 1
CMD ["bun", "apps/server/src/index.ts"]
