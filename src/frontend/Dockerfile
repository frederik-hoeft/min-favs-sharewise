# The build stage resolves exactly the checked-in npm lockfile.
FROM node:24-trixie-slim AS builder
WORKDIR /app
ENV NEXT_TELEMETRY_DISABLED=1
COPY package.json package-lock.json .npmrc ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build:static

# Only exported HTML/assets are shipped; Node and node_modules remain in builder.
FROM nginx:1.31.11-trixie AS runtime
ARG BUILD_VERSION=dev
ARG VCS_REF=unknown
LABEL org.opencontainers.image.title="ShareWise frontend" \
      org.opencontainers.image.version="${BUILD_VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}"
# Only the approved configuration variables are substituted; Nginx variables
# such as $request_uri and $remote_addr remain evaluated per request.
ENV NGINX_ENVSUBST_FILTER="^SHAREWISE_"
COPY nginx/production.conf.template /etc/nginx/templates/default.conf.template
# The official entrypoint sources executable .envsh hooks, preserving exported
# defaults for its later Nginx template substitution hook.
COPY nginx/15-configure-sharewise.envsh /docker-entrypoint.d/15-configure-sharewise.envsh
RUN chmod +x /docker-entrypoint.d/15-configure-sharewise.envsh \
    && mkdir -p /etc/nginx/tls
COPY --from=builder /app/.next-export /usr/share/nginx/html
EXPOSE 80 443
# The health endpoint binds to loopback only, independent of public DNS/TLS.
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD curl -fsS -o /dev/null http://127.0.0.1:8081/health || exit 1

# Cluster edge terminates TLS and routes /api. This stage serves the export only.
FROM nginx:1.31.11-trixie AS static
ARG BUILD_VERSION=dev
ARG VCS_REF=unknown
LABEL org.opencontainers.image.title="ShareWise frontend static" \
      org.opencontainers.image.version="${BUILD_VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}"
COPY nginx/static.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/.next-export /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD curl -fsS -o /dev/null http://127.0.0.1:8081/health || exit 1

# Default image remains the Compose TLS runtime.
FROM runtime
