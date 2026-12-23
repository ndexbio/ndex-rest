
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


### POST /v2/search/network/{networkId}/query

Runs a neighborhood or adjacent query on a network and returns the result as CX. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).


### POST /v2/search/network/{networkId}/nodes


### POST /v2/search/network


### POST /v2/search/network/genes

### POST /v3/search/networks/{networkId}/edges


### POST /v3/search/networks/{networkId}/nodes


### POST /v3/search/networks/{networkId}/interconnectquery

Runs a direct or interconnect query on a network and returns the result as CX2. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

### POST /v3/search/networks/{networkId}/query

Runs a neighborhood or adjacent query on a network and returns the result as CX2. The nodes the query started from are
flagged with the node attribute `querynode`. See
[The querynode attribute in query results](#the-querynode-attribute-in-query-results).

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
