# Central Tunnel Protocol — version 1

**Audience:** maintainers of the MetricsHub Agent and of MetricsHub Central (`MetricsHub/metricshub-central`).
**Status:** authoritative specification. Central mirrors this file as `docs/tunnel-protocol.md`; the golden fixture `metricshub-agent/src/test/resources/tunnel/agent-register.json` is copied there unchanged, to `src/test/resources/tunnel/`.

The tunnel is a persistent **outbound** WebSocket opened by every MetricsHub Agent toward Central. Over it the agent registers its identity, the tools it exposes and the hosts it monitors, and executes the tools Central invokes. It complements OpAMP (status and upgrades) and never replaces it.

| Section | Content |
|---|---|
| [1. Connection](#1-connection) | Handshake, identity, authentication |
| [2. Envelope](#2-envelope) | Message format and discriminator |
| [3. Messages](#3-messages) | Field-by-field reference |
| [4. Lifecycle](#4-lifecycle) | Registration, heartbeats, reconnection, close codes |
| [5. Tool invocation](#5-tool-invocation) | Correlation, timeouts, error codes |
| [6. Compatibility rules](#6-compatibility-rules) | How both sides evolve independently |
| [7. Security](#7-security) | Trust model |

---

## 1. Connection

```
Agent                                              Central
  │  GET /ws/agent  (Upgrade: websocket)                 │
  │  Authorization: Bearer <agent secret | access token> │
  │  X-MetricsHub-Agent-Uid: <uuid>                      │
  │ ────────────────────────────────────────────────────► │
  │  101 Switching Protocols | 401 | 403 | 400 | 503     │
  │ ◄──────────────────────────────────────────────────── │
  │  {"type":"agent.register", ...}                      │
  │ ────────────────────────────────────────────────────► │
  │  {"type":"agent.registered", ...}                    │
  │ ◄──────────────────────────────────────────────────── │
```

* **Transport:** WebSocket over TLS (`wss://`). Plain `ws://` is tolerated for loopback development only; an agent configured with `central.insecure` uses it toward any host.
* **Authentication:** `Authorization: Bearer <credential>`, one of two kinds:
  * with `central.auth` on the agent side, the agent's **access token**, a short-lived JWT Central's issuer signs for the enrolled agent (`client_credentials`, `client_id` = `agent_uid`), read anew at each connection. Its `agent_uid` equals `X-MetricsHub-Agent-Uid`. A missing, expired or invalid token is refused at the handshake with `401`: the agent renews it and connects once at once, then follows the backoff; a valid token for another uid, a missing permission or the wrong principal type is refused with `403`, which the agent waits out with its longest backoff. An open tunnel whose token expires is closed `4006`; a revoked credential is closed `4004`;
  * without it, a static secret, one of Central's configured agent secrets (`central.headers`), refused with `401` when bad or missing.
* **Identity:** `X-MetricsHub-Agent-Uid` carries the agent's persistent instance uid — the same UUIDv7 persisted for OpAMP in the MetricsHub `security` directory (`metricshub-agent-uid`) — so Central sees one agent whichever channel reports. With `central.auth` it is the uid Central assigned at enrollment, never one the agent generates. A value that is not a canonical UUID is refused with `400`.
* **First message:** the agent must send `agent.register` within 10 s of the upgrade; otherwise the server closes with code `4002`. A message of any other type before then is answered with `error` `REGISTRATION_REQUIRED` and closed `1002`: nothing may drive a session that has not said who it is.
* **Capacity:** a server already holding its maximum number of tunnels refuses the handshake with `503`; the agent retries with backoff.

## 2. Envelope

Every WebSocket **text** message carries exactly one JSON object, whether it arrives in one frame or in fragments the receiver reassembles. The `type` property selects the message:

```json
{ "type": "heartbeat.ping" }
```

Rules:

* `type` is a dotted lowercase string (`<subject>.<verb|noun>`).
* Properties whose value is `null` are omitted.
* Unknown properties are ignored by both sides.
* A message whose `type` is unknown is answered with `{"type":"error","code":"UNKNOWN_MESSAGE_TYPE"}` and otherwise ignored; the connection stays open.
* A message may be split across WebSocket fragments; either side may do so and the receiver reassembles. The server holds a fragment at a time rather than a whole message, and enforces `maxPayloadBytes` on the reassembled size as it grows — so a message that outgrows the cap is closed `1009` without ever being held in full.
* Binary frames are not used. A binary frame is a protocol error: the server closes `1003`, the agent closes `1000` carrying the reason `Binary frames are not supported` — a WebSocket client may only send `1000` or a code in `[3000, 4999]`, so it states the cause in the reason instead.

## 3. Messages

| Direction | `type` | Purpose |
|---|---|---|
| agent → Central | `agent.register` | Identity, tool registry and host inventory |
| Central → agent | `agent.registered` | Acknowledgement and limits |
| agent → Central | `heartbeat.ping` | Liveness |
| Central → agent | `heartbeat.pong` | Liveness answer |
| agent → Central | `hosts.updated` | Full replacement of the host inventory |
| Central → agent | `tool.invoke` | Run a tool |
| agent → Central | `tool.result` | Tool succeeded |
| agent → Central | `tool.error` | Tool failed |
| both | `error` | Protocol-level error |

### 3.1 `agent.register` (agent → Central)

```json
{
  "type": "agent.register",
  "protocolVersion": 1,
  "agent": {
    "name": "MetricsHub Agent",
    "version": "3.9.07",
    "edition": "Community",
    "hostName": "server-01",
    "osType": "linux",
    "arch": "amd64",
    "buildNumber": "abcdef12",
    "attributes": { "host.name": "server-01", "service.name": "MetricsHub Agent", "version": "3.9.07" }
  },
  "toolRegistryRevision": "sha256:…",
  "tools": [
    { "name": "ListHosts", "description": "…", "inputSchema": { "type": "object", "properties": {} }, "access": "read" }
  ],
  "hosts": [
    {
      "resourceKey": "paris-host1",
      "resourceGroup": "paris",
      "hostnames": { "ssh": "paris-host1.example.com" },
      "attributes": { "host.name": "paris-host1.example.com", "host.type": "linux" }
    }
  ]
}
```

| Field | Notes |
|---|---|
| `protocolVersion` | Version of this document implemented by the agent. Always `1` today |
| `agent.name` | Service name (`MetricsHub Agent`, `MetricsHub Enterprise Agent`, …) |
| `agent.version` | MetricsHub version; an explicitly configured `service.version` attribute wins over the built-in version |
| `agent.edition` | `Community` or `Enterprise` |
| `agent.hostName`, `agent.osType`, `agent.arch`, `agent.buildNumber` | Agent host identity; any may be absent |
| `agent.attributes` | Every resolved attribute: pre-built agent attributes, then the agent-level `attributes:`, then `central.attributes`, which win |
| `toolRegistryRevision` | `sha256:` + hex SHA-256 of the canonical JSON (sorted keys, no nulls) of `tools`. Equal tool sets give equal revisions |
| `tools[]` | Advertised tools, sorted by `name`: the agent's own tools and [`ListHostTools`](#351-listhosttools). `name` is unique. `inputSchema` is the JSON schema of the arguments object exactly as generated by the agent (Spring AI). A tool without arguments advertises `{"type":"object","properties":{}}`. `access` is the tool's class, `read` or `write`: the one its `@ToolAccess` declares. A tool whose class is unknown is not advertised. The protocol-extension and connector tools are **not** here: they apply to some hosts only, and `ListHostTools` lists them per host |
| `hosts[]` | Hosts the agent actually monitors (configured resources that failed validation are not advertised), sorted by `resourceGroup` then `resourceKey`. A host is identified by the pair (`resourceGroup`, `resourceKey`): a resource key is unique only within its group. `hostnames` maps a protocol name (`ssh`, `snmp`, `wmi`, …) to the host name configured for it; `attributes` are the resource attributes |

The tool list, with what `ListHostTools` lists for a host, is the **only** source of truth for what Central may invoke on this agent. Tools listed in the agent's `central.tunnel.excludedTools` are never advertised nor listed.

### 3.2 `agent.registered` (Central → agent)

```json
{ "type": "agent.registered", "heartbeatIntervalSeconds": 30, "maxPayloadBytes": 8388608, "maxInFlight": 4 }
```

| Field | Notes |
|---|---|
| `heartbeatIntervalSeconds` | Interval the agent must use for `heartbeat.ping`; overrides the agent configuration. Accepted range **1..3600**; a value outside it is **clamped to the nearest bound**, not replaced by the agent's configuration — a server cannot see what an agent configured, so falling back to it would make two agents answer the same registration at different rates. `0` or absent means "not specified", and only then does the agent's own `heartbeatInterval` apply (clamped to the same range) |
| `maxPayloadBytes` | Largest text **message** the server accepts, counted in UTF-8 bytes after any WebSocket fragments are reassembled. A `tool.result` that would exceed it is replaced by `tool.error` `RESULT_TOO_LARGE`. It bounds what the agent *sends*; the agent also keeps a fixed 8 MiB bound on what it *buffers*, and this value can only lower that one — a server saying a larger number is describing its own buffers, not raising the agent's |
| `maxInFlight` | Maximum number of concurrent `tool.invoke` the agent executes; additional ones are refused with `TOO_MANY_INFLIGHT` |

### 3.3 `heartbeat.ping` / `heartbeat.pong`

No payload. Sent by the agent every `heartbeatIntervalSeconds`; the server answers immediately. Both sides treat **any** inbound frame as proof of liveness.

### 3.4 `hosts.updated` (agent → Central)

```json
{ "type": "hosts.updated", "hosts": [ … ] }
```

Full replacement of the inventory, same element shape as `agent.register.hosts`. Sent when the agent configuration changed and the resulting inventory differs. The tool registry is refreshed on reconnection only: an agent whose advertised tools changed on a configuration reload reconnects to re-register (`tools.updated` is reserved for a future version). The connector and protocol tools follow the loaded connectors and extensions but are not in the registry: a reload that changes one of their declarations reconnects too, and one that leaves them as they were does not. Which of them apply to a host also changes without any reload, as detection runs: Central asks `ListHostTools` again for each conversation turn and keeps no answer longer. The agent runs a connector tool on whichever of the host's resources declares it as advertised, without checking detection again: which host a call may target is Central's to check, against the answer of the current turn.

### 3.5 `tool.invoke` (Central → agent)

```json
{ "type": "tool.invoke", "requestId": "b1e4…", "tool": "PingHost", "arguments": { "hostname": ["server-01"] }, "timeoutMs": 60000 }
```

| Field | Notes |
|---|---|
| `requestId` | Opaque correlation id, unique per invocation, echoed in the answer |
| `tool` | An advertised tool name, or one `ListHostTools` listed, matched exactly (case-sensitive) |
| `arguments` | JSON object matching the advertised `inputSchema`; `{}` for a tool without arguments |
| `timeoutMs` | Deadline enforced by **both** sides: the agent aborts the tool and answers `TIMEOUT`; the server stops waiting and discards a late answer |

### 3.5.1 `ListHostTools`

An advertised `read` tool Central invokes like any other, to learn which protocol-extension and connector tools apply to one host: those of the protocols configured on it (an extension's tools need one of its configurations there) and of the connectors detected on it. Central asks when it needs a host's tools, keeps the answer for as long as it needs it, and never stores it. The agent's own MCP server does not advertise it: its clients learn a host's tools from `GetHostDetails` with `toolSchemas` (below), and run them with `InvokeHostTool` (a destructive tool excepted, which that server advertises on its own), unless it is set to advertise every protocol-extension and connector tool (`mcp.host-tools.advertised`).

```json
{ "type": "tool.invoke", "requestId": "c7d2…", "tool": "ListHostTools", "arguments": { "hostname": "server-01" }, "timeoutMs": 60000 }
```

`hostname` is the host as configured in MetricsHub, the name the host's tools take. The `result` lists the tools sorted by `name`, each with the same shape and `access` as `agent.register.tools[]` (a protocol-extension or connector tool is `write` when it changes the state of a host, `destructive`, and `read` otherwise):

```json
{ "type": "tool.result", "requestId": "c7d2…", "result": { "hostname": "server-01", "tools": [ { "name": "ipmi_sel", "description": "…", "inputSchema": { … }, "access": "read" } ] }, "durationMs": 4 }
```

A host the agent does not monitor is answered `EXECUTION_ERROR`, a missing `hostname` `INVALID_ARGUMENTS`. Listing `ListHostTools` in `excludedTools` withdraws every protocol-extension and connector tool from Central.

`GetHostDetails`, invoked over the tunnel, names in each host's `tools` what `ListHostTools` would list for that host, the destructive tools included and the excluded ones left out. Its optional `toolSchemas` argument, meant for the clients of the agent's own MCP server, adds `toolSchemas` to the result: each of those tools once, by name, with its `description`, its `access` and its `inputSchema` without `hostname`, and only its `access` for a `write` tool. Without it, the result has no `toolSchemas`. Central needs none: `ListHostTools` describes the tools.

### 3.6 `tool.result` (agent → Central)

```json
{ "type": "tool.result", "requestId": "b1e4…", "result": { … }, "durationMs": 812 }
```

`result` is the JSON the tool returned, unmodified.

A protocol-extension or connector tool returns one entry per host, in the order asked. The `response` of a host is a table, a text, or an error; `type`, the first field, tells a table from a text. `columns` is empty when the names are not known (a `SELECT *`), so a row may hold more cells than `columns` has names.

```json
{
  "hosts": [
    { "hostname": "server-01", "response": { "type": "table", "columns": ["ID", "2"], "rows": [["1", "eth0"]] } },
    { "hostname": "server-02", "response": { "type": "text", "text": "Linux" } },
    { "hostname": "server-03", "response": { "error": "No valid snmp configuration found for server-03." } }
  ],
  "errorMessage": null
}
```

A call refused before any host is contacted (no `hostname`, an invalid argument) is `{ "hosts": [], "errorMessage": "…" }`.

### 3.7 `tool.error` (agent → Central)

```json
{ "type": "tool.error", "requestId": "b1e4…", "code": "TOOL_NOT_AVAILABLE", "message": "…" }
```

| `code` | Meaning |
|---|---|
| `TOOL_NOT_AVAILABLE` | Neither advertised nor a protocol-extension or connector tool of this agent (excluded, or unknown) |
| `INVALID_ARGUMENTS` | Arguments rejected by the tool binding |
| `EXECUTION_ERROR` | The tool threw |
| `TIMEOUT` | `timeoutMs` elapsed |
| `RESULT_TOO_LARGE` | Serialized result larger than `maxPayloadBytes` |
| `TOO_MANY_INFLIGHT` | `maxInFlight` invocations already running |

### 3.8 `error` (both directions)

```json
{ "type": "error", "code": "UNKNOWN_MESSAGE_TYPE", "message": "…" }
```

Informational; never closes the connection by itself.

## 4. Lifecycle

```
          ┌──────────┐  open + register   ┌────────────┐  agent.registered  ┌───────────┐
 start ──►│CONNECTING│───────────────────►│REGISTERING │───────────────────►│ CONNECTED │
          └────┬─────┘                    └─────┬──────┘                    └─────┬─────┘
               │ failure                        │ close / timeout                 │ close / idle
               ▼                                ▼                                 ▼
          ┌──────────┐  backoff with jitter (RetrySchedule), capped at 10 min
          │ BACKOFF  │◄─────────────────────────────────────────────────────────────┘
          └──────────┘
```

* **One session per agent.** When a second connection registers the same uid, the server adopts it immediately -- invocations route to it from that moment -- and closes the previous one with `4001` once the newcomer has proved usable, within one sweep interval (half the heartbeat). If the newcomer turns out to be gone or its secret withdrawn in the meantime, the previous session takes the uid back instead of being closed, so a rotation cannot leave an agent holding a good secret with no tunnel. An agent receiving `4001` must not reconnect immediately: another instance owns the identity (duplicate uid file, cloned VM); it retries with backoff and logs a warning.
* **Heartbeat.** The agent pings every `heartbeatIntervalSeconds`. Either side closes a connection idle for more than 2.5 × the interval with `4003`.
* **Reconnection.** After any close the agent re-registers from scratch: the server treats every `agent.register` as the complete current state (tools and hosts). This is how an upgraded agent replaces its previous tool registry.
* **Shutdown.** The agent closes with `1000`; the server closes with `1001` when it shuts down.

| Close code | Sent by | Meaning |
|---|---|---|
| `1000` | agent | Normal shutdown |
| `1001` | server | Server going away |
| `1002` | server | Protocol version the server does not implement, after `error` `UNSUPPORTED_PROTOCOL_VERSION`; or a message other than `agent.register` before registering, after `error` `REGISTRATION_REQUIRED`; or a second `agent.register` on a registered connection, after `error` `ALREADY_REGISTERED` |
| `1003` | server | Unsupported data (binary frame); the agent closes `1000` with the reason instead |
| `1009` | server | Reassembled message larger than `maxPayloadBytes` |
| `1013` | server | The server cannot record the registration now (its backlog is full); retry with backoff |
| `4001` | server | Superseded by a newer session for the same uid |
| `4002` | server | No `agent.register` within 10 s |
| `4003` | either | Heartbeat timeout |
| `4004` | server | The agent secret this tunnel presented is no longer configured, or its credential was revoked |
| `4006` | server | The agent's token expired; the agent renews it and reconnects at once |
| `4005` | server | The agent was deleted in Central; reconnecting registers it as new |

## 5. Tool invocation

Server-side checks happen **before** anything is sent, in this order: a session for that agent on this server → tool present in the *runtime* registry of that session, or listed for the host by `ListHostTools` through that same session → arguments valid against the advertised (or listed) schema → the tool's class: the MetricsHub team's, else the `access` the agent declares, refused when there is neither → the caller's permission for that class (`tools:read` or `tools:write`) and an unexpired token → an approval for a `write` tool → the `tool.invoke` message within `maxPayloadBytes` → fewer than `maxInFlight` invocations open on that agent. Only then does `tool.invoke` leave the server. The agent re-validates: exact tool name, in-flight cap, timeout, payload cap.

Both sides bound the invocation with the same `timeoutMs`; there is no cancel message. A `tool.result` or `tool.error` whose `requestId` is unknown (already timed out, or from a superseded session) is logged and dropped.

## 6. Compatibility rules

1. Adding a message type, a property or an error code is a **minor** change: peers ignore what they do not know and answer unknown types with `error`. `protocolVersion` stays `1`.
2. Removing or renaming a property, or changing its type, is a **major** change and increments `protocolVersion`. A server refusing a version closes with `1002` after sending `error` `UNSUPPORTED_PROTOCOL_VERSION`.
3. Tool contracts belong to the agent: a tool's `inputSchema` may differ between agents. The server must validate against the schema advertised by the target agent, never against one definition shared across agents.
4. The golden fixtures in `metricshub-agent/src/test/resources/tunnel/` pin the wire shape; changing them requires the same change in the Central repository.

## 7. Security

| Decision | Rationale |
|---|---|
| The agent always dials out; the server never connects to the agent | No inbound firewall rule on monitored sites |
| Only the advertised tools and the protocol-extension and connector tools are invokable, and `excludedTools` removes a tool from both | The tool registry is the security boundary; an operator can withdraw a capability without touching Central |
| The local flag `metricshub.mcp.tool.destructive.enabled` gates only the agent's own MCP server and chat: every tool, the destructive ones included, is offered to Central, which decides itself (its tool classes, the user's permissions, an approval for every `write` tool) before invoking one | A remotely invoked tool never has more rights than a locally invoked one |
| Limits (`timeoutMs`, `maxPayloadBytes`, `maxInFlight`) are enforced on both sides | A misbehaving peer cannot exhaust the other |
| Credentials travel only in the handshake headers, over TLS, to the configured endpoint | Same convention as `central.headers`; values may be keystore-encrypted |
| Approvals for sensitive tools are decided in Central, between Central and its users | The agent cannot tell an approved call from any other; the policy lives where the users are |
