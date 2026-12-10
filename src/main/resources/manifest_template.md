# NDEx MCP Server — API Manifest

> Auto-generated schema reference for all registered MCP artifacts.
> Served at: `GET /mcp/manifest`

This document describes every tool, prompt, resource, and resource template exposed by the
NDEx MCP Server. It is regenerated automatically as part of the Maven build and bundled
into the application WAR.

## v2 and v3 functions

The NDEx REST API's `/v2/` functions that relate to networks and network sets are all deprecated:
they still work, but should no longer be built on. The group functions are **removed**: every one
of them, in v1 and v2, answers HTTP 501 (Not Implemented). Use the `/v3/` functions to manage your
files. A file is a network, a folder or a shortcut.

### Legacy groups and network sets are folders now

Every legacy group has been converted to a folder with the same UUID. The folder holds a shortcut
to each network the group could access. To reach the networks of a group, use the group's UUID as
a folder id with the v3 folder functions:

- here, `get_folder` with `mode: "browse"` and the group's UUID as `folderId`;
- on the REST API, `GET /v3/files/folders/{uuid}` for the folder and
  `GET /v3/files/folders/{uuid}/list` for its contents.

Each network comes back as a shortcut, and the network's own UUID is the shortcut's
`attributes.target`. Pass that UUID to the network tools (`get_network_summary`,
`request_network_download`, and so on).

Legacy network sets were converted the same way, so a network set UUID works as a folder id too.

The v2 network functions have no concept of folders or shortcuts. `get_user_networks` is built on
one of them (`GET /v2/user/{userid}/networksummary`), so it lists networks only: the networks the
caller owns, in whichever folder, and the networks shared directly with the caller. It never
returns a folder or a shortcut, and it does not follow a shortcut to the network it points at.
`get_folder` and `manage_folder` are built on the v3 file functions: use `get_folder` with
`mode: "browse"` to see the folders and shortcuts in a folder (`folderId: "home"` for the top
level), and `manage_folder` to create, rename, move or delete folders.

---

## Tools

{{TOOLS}}

## Prompts

none

## Resources

none

## Resource Templates

none
