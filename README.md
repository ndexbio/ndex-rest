ndex-rest
=========

## Overview

**NDEx** (Network Data Exchange) is an open-source framework for storing, sharing, and publishing biological network data. It provides a web-based platform where researchers can upload, curate, and distribute networks in community-standard formats, and programmatically access them via a REST API.

This repository contains the **NDEx REST server** — the core back-end service powering the NDEx platform.

### Citation

If you use NDEx in your research, please cite:

> Pratt D, Chen J, Pillich R, Rynkov V, Frank A, Ragan-Kelley B, Cerami E, Gross B, Verbeke G, Pillich M, Ideker T. **NDEx 2.0: A Clearinghouse for Research on Cancer Pathways.** *Cancer Research.* 2017;77(21):e58–e61. doi:[10.1158/0008-5472.CAN-17-0606](https://doi.org/10.1158/0008-5472.CAN-17-0606)

> Pratt D, Chen J, Welker D, Rivas R, Pillich R, Rynkov V, Ono K, Milosavljevic A, Huang W, Yao E, Tanimoto S, Paschall G, Regante P, Klopfenstein D, Beutler B, Snyder M, Ideker T, Bader GD. **NDEx, the Network Data Exchange.** *Cell Systems.* 2015;1(4):302–305. doi:[10.1016/j.cels.2015.10.001](https://doi.org/10.1016/j.cels.2015.10.001)

### Related Projects

| Project | Description | Repository |
|---------|-------------|------------|
| **ndex3** | NDEx web application (front-end) | [ndexbio/ndex-webapp](https://github.com/ndexbio/ndex-webapp) |
| **ndex2-client** | Python client library for the NDEx REST API | [ndexbio/ndex2-client](https://github.com/ndexbio/ndex2-client) |
| **ndexjs / js4cytoscape** | JavaScript client & Cytoscape.js integration | [ndexbio/ndexjs](https://github.com/ndexbio/ndexjs) |
| **ndex-object-model** | Java object model shared across NDEx services | [ndexbio/ndex-object-model](https://github.com/ndexbio/ndex-object-model) |

---

NDEx Rest Server

## Container Deployments

A production-oriented [Docker image](docker/README.md]) bundles the full NDEx stack — PostgreSQL, Keycloak, Apache Solr, MailHog, and the NDEx REST API (Tomcat) — into a single self-contained image.


Key features:
- **Monolithic or distributed**: run all services in one container, or split them across containers using command-line flags (`--ndex`, `--postgres`, `--solr`, `--keycloak`, `--mailhog`)
- **Flag-driven startup**: enable only the services you need — no environment variables required
- **Ephemeral by default**: all state lives in the container layer; bind-mount host paths to persist config or data across restarts
- **Auto-provisioned credentials**: in monolithic mode, randomized credentials are written to `/etc/<svc>.otp` on first boot and deleted after 2 hours
- **Integration tested**: a live integration test script (`docker/test/integration-test.sh`) validates the ndex API is working in container through full API lifecycle including CX1/CX2 network upload, summary polling, CX2 retrieval, and Solr search

For complete build, run, configuration, and testing instructions, see **[docker/README.md](docker/README.md)**.

---

## Development Environment

A fully self-contained devcontainer bundle is provided under [.devcontainer](.devcontainer). It provides PostgreSQL, Keycloak, Solr, MailHog, and the NDEx API (Jetty) built from current source code of ndex-rest into a single container — no external service installation needed.

For complete setup, configuration, testing, and persistence instructions, see **[.devcontainer/README.md](.devcontainer/README.md)**.

---

## Admin: Full Reindex (`/v3/admin/reindex-v3`)

The reindex endpoint clears the `ndex-nfs` Solr index and rebuilds every folder, shortcut and network document from PostgreSQL. It is a full rebuild, not a targeted repair.

> **Search results hydrate as the rebuild runs**, because the index is emptied before it starts. The API keeps serving throughout; run it out of hours.

### When to use it

- After restoring Solr from a backup or recreating Solr cores
- Networks are missing from search results and show an `errorMessage` like `"Failed to create Index on network."` in their summary
- After a server restart that interrupted an in-progress reindex

### Which networks are reindexed

Every folder and shortcut is rebuilt unconditionally. Networks are filtered — a network is reindexed unless its error state suggests a data problem rather than an indexing one:

| Network error state | Included? |
|---|---|
| `errorMessage` is `null` (no error) | Yes |
| `errorMessage` starts with `"Failed to create Index on network."` | Yes — prior index failure, safe to retry |
| `errorMessage` set by upload or CX validation failure | **No** — skipped to avoid masking data integrity issues |

After a network is successfully reindexed, its `errorMessage` is cleared to `null` automatically.

The operation is **synchronous** — the HTTP response is not returned until the entire rebuild has finished. On a large deployment this can take a long time, and the whole rebuild runs inside that single HTTP request.

### How to invoke it

```
GET /v3/admin/reindex-v3?password=<MigrationPassword>
```

The `MigrationPassword` is set in `ndex.properties` (key: `MigrationPassword`). In the default Docker image it is `changeme` — change it before production use.

**curl example:**
```bash
curl "http://localhost:8080/v3/admin/reindex-v3?password=changeme"
```

Returns `200 OK` with body `Reindexing complete` on success. Returns `401` if the password is wrong, or `500` with an error message if reindexing fails partway through.

### CLI equivalent 

`SolrIndexBuilder nfs` performs the identical rebuild from the command line, without tying it to a single HTTP request:

See [SolrIndexBuilder-CLI.md](SolrIndexBuilder-CLI.md) for classpath and configuration details. Note that `all-networks-online` is **not** a substitute — it rebuilds network documents only and leaves folder and shortcut documents stale.

---

## Admin: Trash Retention (`/v3/admin/trash/purge-expired`)

Folders, networks and shortcuts deleted through the v3 API go to their owner's trash, where they can be restored. Trash retention permanently deletes what has been in the trash longer than a set number of days: the item, everything that went to the trash with it, and the network files on disk.

> **The server never runs retention by itself.** A scheduled job on the server has to ask for each sweep. Until one is set up, trash is kept until its owner empties it, and keeps counting against their storage.

### Set it up

1. **Choose the window.** `TrashRetentionDays` in `ndex.properties`. It is 30 days when the property is absent; `0` or a negative number switches retention off. It must be a whole number: with any other value every sweep fails until it is corrected. Restart NDEx after changing it.
2. **Allow the server to call itself.** `ALLOWED_ADMIN_HOSTS` in `ndex.properties` must include `localhost`. The default Docker image has it.
3. **Look before the first run.** The first sweep deletes everything already older than the window. A dry run reports how much that is and deletes nothing:
   ```bash
   docker exec ndex purge-expired-trash.sh --dry-run
   ```
   `expiredRoots` in the output is the number of expired trash entries. `wouldPurgeRoots` is how many of them one real run would delete: the same number, unless there are more than the limit of 500.
4. **Schedule the nightly job** with cron on the machine NDEx runs on:
   ```
   15 3 * * *  docker exec ndex purge-expired-trash.sh >> /var/log/ndex-trash-retention.log 2>&1
   ```

`purge-expired-trash.sh` is in the image at `/usr/local/bin/` and in the source tree at [`docker/scripts/`](docker/scripts/purge-expired-trash.sh). It makes one call to the server, prints the server's summary, and exits non-zero if the call was refused or anything could not be deleted, so cron reports the failure. For NDEx installed outside a container, on Kubernetes, and for how to read the log, see ["Trash retention" in the runbook](docker/RUNBOOK.md#trash-retention).

### How to invoke it by hand

```
POST /v3/admin/trash/purge-expired
NDEx-Admin-Key: <base64 of NdexSystemUserPassword>
```

The admin key is `NdexSystemUserPassword` from `ndex.properties`, base64 encoded. It is the same key `PUT /v3/admin/user` takes. No user sign-in is involved.

**curl example** (a dry run, from the server itself):
```bash
KEY=$(grep '^NdexSystemUserPassword=' /apps/ndex/config/ndex.properties | cut -d= -f2- | tr -d '\r\n' | base64 | tr -d '\n')
curl -X POST -H "NDEx-Admin-Key: ${KEY}" "http://127.0.0.1:8080/v3/admin/trash/purge-expired"
```

| Parameter | Default | Meaning |
|---|---|---|
| `dryRun` | `true` | Nothing is deleted unless this is exactly `false`. Any other value is rejected, so a misspelling cannot start a real run. |
| `olderThanDays` | `TrashRetentionDays` | A longer window for this call only. A shorter one is rejected: a call can keep trash longer than the configured window but never delete it sooner. |
| `limit` | `500` | The most trash entries to delete in one call. A larger backlog is worked off over successive runs. |

The call must be made **directly to the server, on the server**. It is refused with `403` from a host that is not in `ALLOWED_ADMIN_HOSTS`, and when it arrives through the web proxy (any request carrying `X-Forwarded-For`), even with the right key. A missing or wrong key is `401`.

Returns `200 OK` with a JSON summary (`purgedRoots`, `failedRoots`, `remainingExpiredRoots`, …). Returns `409` if another sweep is already running, and `500` with the same summary if at least one entry could not be deleted.

### What it deletes and what it leaves

- **Deleted:** trash entries of every user whose time in the trash exceeds the window, oldest first, each with everything that went to the trash along with it. The time counted is the time since the item was moved to the trash (`trashed_at`), not since it was last modified.
- **Left alone:** anything trashed more recently, including an item that was trashed separately inside an expired folder (it moves to its owner's home folder and stays in the trash); an entry its owner restores while the sweep is running; and networks deleted through the v2 API, which are never in the trash.

The design is described under "Trash bin" in [docs/specifications/FOLDER_SHORTCUT_SPECIFICATION.md](docs/specifications/FOLDER_SHORTCUT_SPECIFICATION.md).

---

## MCP Server

NDEx exposes an [MCP (Model Context Protocol)](https://modelcontextprotocol.io) server at `/mcp/*`, enabling AI agents and LLM clients to interact with NDEx networks and folders through a standardized tool interface.

**Servlet architecture (separate from the REST API):**
- The MCP servlet is registered programmatically at startup by `McpServletContextListener` using the MCP SDK's `HttpServletStreamableServerTransportProvider` — it cannot be declared in `web.xml` because the provider uses a builder-only construction pattern
- It runs as an independent async servlet alongside the RESTEasy JAX-RS servlet, sharing the same Tomcat/Jetty container but with its own request pipeline which is necessary to support the streaming transport over http that mcp protocol requires and JAX-RS servlet doesn't support.
- `/mcp/manifest` is served by a dedicated `McpManifestServlet` and is always publicly accessible — no credentials required
- `/mcp/upload` and `/mcp/download` are served by `UploadPreSignedServlet` and `DownloadPreSignedServlet` — both bypass auth filtering because they are guarded by single-use pre-signed tokens based an authenticated users(120-second TTL) issued by `request_network_upload` and `request_network_download`; authorization is enforced at token-issuance time (the calling user must be authenticated), not at transfer time

**Authentication (handled by `McpAuthFilter` before tools are invoked):**

All `/mcp` requests (except `/mcp/manifest`, `/mcp/upload`, and `/mcp/download`) pass through
`McpAuthFilter`. On success the resolved `User` object is attached to the servlet request and
propagated into every tool call via MCP transport context.

Auth is attempted in this order:

1. **Basic auth (primary)** — if `Authorization: Basic <base64>` is present it is validated
   against the NDEx user database. On success the request proceeds. On failure a plain 401 is
   returned with no `WWW-Authenticate` header (no OAuth fallback is triggered).

2. **Bearer token** — if `Authorization: Bearer <token>` is present it is validated using the
   configured OAuth authenticator (Keycloak or Google — see configuration below). On failure a
   plain 401 is returned.

3. **No credentials** — anonymous is allowed on mcp, it will allow an agent to handshake with mcp server and excehange manifests. However, each specific tool additionally checks authentication vs. anon during invocation as as a pass-through to the underlying api auth requirements that each tool wraps. some tools will allow anon invocation and others wont.

**Auth and no-auth tool pathways:**
- **Auth-required tools** (`request_network_upload`, `delete_network`, `manage_folder`, `get_folder`, `share_network`, `get_user_networks`, `get_user_info`, `set_network_properties`, `set_network_systemproperties`, `update_network_profile`) perform an explicit auth check — requests with no authenticated user are rejected and get a mcp response with reason of authentication error.
- **Always-public tools** (`get_connection_status`, `search_network`, `get_network_summary`) never require authentication.
- **Conditionally-auth tools** (`request_network_download`) perform a visibility pre-check on requested file, if the target network is PUBLIC or UNLISTED, anonymous callers are allowed if the network is PRIVATE and the caller has no authenticated session, the tool is denied.


**OAuth discovery endpoints (`/.well-known/oauth-protected-resource`):**

As of current, the NDEx MCP server will not initiate OAuth 2.1 + PKCE flows for unauthenticated clients. It will accept an existing OAuth Bearer token but that is the extent of support for now. 
`OAuthProtectedResourceServlet` serves RFC 9728 Protected Resource Metadata at both
`/.well-known/oauth-protected-resource/mcp` and `/.well-known/oauth-protected-resource`.
The response always includes an `authorization_servers` field whose value depends on what is
configured in `ndex.properties`:

| `ndex.properties` setting | `authorization_servers` value in response |
|---------------------------|-------------------------------------------|
| `USE_KEYCLOAK_AUTHENTICATION=true` + `KEYCLOAK_ISSUER=<url>` | `["<KEYCLOAK_ISSUER value>"]` |
| `USE_GOOGLE_AUTHENTICATION=true` | `["https://accounts.google.com"]` |
| Neither (default) | `[]` — empty array |

An empty `authorization_servers` array explicitly tells MCP clients that no OAuth authorization
server is configured, preventing them from probing `/.well-known/oauth-authorization-server/*`.
When a Keycloak or Google issuer is present, MCP clients can use that server to obtain Bearer
tokens that the server will then validate via `McpAuthFilter`.

---

### Connecting an AI Agent

If your agent is not listed below, consult its documentation for configuring an MCP server
with Streamable HTTP transport. The NDEx MCP server URL is:

```
http://<host>:8080/mcp
```

For a local Docker container that is `http://localhost:8080/mcp`. Replace the host and port
for any remote NDEx server.

---

#### Claude Desktop

**Prerequisite:** In Claude Desktop go to **Settings > Extensions > Advanced** and enable
**Use Built-in Node.js for MCP**. This is required for the extension to function.

Download `ndex-mcp.mcpb` from the
[releases page](https://github.com/ndexbio/ndex-rest/releases). In Claude Desktop go to
**Settings > Extensions**, click **Install Extension**, and select the downloaded file.

The **NDEx MCP** connector will appear in **Customize > Connectors**. Fill in the host,
port, username, and password fields. Leave username/password blank for anonymous read-only
access to public networks.

---

#### Claude Code

```bash
claude mcp add --transport http ndex http://localhost:8080/mcp \
  --header "Authorization: Basic $(echo -n 'username:password' | base64)"
```

Or add to `~/.claude.json` (user-wide) or `.mcp.json` (project root):

```json
{
  "mcpServers": {
    "ndex": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": {
        "Authorization": "Basic dXNlcm5hbWU6cGFzc3dvcmQ="
      }
    }
  }
}
```

`dXNlcm5hbWU6cGFzc3dvcmQ=` is the base64 encoding of `username:password`.
Generate yours: `echo -n 'username:password' | base64` (macOS/Linux) or
`[Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("username:password"))`
(Windows PowerShell). Omit the `headers` block for anonymous access.

---

#### GitHub Copilot CLI

Add to `~/.copilot/mcp-config.json` (user-wide, default location — override with `COPILOT_HOME`):

```json
{
  "mcpServers": {
    "ndex": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": {
        "Authorization": "Basic dXNlcm5hbWU6cGFzc3dvcmQ="
      }
    }
  }
}
```

`dXNlcm5hbWU6cGFzc3dvcmQ=` is the base64 encoding of `username:password`.
Generate yours: `echo -n 'username:password' | base64` (macOS/Linux) or
`[Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("username:password"))`
(Windows PowerShell). Omit the `headers` block for anonymous access.

Alternatively, add the server interactively from within a running `copilot` session using the `/mcp add` slash command.

---

#### VS Code GitHub Copilot

Add to `.vscode/mcp.json` in the workspace root. The `${input:ndex-token}` reference
prompts once and is stored securely by VS Code:

```json
{
  "inputs": [
    {
      "type": "promptString",
      "id": "ndex-token",
      "description": "NDEx Basic Auth token — base64 of username:password",
      "password": true
    }
  ],
  "servers": {
    "ndex": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": {
        "Authorization": "Basic ${input:ndex-token}"
      }
    }
  }
}
```

Omit the `headers` block and `inputs` array for anonymous access.
