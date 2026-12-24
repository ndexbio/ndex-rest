
# NDEx Search Specification

## Overview

This specification defines the behavior of user, folder, shortcut, and network search of NDEx Service

## Core Principles



## REST endpoints

### POST /v2/search/network/{networkId}/advancedquery

### POST /v2/search/group

### POST /v2/search/user

### POST /v2/search/network/{networkId}/interconnectquery

Runs a direct or interconnect query on a network and returns the result as CX. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

What the request holds, what the result is and how to tell that the query worked is in
[Queries on a network](#queries-on-a-network).


### POST /v2/search/network/{networkId}/query

Runs a neighborhood or adjacent query on a network and returns the result as CX. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

What the request holds, what the result is and how to tell that the query worked is in
[Queries on a network](#queries-on-a-network).


### POST /v2/search/network/{networkId}/nodes


### POST /v2/search/network


### POST /v2/search/network/genes

### POST /v3/search/networks/{networkId}/edges


### POST /v3/search/networks/{networkId}/nodes


### POST /v3/search/networks/{networkId}/interconnectquery

Runs a direct or interconnect query on a network and returns the result as CX2. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

What the request holds, what the result is and how to tell that the query worked is in
[Queries on a network](#queries-on-a-network).

### POST /v3/search/networks/{networkId}/query

Runs a neighborhood or adjacent query on a network and returns the result as CX2. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

What the request holds, what the result is and how to tell that the query worked is in
[Queries on a network](#queries-on-a-network).

### POST /v3/search/files

	Returns a FileSearchResult object which contains an array of FileItemSummary objects and total hit count of the search. Currently only supports searching networks, but the response format is designed to support folders and shortcuts in the future.

	NOTE: Omitting `visibility` searches everything the caller may see — public files plus, when
          authenticated, their own private and unlisted files and everything shared with them — returned
          as one relevance-ranked result set. Supplying it narrows to one partition.

	NOTE: `visibility=PUBLIC` returns public files plus the caller's own UNLISTED files. It narrows on the
          partition, not on the literal field value, so an owner keeps finding their own unlisted files
          exactly as they did when this parameter selected a Solr core. An UNLISTED file belonging to
          someone else stays unlisted whatever folder grants exist: a grant changes who can open an item,
          never whether it is listed.

	Query Parameters:

    visibility: Optional. Narrows results to one partition. (PUBLIC, PRIVATE) (default: unset, meaning everything the caller may see). PRIVATE requires authentication; UNLISTED is rejected with 400.
    type: Optional. Supports filtering results by type (NETWORK, SHORTCUT, FOLDER) (default: unset, meaning all)
	start: Optional. Starting index for pagination (default: 0)
	size: Optional. Number of results per page (default: 100). A non-positive value (for example -1)
          does not return every match; see the NOTE on `size` below.

	NOTE: A non-positive `size` does not mean "every match" on this endpoint, unlike on the folder
          and shared-with-me listings. The search index is asked for at most
          `DefaultMaxSearchResultRows` rows, a server setting that is 100,000 unless configured
          otherwise. A positive `size` is passed to the index as it is, so the setting is not an
          upper bound on `size`. Whether a non-positive `size` should be refused, and whether `size`
          should have a maximum, is undecided
          ([#266](https://github.com/ndexbio/ndex-rest/issues/266)). Until it is decided the
          behaviour is documented as it is, not changed: a caller may already depend on it.

	NOTE: Reading every match. Request a positive `size`, advance `start` by that `size` after each
          page, and stop when the next `start` reaches or exceeds `numFound`. With 150 matches and
          `size=100`: after the first page the next `start` is 100, which is less than 150, so ask
          again; after the second it is 200, so stop.

          `start` and `numFound` count hits in the search index, and `numFound` is the total of the
          whole search, not the count on the page. `files` holds only the hits of the page that
          PostgreSQL can still return. The index is updated by queued tasks, so a file deleted from
          the database stays a hit until its task has run, and such a hit is counted but left out of
          `files`. With `size=2`, if the first two hits are deleted networks waiting for that, the
          first page is empty although the third hit is a live file.

          That is why the rule counts in `size` and not in files:
          - A short or empty page is not the end.
          - Advancing by the number of files returned asks for some hits twice.
          - With a non-positive `size` the caller cannot tell how many hits a page covered.

	Response:

	200 OK: FileSearchResult with matching files
	400 Bad Request: Invalid query parameters

## Queries on a network

Four endpoints return the part of a network around a set of nodes, or between them:

| Endpoint | Result | Queries |
|---|---|---|
| `POST /v2/search/network/{networkId}/query` | CX | Neighborhood, adjacent |
| `POST /v2/search/network/{networkId}/interconnectquery` | CX | Direct, interconnect |
| `POST /v3/search/networks/{networkId}/query` | CX2 | Neighborhood, adjacent |
| `POST /v3/search/networks/{networkId}/interconnectquery` | CX2 | Direct, interconnect |

The server checks that the caller may read the network. Then it passes the request body to the NDEx
Neighborhood Query service, which runs the query, and sends the result on to the caller as it comes
in. So most of this section describes what that service does, and its [API reference](https://github.com/ndexbio/ndex-neighborhood-query-java/blob/develop/docs/api.md) is the
authoritative description.

### The four queries

The nodes a query starts from are called its starting nodes here.

| Query | Endpoint | Chosen by | Nodes in the result | Edges in the result |
|---|---|---|---|---|
| Neighborhood | `query` | `directOnly` false, the default | Every node within `searchDepth` steps of a starting node | Every edge between two of those nodes |
| Adjacent | `query` | `directOnly` true | The same nodes | Only the edges that were followed to reach them |
| Direct | `interconnectquery` | `searchDepth` 1 | The starting nodes | Every edge between two of them |
| Interconnect | `interconnectquery` | `searchDepth` 2 or more | The starting nodes, and every node that is directly connected to two or more different starting nodes | Every edge between two of the nodes in the result |

An interconnect query does not reach further with a `searchDepth` above 2. Its result is not just
the paths between starting nodes: it also has the edges between two of the nodes that were added,
when there are any.

### Request body

```json
{
  "searchString": "TP53 MDM2",
  "nodeIds": [157, 165],
  "searchDepth": 1,
  "edgeLimit": 0,
  "errorWhenLimitIsOver": false,
  "directOnly": false
}
```

| Field | Type | Default | Meaning |
|---|---|---|---|
| `nodeIds` | array of integers | none | Ids of the nodes to start from. When it is given, `searchString` is not used. An empty array starts from no node |
| `searchString` | string | none | Search terms for the nodes to start from, used when `nodeIds` is not given. They are looked up in the node index of the network, in the fields `nodeName`, `represents`, `alias` and `text`. A comma outside double quotes counts as a space |
| `searchDepth` | integer | `1` | Number of steps. In `query`, how far from the starting nodes the result reaches. In `interconnectquery`, `1` is a direct query and `2` or more an interconnect query |
| `edgeLimit` | integer | `0` | Largest number of edges in the result. `0` means no limit |
| `errorWhenLimitIsOver` | boolean | `false` | What to do when the query finds more edges than `edgeLimit`. See [Checking that a query worked](#checking-that-a-query-worked) |
| `directOnly` | boolean | `false` | Used by `query` only. `true` asks for the adjacent query |
| `aspects` | array of strings | none | Not used. It has no effect on the result |

One of `nodeIds` and `searchString` is needed.

The server changes one thing before it passes the body on: a `searchDepth` below 1, which includes
a body that leaves the field out, becomes 1. The query service by itself would take a missing
`searchDepth` as 0 and return the starting nodes alone.

### Query parameters

| Parameter | Endpoints | Default | Meaning |
|---|---|---|---|
| `accesskey` | all four | none | Grants read access to a network the caller could not read otherwise, when it matches an enabled access key on the network itself, on a folder above it, or on a folder holding a same-owner shortcut to it |
| `save` | the two v2 endpoints | `false` | `true` saves the result as a new network of the caller and answers `201` with the URL of that network in place of the result. The caller has to be signed in |
| `preserveCoordinates` | the two v3 endpoints | `false` | `true` keeps the coordinates of the nodes in the result |

Node coordinates: a CX2 result has none unless `preserveCoordinates` is `true`. A CX result never
has any, because the `cartesianLayout` aspect is not part of a query result.

`save` on v3: saving a CX2 result is not implemented
([#292](https://github.com/ndexbio/ndex-rest/issues/292)), so do not use `save` with the v3 endpoints.
`interconnectquery` refuses `save=true` with `500` and the message
`Saving CX2 result is not implemented yet.` `query` does not refuse it: it answers `201`, and hands
its CX2 result to the routine of the v2 endpoints, which reads a result as CX.

### Checking that a query worked

**A query can fail part-way and still answer `200`.** The server does not build the whole result
network and then send it. It builds the network piece by piece and sends each piece as it is ready,
which is what lets it return a large result without holding it in memory. The price is that the
status line has gone out when the query starts, and nothing that goes wrong after that can change
it.

**So a client has to check the status aspect on every result.** It is the last element of the
document, and the result is valid only if it is there and says that the query succeeded:

| Result | Last element of a valid result | Last element of an incomplete result |
|---|---|---|
| CX | `{"status":[{"error":"","success":true}]}` | `{"status":[{"error":"<message>","success":false}]}` |
| CX2 | `{"status":[{"success":true}]}` | `{"success":false,"error":"<message>"}` |

Anything else at the end means the result is incomplete and must not be used. In CX that is a
status aspect whose `success` is false. In CX2 it is an element with `success` false that is not a
status aspect at all, so a CX2 client that looks for `status` finds none. A document that just
stops, because the connection was lost, is incomplete as well.

An incomplete result is still sent in full up to the point where the query stopped. Apart from a
lost connection it is one valid JSON document, so that a parser does not fail on it. It is not a
smaller version of the right answer: it holds whatever had been written when the query stopped.

A result is incomplete in two cases.

- **The query found more edges than `edgeLimit`, and `errorWhenLimitIsOver` is `true`.** The message
  is `EdgeLimitExceeded`. With `errorWhenLimitIsOver` `false`, which is the default, passing the limit
  is not a failure: the result is cut down to `edgeLimit` edges and the nodes they connect, ends with
  the element of a query that worked, and has the network attribute `EdgeLimitExceeded`. Its value
  is the string `"true"` in CX and the boolean `true` in CX2.
- **The query failed while it ran**, for example because a file of the network on the server could
  not be read. The message says so in general terms and ends with `Reference:` and eight hexadecimal
  digits. It names no file and nothing of the network. The operator finds the cause by that
  reference in the log of the query service.

A query whose `searchString` matches no node, or whose `nodeIds` is empty, is not a failure either.
It answers `200` with a network that has no aspects.

### Responses

| Status | When |
|---|---|
| `200` | The query started. See [Checking that a query worked](#checking-that-a-query-worked) |
| `201` | `save=true`: the result is being saved as a new network, and the body is its URL. Only the v2 endpoints save a result that can be used. See [Query parameters](#query-parameters) |
| `400` | `save=true` and the caller is not signed in. On v3 also: the network id is not a UUID |
| `401` | The caller may not read the network, and gave no valid `accesskey` |
| `404` | There is no network with this id |
| `500` | A server error. On v2 also: the network id is not a UUID. On v3 `interconnectquery` also: `save=true` |
| `503` | The search service is not available. Retry later |

An error of the query service is answered with `500` and the message of that service, whatever
status the service gave it. Two of them are caused by the request and not by the server:

- the node index cannot parse the `searchString`, which the query service answers with `400`
- the data of the network is not on the server in the format of the result, which the query service
  answers with `404`. This is the case of a v3 query on a network that has no CX2 data.

## The querynode attribute in query results

The `query` and `interconnectquery` endpoints mark the nodes a query started from: in the result
network, each of those nodes has the node attribute `querynode` set to `true`. The attribute name is
all lowercase and is matched exactly, so an attribute called `queryNode` is treated as an ordinary
attribute.

The queried network can already have a `querynode` attribute. This is the normal case when a user
saves a query result as a network and then queries that network. The old values are kept but moved
to another name, so that in every result `querynode` means "query node of this query".

The work is done by the NDEx Neighborhood Query service, which these endpoints call. Its
[API reference](https://github.com/ndexbio/ndex-neighborhood-query-java/blob/develop/docs/api.md#the-querynode-attribute)
is the authoritative description.

### v3 endpoints (CX2 results)

- The existing `querynode` attribute is renamed to `querynode(N)`, where `N` is the smallest number,
  starting at 1, that no node attribute of the network is using yet. Its declaration (data type,
  default value, alias) and its values on all returned nodes move with it, whatever the data type.
- Attributes already called `querynode(1)`, `querynode(2)` and so on are left as they are.
- A new `querynode` attribute is declared as a boolean with the default `false`, and set to `true` on
  the query nodes of this query.
- The network attribute `NDEx_Query_Comments` records the rename.

After a query is run on a saved result, and again on the saved result of that:

| Query run on | `querynode` | `querynode(1)` | `querynode(2)` |
|---|---|---|---|
| The original network | Query nodes of query 1 | | |
| The saved result of query 1 | Query nodes of query 2 | Query nodes of query 1 | |
| The saved result of query 2 | Query nodes of query 3 | Query nodes of query 1 | Query nodes of query 2 |

`querynode` is always the current query. In this sequence, where the original network has no
`querynode` attributes and each result is saved unchanged, a higher number is a more recent query.
That does not hold in general, because the rename takes the smallest unused number: if
`querynode(1)` was removed from a saved result and `querynode(2)` was kept, the next rename reuses
`querynode(1)`, which then holds a more recent query than `querynode(2)`.

### v2 endpoints (CX results)

- A `querynode` attribute is renamed to `_querynode` only when its data type is boolean and its value
  is `true`. There is no numbering.
- `querynode` attributes with any other value, such as `false` or a string, stay under the name
  `querynode`.
- `querynode` = `true` is then added to the query nodes of this query.
- The network attribute `NDEx_Query_Comments` is added when at least one attribute was renamed.

Limitations of the v2 behaviour:

- A node can end up with two attributes of the same name: two `querynode` attributes (an old `false`
  and the new `true`), or two `_querynode` attributes when the network already had `_querynode`.
- The query nodes of more than one earlier query cannot be told apart.

Use the v3 endpoints when the queried network may itself be a query result.

### Required version of the query service

The v3 behaviour above needs a build of the NDEx Neighborhood Query service that includes the fixes
for its issues [#22](https://github.com/ndexbio/ndex-neighborhood-query-java/issues/22) and
[#23](https://github.com/ndexbio/ndex-neighborhood-query-java/issues/23). Earlier builds differ:

- direct and interconnect queries did not flag the query nodes in CX2 results
- old `querynode` values could stay under the name `querynode` on nodes that are not query nodes
- a CX2 query on a network that already had both `querynode` and `querynode(1)` never finished

`preserveCoordinates` on v3 `interconnectquery` needs a third fix,
[#28](https://github.com/ndexbio/ndex-neighborhood-query-java/pull/28): before it, that endpoint of
the query service read the parameter under another name.

To see which build a server runs, ask the query service for its status on that server. The host
and the port are those of `NeighborhoodQueryURL` in `ndex.properties`:

```bash
curl http://localhost:8284/query/v1/status
```

A build that has the three fixes answers with the commit it was built from:

```json
{"status":"online","version":"1.2.0-SNAPSHOT","commit":"ef12656b8822f505d02f1e0867af9014baecb0bf","branch":"develop","buildTime":"2026-12-24T04:10:06Z","pid":"48213"}
```

A build that answers only `{"status":"online"}` is from before the service reported its build. It
may or may not have them, and is best replaced.
