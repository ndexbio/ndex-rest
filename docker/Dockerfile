# ── Runtime base ──────────────
FROM tomcat:10.1-jdk17-temurin-jammy AS runtime-base

ARG KEYCLOAK_VERSION=26.1.0
ARG SOLR_VERSION=9.6.1
ARG POSTGRES_VERSION=16
ARG MAILHOG_VERSION=1.0.1
ENV PATH="/usr/lib/postgresql/${POSTGRES_VERSION}/bin:${PATH}"

# ── Service accounts, with fixed ids ──────────────────────────────────────────
# The postgres and solr accounts own the data in /apps/postgres/data and /apps/solr/data, which
# live on a volume that outlasts the image. A deployment is upgraded by starting a new image on
# the old volume, so these ids must stay what the released images have: postgres 101:102 and
# solr 999:999 (read from the 3.0.4, 3.0.6 and 3.0.9 images).
#
# They are created here, before any package is installed, and with explicit ids; please keep both.
# Left to the packages, the ids are whatever is free when each package is set up, and that changed
# without any change to this file: postgresql-common 297 began to pull in systemd and to create
# postgres as 999:999. PostgreSQL in such an image cannot read a released image's data directory,
# and start.sh then reports the data as corrupt (issue #238). The postgresql packages and the Solr
# step below find the accounts already present and leave them alone.
#
# If the base image ever takes one of these ids, this step fails. That is intended: change the
# base image or free the id, do not change the numbers.
RUN groupadd --system --gid 102 postgres \
    && useradd --system --uid 101 --gid postgres --home-dir /var/lib/postgresql \
               --shell /bin/bash --comment "PostgreSQL administrator" postgres \
    && groupadd --system --gid 999 solr \
    && useradd --system --uid 999 --gid solr --home-dir /opt/solr --shell /sbin/nologin solr

# ── System packages ───────────────────────────────────────────────────────────
# postgresql-${POSTGRES_VERSION}  — Postgres server
# supervisor gosu                 — process manager, privilege drop
# curl jq openssl unzip           — used by start.sh and Dockerfile RUN steps
# apache2-utils                   — htpasswd for bcrypt hashes (MailHog, Solr auth)
RUN apt-get update \
    && apt-get install -y --no-install-recommends gnupg curl \
    && curl -fsSL https://www.postgresql.org/media/keys/ACCC4CF8.asc \
        | gpg --dearmor -o /usr/share/keyrings/postgresql-keyring.gpg \
    && echo "deb [signed-by=/usr/share/keyrings/postgresql-keyring.gpg] https://apt.postgresql.org/pub/repos/apt/ jammy-pgdg main" \
        > /etc/apt/sources.list.d/pgdg.list \
    && curl -fsSL https://deb.nodesource.com/gpgkey/nodesource-repo.gpg.key \
        | gpg --dearmor -o /usr/share/keyrings/nodesource.gpg \
    && echo "deb [signed-by=/usr/share/keyrings/nodesource.gpg] https://deb.nodesource.com/node_20.x nodistro main" \
        > /etc/apt/sources.list.d/nodesource.list \
    && apt-get update \
    && apt-get install -y --no-install-recommends \
       postgresql-${POSTGRES_VERSION} postgresql-client-${POSTGRES_VERSION} \
       supervisor gosu \
       jq openssl unzip \
       apache2-utils \
       nodejs \
    && rm -rf /var/lib/apt/lists/*

# ── Keycloak ──────────────────────────────────────────────────────────────────
RUN curl -fsSL \
      "https://github.com/keycloak/keycloak/releases/download/${KEYCLOAK_VERSION}/keycloak-${KEYCLOAK_VERSION}.zip" \
      -o /tmp/keycloak.zip \
    && unzip -q /tmp/keycloak.zip -d /opt \
    && mv "/opt/keycloak-${KEYCLOAK_VERSION}" /opt/keycloak \
    && rm /tmp/keycloak.zip

# ── Solr ──────────────────────────────────────────────────────────────────────
RUN curl -fsSL \
      "https://archive.apache.org/dist/solr/solr/${SOLR_VERSION}/solr-${SOLR_VERSION}.tgz" \
      -o /tmp/solr.tgz \
    && tar -xzf /tmp/solr.tgz -C /opt \
    && mv "/opt/solr-${SOLR_VERSION}" /opt/solr \
    && rm /tmp/solr.tgz \
    && chown -R solr:solr /opt/solr

# ── MailHog ───────────────────────────────────────────────────────────────────
RUN curl -fsSL \
      "https://github.com/mailhog/MailHog/releases/download/v${MAILHOG_VERSION}/MailHog_linux_amd64" \
      -o /usr/local/bin/mailhog \
    && chmod +x /usr/local/bin/mailhog

# ── Remove Tomcat default webapps (security hygiene) ─────────────────────────
RUN rm -rf /usr/local/tomcat/webapps/*

# ── Tomcat JULI logging → stdout/stderr (visible via docker logs) ─────────────
COPY docker/conf/tomcat-logging.properties /usr/local/tomcat/conf/logging.properties

# ── Solr configsets (canonical source: src/main/resources/solr/) ─────────────
# NDEx passes configset names to the remote Solr HTTP API; Solr reads them from its own
# filesystem at $SOLR_HOME/configsets/. These files are not bundled in the WAR at runtime —
# COPY from source directly keeps src/main/resources/solr/ as the single source of truth.
COPY src/main/resources/solr/ /opt/ndex-install/solr-configsets/

# ── SQL schema files (init-postgres.sh applies these at first boot) ───────────
COPY src/main/resources/postgresql/ /opt/ndex-install/sql/

COPY docker/scripts/init-postgres.sh /usr/local/bin/init-postgres.sh
RUN chmod +x /usr/local/bin/init-postgres.sh

# ── Build-time defaults (/opt/defaults/<svc>/config/) ───────────────────────
# Stored under /opt/defaults/ (not /apps/) so a volume mount to /apps/ does not
# wipe out these baked-in defaults. Operational /apps/<svc>/config/ and
# /apps/<svc>/data/ start empty; start.sh seeds them on first run.
COPY docker/apps/ndex/default/config/      /opt/defaults/ndex/config/
COPY docker/apps/postgres/default/config/  /opt/defaults/postgres/config/
COPY docker/apps/keycloak/default/config/  /opt/defaults/keycloak/config/
COPY docker/apps/solr/default/config/      /opt/defaults/solr/config/
COPY docker/apps/mailhog/default/config/   /opt/defaults/mailhog/config/

# ── Capture KC distribution keycloak.conf as the clean default ────────────────
# Copied verbatim — no NDEx settings. start.sh appends NDEx deployment settings
# at container runtime. Tied to the installed KC version; rebuild to pick up changes.
RUN cp /opt/keycloak/conf/keycloak.conf /opt/defaults/keycloak/config/keycloak.conf

# ── Operational config and data directories (empty; populated at runtime) ─────
RUN mkdir -p \
        /apps/ndex/config \
        /apps/ndex/data \
        /apps/postgres/config \
        /apps/postgres/data \
        /apps/keycloak/config \
        /apps/keycloak/data \
        /apps/solr/config \
        /apps/solr/data \
        /apps/mailhog/config \
    && chown postgres:postgres /apps/postgres/data /apps/postgres/config \
    && chown -R solr:solr /apps/solr/data /apps/solr/config /opt/defaults/solr

# ── Per-service supervisord snippets ─────────────────────────────────────────
COPY docker/supervisord/ /opt/ndex-supervisord/

# ── Startup script ────────────────────────────────────────────────────────────
COPY docker/scripts/start.sh /usr/local/bin/start.sh
RUN chmod +x /usr/local/bin/start.sh

COPY docker/scripts/schema_upgrade.sh /usr/local/bin/schema_upgrade.sh
RUN chmod +x /usr/local/bin/schema_upgrade.sh

# ── Trash retention ───────────────────────────────────────────────────────────
# Nothing in the container runs this by itself: a scheduler on the host does, e.g. cron with
# `docker exec <container> purge-expired-trash.sh`. See docker/RUNBOOK.md, "Trash retention".
COPY docker/scripts/purge-expired-trash.sh /usr/local/bin/purge-expired-trash.sh
RUN chmod +x /usr/local/bin/purge-expired-trash.sh

# ── Image metadata ────────────────────────────────────────────────────────────
EXPOSE 8085 1025 8025 5432 8983 9000

# ── Stage 2: Build NDEx WAR ───────────────────────────────────────────────────
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /build
COPY pom.xml .
COPY src/ src/
ARG NDEX_COMMIT_HASH=docker
RUN --mount=type=cache,target=/root/.m2 \
    mvn install -DskipTests -DbuildNumber=${NDEX_COMMIT_HASH}

# ── Stage 3: Deploy image ─────────────────────────────────────────────────────
FROM runtime-base AS deploy
COPY --from=builder /build/target/ndexbio-rest.war /usr/local/tomcat/webapps/ROOT.war
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/start.sh"]
