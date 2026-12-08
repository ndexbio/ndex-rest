# NDEX Monolithic deployment (all services in one container)

The `ndexbio/ndex-rest` image is a multi-platform manifest supporting **linux/amd64** and **linux/arm64** — Docker pulls the correct variant automatically. Images built locally with `make docker` are single-platform for the host's native architecture.

## Ephemeral (data lost on container removal)

```bash
docker run -d \
  --name ndex \
  -p 8080:8080 \
  -p 8085:8085 \
  -p 8025:8025 \
  -p 8983:8983 \
  -p 5432:5432 \
  ndexbio/ndex-rest \
  --ndex --postgres --keycloak --solr --mailhog
```

> **Startup feedback**: while services initialize, the container prints `NDEx Container initializing...  (Xs)` to the console every 3 seconds. The `NDEx Deploy Container Ready!` banner (with service URLs) only appears once all enabled services have reached the `RUNNING` state. Wait for that banner before hitting API endpoints.

All services state is ephemeral by default since the services store data on internal container file system, which means all service level data is gone when container is deleted. Unless bind-mounts to host directories were used, then those paths are unaffected by container removal since they reside outside of container.

## Persistent (data survives container removal)

Bind-mount host directories at the paths you want to persist. Mount only what you need — each path is independent:

```bash
docker run -d \
  --name ndex \
  -p 8080:8080 \
  -p 8085:8085 \
  -p 8025:8025 \
  -p 8983:8983 \
  -p 5432:5432 \
  -v /host/path/ndex-config:/apps/ndex/config \
  -v /host/path/ndex-data:/apps/ndex/data \
  -v /host/path/postgres-config:/apps/postgres/config \
  -v /host/path/postgres-data:/apps/postgres/data \
  -v /host/path/keycloak-config:/apps/keycloak/config \
  -v /host/path/keycloak-data:/apps/keycloak/data \
  -v /host/path/solr-config:/apps/solr/config \
  -v /host/path/solr-data:/apps/solr/data \
  -v /host/path/mailhog-config:/apps/mailhog/config \
  ndexbio/ndex-rest \
  --ndex --postgres --keycloak --solr --mailhog
```

No Docker-managed volumes are created. Each `-v` flag routes directly to your host filesystem. Persistence is entirely at your discretion — omit any `-v` flag to let that service's state remain ephemeral.

---

## Stopping the Container

**Graceful stop (container preserved):**
```bash
docker stop ndex
```

**Force Stop and remove (container is deleted):**
```bash
docker rm -f ndex
```

# NDEx on Kubernetes with Helm

The full NDEx monolithic stack is deployed with the Helm chart `ndex-rest-helm`, which is published as an OCI artifact on Docker Hub at `oci://registry-1.docker.io/ndexbio/ndex-rest-helm`. Helm installs it straight from there: you don't need `helm repo add` or a login. The chart's versions are the tags of [`ndexbio/ndex-rest-helm`](https://hub.docker.com/r/ndexbio/ndex-rest-helm/tags). Each chart's `appVersion` is the `ndexbio/ndex-rest` image it deploys. [The chart's README](ndex-rest-helm/README.md) describes every value.

## Prerequisites

- Helm 3.8 or later, or Helm 4, and `kubectl`
- A default StorageClass that provisions volumes dynamically. If the cluster has none, set `storage.className`.
- 512 GiB for the volume (`storage.size`)

## Get the chart

```bash
CHART=oci://registry-1.docker.io/ndexbio/ndex-rest-helm
helm show chart  $CHART --version <chart version>   # its appVersion is the image
helm show values $CHART --version <chart version>   # every setting
```

To build the chart from this repository instead, run `make helm-package`. It writes `dist/ndex-rest-helm-<chart version>.tgz`, and you can use that file wherever these steps use `$CHART`.

## Deploy

```bash
helm install ndex $CHART --version <chart version> -n ndex --create-namespace [-f values.yaml]
```

Everything is named after the release, `ndex`:

- the Deployment `ndex`;
- the PersistentVolumeClaim `ndex-pvc`, mounted on `/apps`;
- the Services `ndex` (port 8080) and `ndex-keycloak` (port 8085).

An init container creates the following directories on the volume before the main container starts:

```
/apps/
├── ndex/config      ndex/data
├── postgres/config  postgres/data
├── keycloak/config  keycloak/data
├── solr/config      solr/data
└── mailhog/config
```

On first boot, default configs are copied from the image into each `/apps/<svc>/config/` directory, the same as with `docker run`.

## Verify

```bash
kubectl -n ndex rollout status deploy/ndex
kubectl -n ndex port-forward svc/ndex 8080:8080 &
kubectl -n ndex port-forward svc/ndex-keycloak 8085:8085 &
curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/v2/network
# Expect: 200
```

Keycloak issues its tokens as `http://localhost:8085`, so logging in needs both port-forwards. The first start takes a few minutes. Wait for `NDEx Deploy Container Ready!` in `kubectl -n ndex logs deploy/ndex` before querying the API.

## Upgrade

```bash
helm upgrade ndex $CHART --version <new chart version> -n ndex [-f values.yaml]
```

All state is on one ReadWriteOnce volume, so the pod is replaced rather than rolled, which causes a short outage. To run an image other than the chart's `appVersion`, set `image.tag`. To track `latest`, use `--set image.tag=latest --set image.pullPolicy=Always`.

> **Never run an image older than the last one the volume ran.** The database schema upgrade only moves forward. An older image changes nothing and runs against the newer schema without any warning.

## Move an install made with `kubectl apply` to Helm

An install made with `kubectl apply` keeps its data on the PVC `ndex-pvc`. The chart mounts that PVC through `storage.existingClaim`, and it has to be installed in the PVC's namespace.

1. Find the PVC's namespace (usually `default`):
   ```bash
   kubectl get pvc -A | grep ndex-pvc
   ```
2. In that namespace, delete the old Deployment and Services. The PVC and its data stay:
   ```bash
   kubectl -n <namespace> delete deploy/ndex svc/ndex svc/keycloak
   ```
3. Install the chart in the same namespace, on that PVC:
   ```bash
   helm install ndex $CHART --version <chart version> -n <namespace> --set storage.existingClaim=ndex-pvc
   ```
   If the old Deployment ran an image newer than the chart's `appVersion`, such as `latest`, also pass `--set image.tag=<that version or newer>`.
4. Point anything that referred to the Service `keycloak`, such as your own Ingress, at `ndex-keycloak`.

## Teardown

```bash
helm uninstall ndex -n ndex
```

The PVC `ndex-pvc` and its data are **kept**. To delete the data as well, run `kubectl -n ndex delete pvc ndex-pvc` after the uninstall.

---

# NDEx on Podman

Podman runs the same deployment from a plain manifest, which is rendered from the Helm chart.

## Prerequisites

- podman 4 or later
- A checkout of this repository, plus `make`, `curl` and `tar`. These work as-is on Linux and macOS; on Windows, use WSL.

## Generate the manifest

```bash
make k8s-yml
```

This writes `dist/k8s-ndex-deployment.yml`. The first run downloads the pinned version of helm into `.tools/`. The manifest deploys the chart's `appVersion` image. If the `ndex-pvc` volume last ran a newer image, edit the file's `image:` lines to that version or newer, because the schema upgrade only moves forward.

## Deploy

```bash
podman kube play --publish 8080:8080 --publish 8085:8085 dist/k8s-ndex-deployment.yml
```

Podman publishes only the ports you name with `--publish`. Port 8080 is the REST API, and port 8085 is Keycloak, which logins need on `localhost:8085`. All data is kept in the Podman volume `ndex-pvc`.

## Verify

```bash
podman pod ps
podman pod logs -f ndex-pod
```

Wait for `NDEx Deploy Container Ready!` in the logs, then:

```bash
curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/v2/network
# Expect: 200
```

## Teardown

```bash
podman kube play --down dist/k8s-ndex-deployment.yml
```

The volume `ndex-pvc` and its data are kept. To delete them as well, run `podman volume rm ndex-pvc`.

---

# NDEx Microservices Deployment

This is example of a three-container deployment of `ndexbio/ndex-rest` with persistence. It uses an externally provided Postgres DB. Each container runs on a dedicated host and services communicate via published ports and hostnames.

> **Docker example note**: If you are running all three containers with docker on the same host then substitute `host.docker.internal` for the `<SERVICES_HOST>`, `<KEYCLOAK_HOST>`, `<NDEX_HOST>`, and `<PG_HOST>` placeholders instead of `localhost`. Inside a container, `localhost` refers to the container's own loopback interface — not the host machine — so using `localhost` would fail to reach services published on the host's ports. `host.docker.internal` is Docker's built-in DNS name that always resolves to the host machine from within any container and this is only applicable for docker on single host.

| Host variable | Container | Flags | Exposes |
|---|---|---|---|
| `SERVICES_HOST` | `ndex-services` | `--solr --mailhog` | Solr `:8983`, MailHog SMTP `:1025` |
| `KEYCLOAK_HOST` | `ndex-keycloak` | `--keycloak --config /etc/ndex-config.toml` | Keycloak `:8085` |
| `NDEX_HOST` | `ndex-app` | `--ndex --config /etc/ndex-config.toml` | NDEx API `:8080` |

This example presumes an external PostgreSQL server exists and is user-managed. Another option could be to run the Postgres server as another container instance from `ndexbio/ndex-rest` with the `--postgres` flag only and persistent volume mounts for /apps/postgres/data and /apps/postgres/config and expose port 5432. In either case, the role and database for both ndex and keycloak services must be pre-created first (Steps 1–2).

## Prerequisites

- Docker 24+ on each host
- `ndexbio/ndex-rest` image available on each host — see [Building](./README.md#building)
- External PostgreSQL 14+ reachable from `KEYCLOAK_HOST` and `NDEX_HOST`
- `openssl` available on `KEYCLOAK_HOST`

---

## Phase 1 — PostgreSQL Setup

Run these SQL commands as a PostgreSQL superuser **before starting any container**.

### Step 1 — Create NDEx database and role

Replace `<NDEX_DB_PASSWORD>` with a strong password.

```sql
CREATE ROLE ndexserver WITH LOGIN PASSWORD '<NDEX_DB_PASSWORD>';
CREATE DATABASE ndex WITH OWNER ndexserver ENCODING 'UTF8';
\c ndex
GRANT CONNECT ON DATABASE ndex TO ndexserver;
GRANT USAGE ON SCHEMA public TO ndexserver;
-- NDEx creates and owns the 'core' schema on first start; pre-grant defaults so all
-- future tables in both schemas are accessible to ndexserver.
CREATE SCHEMA core
CREATE EXTENSION IF NOT EXISTS plpgsql WITH SCHEMA pg_catalog;
COMMENT ON EXTENSION plpgsql IS 'PL/pgSQL procedural language';
CREATE EXTENSION IF NOT EXISTS dblink WITH SCHEMA core;
COMMENT ON EXTENSION dblink IS 'connect to other PostgreSQL databases from within a database';

ALTER DEFAULT PRIVILEGES IN SCHEMA core   GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ndexserver;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ndexserver;
```

### Step 2 — Create Keycloak database and role

Replace `<KC_DB_PASSWORD>` with a strong password. Record it — needed in Step 5.

```sql
CREATE ROLE keycloak WITH LOGIN PASSWORD '<KC_DB_PASSWORD>';
CREATE DATABASE keycloak WITH OWNER keycloak ENCODING 'UTF8';
\c keycloak
GRANT CONNECT ON DATABASE keycloak TO keycloak;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO keycloak;
```

---

## Phase 2 — Services Container (SERVICES_HOST)  with volume persistence

### Step 3 — Host directories

```bash
BASE=~/ndex-deploy
mkdir -p $BASE/solr-data
```

### Step 4 — Start services container with persistence

```bash
docker run -d \
  --name ndex-services \
  -p 8983:8983 \
  -p 1025:1025 \
  -e SOLR_JETTY_HOST=0.0.0.0 \
  -v $BASE/solr-data:/apps/solr/data \
  ndexbio/ndex-rest \
  --solr --mailhog
```

> `SOLR_JETTY_HOST=0.0.0.0` is required — Solr 9 defaults to `127.0.0.1`; without it the NDEx
> container on `NDEX_HOST` cannot reach Solr.

```bash
docker logs -f ndex-services   # wait for "NDEx Deploy Container Ready"
```

---

## Phase 3 — Keycloak Container (KEYCLOAK_HOST) with volume persistence.

### Step 5 — Host directories and config file

```bash
BASE=~/ndex-deploy
mkdir -p $BASE/{keycloak-config,keycloak-data}
```

Create `ndex-config.toml` with the Keycloak hostname and DB credentials from Step 2.
`<KEYCLOAK_HOST>` is the publicly reachable hostname or IP of this host — it is embedded in
JWT `iss` claims and OAuth redirect URLs; it must match `keycloakIssuer` in Step 8.

```bash
cat > $BASE/ndex-config.toml <<'EOF'
[keycloak]
hostName = "<KEYCLOAK_HOST>"

[keycloakDb]
host     = "<PG_HOST>"
port     = 5432
name     = "keycloak"
user     = "keycloak"
password = "<KC_DB_PASSWORD>"
EOF
chmod 600 $BASE/ndex-config.toml
```

### Step 6 — Start Keycloak container

On first boot, `start.sh` verifies Keycloak DB connectivity, generates `keycloak.conf` with the
DB connection details and hostname from `ndex-config.toml`, and generates an RSA key pair into
`/apps/keycloak/config/` inside the container.

```bash
docker run -d \
  --name ndex-keycloak \
  -p 8085:8085 \
  -v $BASE/ndex-config.toml:/etc/ndex-config.toml:ro \
  -v $BASE/keycloak-config:/apps/keycloak/config \
  -v $BASE/keycloak-data:/apps/keycloak/data \
  ndexbio/ndex-rest \
  --keycloak --config /etc/ndex-config.toml
```

```bash
docker logs -f ndex-keycloak   # wait for "NDEx Deploy Container Ready"
```

```bash
# Verify Keycloak health (management port — internal only):
docker exec ndex-keycloak curl -s -o /dev/null -w "%{http_code}" http://localhost:9000/health/ready
# Expect: 200
```

See [Credentials](./README.md#credentials) for retrieving the Keycloak admin password.

### Step 7 — Extract RSA public key

After Keycloak has started, exec into the container to convert `cert.pem` to the base64-DER
string that NDEx requires:

```bash
KEYCLOAK_PUBLIC_KEY=$(docker exec ndex-keycloak bash -c \
  "openssl x509 -in /apps/keycloak/config/cert.pem -pubkey -noout \
   | openssl rsa -pubin -pubout -outform DER | base64 -w 0")
echo "$KEYCLOAK_PUBLIC_KEY"
```

Copy this value — it is needed in Step 8.

---

## Phase 4 — NDEx Container (NDEX_HOST)

### Step 8 — Host directories and config file

```bash
BASE=~/ndex-deploy
mkdir -p $BASE/{ndex-config,ndex-data}
```

Create `ndex-config.toml` with the NDEx DB credentials (Step 1) and all five service endpoint
values. On first boot `start.sh` copies the default config files and substitutes all placeholders
automatically — **no manual `ndex.properties` editing required**.

```bash
cat > $BASE/ndex-config.toml <<'EOF'
[ndexDb]
host          = "<PG_HOST>"
port          = 5432
name          = "ndex"
user          = "ndexserver"
password      = "<NDEX_DB_PASSWORD>"

[ndex]
smtpHost          = "<SERVICES_HOST>"
solrUrl           = "http://<SERVICES_HOST>:8983/solr"
hostUri           = "http://<NDEX_HOST>:8080"
keycloakIssuer    = "http://<KEYCLOAK_HOST>:8085/realms/ndex"
keycloakPublicKey = "<value from Step 7>"
keycloakClientId  = ""               # optional: enables oauth_register_url / oauth_reset_url in /v3/admin/status
EOF
chmod 600 $BASE/ndex-config.toml
```

### Step 9 — Start NDEx container

On first boot, `start.sh` connects to the external NDEx DB, loads the schema if not already
present, and writes all connection details and service endpoints into `ndex.properties`.

```bash
docker run -d \
  --name ndex-app \
  -p 8080:8080 \
  -v $BASE/ndex-config.toml:/etc/ndex-config.toml:ro \
  -v $BASE/ndex-config:/apps/ndex/config \
  -v $BASE/ndex-data:/apps/ndex/data \
  ndexbio/ndex-rest \
  --ndex --config /etc/ndex-config.toml
```

```bash
docker logs -f ndex-app   # wait for "NDEx Deploy Container Ready"
```

---

## Phase 5 — Verify

### Logs

```bash
docker logs -n 200 ndex-app  
```

### API
```bash
curl -s -o /dev/null -w "%{http_code}" \
  -X POST -H "Content-Type: application/json" -d '{}' \
  "http://<NDEX_HOST>:8080/v2/search/network"
# Expect: 200 (empty result set is fine — no data needs to exist)
```

### Keycloak realm

```bash
curl -s -o /dev/null -w "%{http_code}" http://<KEYCLOAK_HOST>:8085/realms/ndex
# Expect: 200
```

---

## Stopping

```bash
docker stop ndex-app        # on NDEX_HOST
docker stop ndex-keycloak   # on KEYCLOAK_HOST
docker stop ndex-services   # on SERVICES_HOST
```

## Restarting

Start in order: services → keycloak → ndex-app. 
See [Re-initializing](./README.md#re-initializing) to wipe any persistence volumes and start fresh.

```bash
docker start ndex-services   # on SERVICES_HOST — wait for "NDEx Deploy Container Ready"
docker start ndex-keycloak   # on KEYCLOAK_HOST — wait for "NDEx Deploy Container Ready"
docker start ndex-app        # on NDEX_HOST
```

---

# Trash retention

Items in the trash are permanently deleted once they have been there longer than the retention
window. The server never does this by itself: a scheduled job has to ask it to, once a night. Until
one is set up, trash is kept until its owner empties it and keeps counting against their storage.

## The window

`TrashRetentionDays` in `ndex.properties`. It is 30 when the property is absent. `0` or a negative
number switches retention off: the nightly job then succeeds and deletes nothing. The value must be
a whole number. With anything else the server refuses every sweep and the job exits non-zero until
the property is corrected.

The window is counted from the time an item was moved to the trash, not from the time it was last
modified.

## Schedule it

The job is `purge-expired-trash.sh` (`docker/scripts/` in the source tree, `/usr/local/bin/` in
the image). It makes one call to the server and prints the server's summary; the server does the
deleting. Run it from cron on the machine NDEx runs on.

NDEx in a container (use `ndex-app` for the microservices deployment):

```
15 3 * * *  docker exec ndex purge-expired-trash.sh >> /var/log/ndex-trash-retention.log 2>&1
```

NDEx on Kubernetes:

```bash
kubectl -n ndex exec deploy/ndex -- purge-expired-trash.sh
```

The Deployment is named after the Helm release, so `deploy/ndex` is right for a release installed
as `ndex`; use your release name otherwise. The chart does not create a CronJob for this. Schedule
that command with whatever runs jobs in your cluster.

NDEx installed directly on a server:

```
15 3 * * *  NDEX_PROPERTIES=/opt/ndex/conf/ndex.properties /opt/ndex/bin/purge-expired-trash.sh >> /var/log/ndex/trash-retention.log 2>&1
```

Three things have to be true for the server to accept the call:

- **It is made on the server itself, straight to Tomcat** (`NDEX_URL`, default
  `http://127.0.0.1:8080`), not to the public address. A call that arrives through the web proxy
  is refused.
- **`ALLOWED_ADMIN_HOSTS` in `ndex.properties` includes `localhost`.** The container's default
  configuration has it.
- **The user running the job can read `ndex.properties`.** The script takes the admin key from
  `NdexSystemUserPassword` there.

## Before the first run

The first run deletes everything that is already older than the window. See how much that is first:

```bash
docker exec ndex purge-expired-trash.sh --dry-run
```

`expiredRoots` in the output is the number of expired trash entries. A folder counts once, however
much it holds. `wouldPurgeRoots` is how many of them one real run would delete. Each run deletes at
most 500 entries (`--limit N` to change it), so a large backlog is worked off over several nights;
`remainingExpiredRoots` shows what is left.

## Reading the log

Each run writes one line: the time, the HTTP status, and the server's summary.

| Field | Meaning |
| :---- | :---- |
| `enabled` | `false` when `TrashRetentionDays` switches retention off. The line then has a `message` and none of the counts below. |
| `dryRun` | `true` for a `--dry-run`, which deletes nothing. |
| `retentionDays`, `trashedBefore` | The window this run used, and the time it works out to. Entries trashed before that time are expired. |
| `expiredRoots` | Expired trash entries there were when the run started. |
| `wouldPurgeRoots` | Dry run only: how many of them a real run would delete. |
| `purgedRoots` | Trash entries permanently deleted in this run. |
| `purgedFolders`, `purgedNetworks`, `purgedShortcuts` | What those entries held, in total. |
| `releasedNetworks` | Networks that were in a deleted folder but belong to another user. They are returned to their owner, not deleted. |
| `skippedRoots` | Entries their owner restored or deleted while the run was in progress. |
| `failedRoots` | Entries that could not be deleted. The server log has the reason; the next run tries them again. |
| `remainingExpiredRoots` | Expired entries still waiting, because of the limit or a failure. |

The script exits non-zero, so cron reports it, when the server cannot be reached, refuses the call,
or `failedRoots` is not 0.
