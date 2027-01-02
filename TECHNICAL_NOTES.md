# Technical Notes

Detailed behavior and configuration notes for MetricsHub Community.

- [MCP Server](#mcp-server)
- [listFiles and readFile sources](#listfiles-and-readfile-sources)
- [Where commands run](#where-commands-run)
- [Local command and SSH health checks](#local-command-and-ssh-health-checks)
- [Job timeout](#job-timeout)
- [Protocol requests counter](#protocol-requests-counter)

## MCP Server

The agent exposes its tools to AI assistants through an MCP server on the web port (`31888` by default, HTTPS, authenticated with an API key created by `metricshub-api-key create <alias>` and passed as `Authorization: Bearer <key>`):

| Transport | Endpoint | Status |
| --- | --- | --- |
| Streamable HTTP (recommended) | `https://<host>:31888/mcp` | Default since 3.9.07 (`spring.ai.mcp.server.protocol: STREAMABLE`) |
| HTTP with SSE (legacy) | `https://<host>:31888/sse` then `POST /mcp/message` | Served alongside for existing clients; hardened against clients that reconnect their event stream without re-initializing |

The legacy transport can be tuned or disabled under the `web:` section of `metricshub.yaml`:

| Setting | Default | Description |
| --- | --- | --- |
| `mcp.sse.enabled` | `true` | Serve the legacy SSE endpoints next to `/mcp` (ignored when `spring.ai.mcp.server.protocol` is `SSE`, where they are the only endpoints) |
| `mcp.sse.message-timeout` | `5m` | Maximum wait for the handling of one message posted on `/mcp/message` (answered with HTTP 504 afterwards; the handling itself is not interrupted) |
| `mcp.sse.ping-timeout` | `5m` | A session whose keep-alive ping is not answered within this delay is closed |
| `mcp.sse.initialization-timeout` | `2m` | A session that never completes the `initialize` handshake is closed after this delay |
| `spring.ai.mcp.server.keep-alive-interval` | `30s` | Keep-alive ping interval of the legacy SSE transport (`spring.ai.mcp.server.streamable-http.keep-alive-interval` for Streamable HTTP) |

### Result of a connector or protocol tool

On both transports, a connector tool (`<connector>_<tool>`) or a protocol tool (`<extension>_<tool>`) answers with one text content block per host, in the order of the `hostname` argument, and no longer with one JSON document. A client that parsed that JSON must read the text instead:

- Each block starts with `## <hostname>`.
- A table is a GitHub-flavored Markdown table. Its header is the column names, `Column N` for a column without a name. In a cell, `|` is written `\|` and a line break `<br>`.
- A text is the text as it is.
- An error on a host is `Error: <message>`.
- An error of the whole call (no hostname, an invalid argument) is one block with the message, flagged `isError`.

The other tools (`ListHosts`, `PingHost`, `GetMetricsFromCacheForHost`...) still answer with their JSON.

### Metrics of some monitor types only

`CollectMetricsForHost` and `GetMetricsFromCacheForHost` take an optional `monitorTypes` argument: the monitor types to return. The other types are left out before the answer is built, so a large host (for example one with hundreds of volumes) answers with only what was asked for.

```json
{ "hostname": ["stor01"], "monitorTypes": ["fan", "temperature"] }
```

- A type is named as it appears in the answer (`host`, `cpu`, `disk_controller`, `fan`...), and matched exactly: `Fan` does not match `fan`.
- Without `monitorTypes`, or with an empty list, every monitor type is returned, as before.
- A type the host does not have is ignored. When none of the types asked for is on the host, the answer for that host is an error naming the types it has:

  ```json
  { "errorMessage": "No monitor of type [volumes] on this host. Monitor types present: fan, host, physical_disk, volume." }
  ```

## listFiles and readFile sources

The `listFiles` and `readFile` sources access the files of a resource without any connector command:

- On the machine running MetricsHub (localhost), MetricsHub reads its own files, whatever the protocols configured.
- Over SSH, through the SFTP subsystem of the SSH server (`Subsystem sftp` in `sshd_config`, enabled by default).
- Over WinRM, through the WinRM channel.

WMI alone gives no access to files. `*` and `?` match within a single path segment, and only regular files are
returned. On Linux and UNIX, names are case-sensitive and a wildcard in a directory segment does not match hidden
(dot-prefixed) directories, as in a shell glob. On Windows, names are case-insensitive. With `log: true`, `readFile`
returns only the lines added since its previous poll. With `modifiedSince: lastPoll`, `listFiles` returns only the
files modified since its previous poll, measured against the highest modification time it listed, on the clock of the
resource: its first poll returns no file and only sets that mark, so the listing is a stream of changes, not an
inventory. The `readOnly` column is the DOS attribute on Windows, and on Linux and UNIX means that the file has no write
permission bit for anyone.

A source opens one SSH or WinRM connection, shared by all its `executeForEachEntryOf` entries and closed once they are
done. Over WinRM, the requests of parallel entries (`maxParallel`) run one at a time on that connection.

## Where commands run

The engine decides who runs a `commandLine` source or criterion, from the protocols of the resource (`HostConfiguration.runsCommandsLocally`). It runs the commands of the machine running MetricsHub itself (`LocalCommandTransport`). The other commands go through the extension of a protocol (`ICommandTransportExtension`):

| Protocol | Extension | Job |
| --- | --- | --- |
| `localCommand` | `metricshub-oscommand-extension` | The configuration of the commands that the engine runs on the MetricsHub machine, and their health check |
| `ssh` | `metricshub-ssh-extension` | Commands and files over SSH |
| `winrm` | `metricshub-winrm-extension` | WQL, commands and files over WinRM, localhost included |
| `wmi` | `metricshub-wmi-extension` | WQL everywhere, commands on remote hosts only |

The first case that matches applies:

| Case | Who runs the command |
| --- | --- |
| Emulated resource | The recording, for a command with `executeLocally: true` too |
| `executeLocally: true`, with `localCommand` or `ssh`; on localhost, `wmi` or `winrm` is enough | The engine, on the MetricsHub machine |
| `executeLocally: true`, without these protocols | Nobody: the error asks to add `localCommand` |
| Localhost, with `localCommand` or `ssh`, or with `wmi` and no `winrm` | The engine, as the user of the agent |
| Localhost, with `winrm` | WinRM, as the configured user |
| Remote host known to be Windows, or without `ssh` | `winrm`, otherwise `wmi`, otherwise `ssh` |
| Other remote host | `ssh` |

A resource with none of these four protocols runs no command, even on localhost, and the detection does not test the connectors that collect with `commandLine` sources only. `CommandRoutingTest` (`metricshub-agent`) checks these rules with the real extensions.

A resource is localhost when all its protocols target the MetricsHub machine. When it has `localCommand` or `wmi`, and neither `ssh` nor `winrm`, its other protocols may target another address, such as `ipmi` the management card of the machine. Without a declared `host.type`, the connectors of a management card are then tested too, except those that run commands: they would run on the machine itself.

The settings of a command that the engine runs on the MetricsHub machine (`CommandSettings.local`):

- **Macros**: `%{HOSTNAME}`, `%{USERNAME}` and `%{PASSWORD}` come from `localCommand`. When it has no username and the resource has `ssh`, the three come from `ssh`. The command itself always runs as the user of the agent.
- **Sudo**: the settings of `localCommand` only.
- **Timeout**: the one of `localCommand`, otherwise of `ssh`, `wmi` or `winrm`, in this order.

A command over SSH uses the account of `ssh`, the longer timeout of `ssh` and `localCommand`, and the sudo settings of `localCommand` when `ssh` does not enable sudo (`CommandSettings.ssh`).

A remote resource with `ssh` and without `localCommand` still runs the commands with `executeLocally: true`, and logs a warning at each detection: MetricsHub 5.0.00 will require `localCommand`.

On localhost, WMI ignores its username and password, with a warning in the log: Windows accepts no credentials on a local connection. The WQL queries run as the user of the agent.

## Local command and SSH health checks

### Local execution

A local resource identifies the machine running MetricsHub, whether through `localhost`, a loopback address, or a hostname/IP address resolving to a local network interface. The hostname does not need to be the literal `localhost`.

The guided configuration UI and MCP checks validate that the configuration matches the requested protocol before executing it: a `localCommand` configuration alone cannot satisfy an SSH check, and vice versa.

For SSH-configured local resources, MetricsHub preserves the local command execution optimization used during collection. A successful local check confirms that commands can execute through this collection path; it does not validate the SSH daemon or credentials. Requesting an SSH check does not force a network connection when local execution is used.

### Collection metrics

| Configuration and execution path | Health check | Protocol label |
| --- | --- | --- |
| `localCommand` without SSH, local resource | Local shell command | `localcommand` |
| `localCommand` only, remote resource with a detected connector whose criteria run locally | Local shell command | `localcommand` |
| SSH configured, criteria executed locally only | Local shell command | `localcommand` |
| SSH configured, remote command execution | Command over SSH | `ssh` |

The protocol label identifies the transport the check really exercises. When the detected connectors only run their commands on the collector (criteria with `executeLocally: true`, which run a vendor utility that reaches the device itself), the health check does not contact the host over SSH, nor does the clock offset read the host time over SSH: the local shell check is reported as `localcommand`, so that an `ssh` series no longer reports a check that ran on the collector. A local resource whose connectors run commands remotely (Linux) is still checked over SSH (loopback) and reported as `ssh`. When commands run both locally and remotely, the check follows the SSH path and is reported as `ssh`. When both `ssh` and `localCommand` are configured for collection, only the SSH extension runs the check, so that the resource keeps one series. A localhost with neither (`wmi` only, for example) runs local commands but reports no `localcommand` series.

A performed check reports `metricshub.host.up{protocol="localcommand", check="connectivity"}` or `metricshub.host.up{protocol="ssh", check="connectivity"}` as `1` on success and `0` on failure. A successful local check therefore contributes to `metricshub.host.observed=1`, just like any other successful protocol check. The observed metric is `0` if no protocol check succeeds.

Every protocol check reports these two series of `metricshub.host.up`:

* `check="connectivity"`: the service answers. An extension with a connectivity probe sends it without credentials; an extension without one runs its usual check, credentials included, and reports it under this series.
* `check="authentication"`: the configured credentials are accepted. It is emitted only when the extension gives an authentication verdict after a successful connectivity probe; it is absent when the credentials were not checked, and never emitted when the service does not answer.

`metricshub.host.observed` is `1` when at least one protocol answers and its credentials are not refused: a protocol whose `check="authentication"` series is `0` does not count, and a protocol without an authentication series counts on its connectivity alone.

`metricshub.host.up`, `metricshub.host.response_time` and `metricshub.connector.status` carry `server.port`, so that the resources of one host on different ports (several vLLM servers, for example) write different series. On `metricshub.host.up` and `metricshub.host.response_time`, it is the port of the configuration of the protocol (its default when none is set, for JDBC the port of its `url`). On `metricshub.connector.status`, it is the port of the configurations whose sources the connector uses, when they have exactly one (the commands of a remote Windows host run through WinRM, otherwise WMI): a connector that uses no port (IPMI, WMI, the commands that the engine runs itself, the files of localhost), or ports that differ, gets none. The other metrics and the resource attributes do not carry it.

For a remote resource configured with `localCommand` and without SSH, the health check is skipped when the resource has another protocol, which tells whether the device answers, or when no detected connector has a criterion with `executeLocally: true`: no local host-up metric is emitted, and the skipped check does not count as a successful observation. When one has, the check only confirms that the MetricsHub machine runs commands: the criteria of the connector tell whether the device answers.

### Timeout of the local check

The local health check uses the timeout of SSH when it is configured, otherwise the one of `localCommand`, including an override supplied by the guided UI or MCP. If the configured timeout is absent or not positive, it defaults to 30 seconds.

## Job timeout

When a detection, discovery or collect exceeds `jobTimeout`:

- No new request is sent to the resource until the next job. A request already in progress is abandoned at once and counts as `timeout`.
- The metrics collected before the timeout are kept. The remaining sources and monitors are skipped for this cycle.
- The session that the job opened on the resource is closed.
- The log reports `operation timed out`, and the abandoned requests are counted as `timeout` in `metricshub.host.requests`.

## Protocol requests counter

`metricshub.host.requests` (self-monitoring) is a cumulative counter per resource, with `operation_type` and `state` attributes.

### Operation types

`http` (HTTP and HTTPS), `ipmi`, `jdbc`, `jmx`, `localcommand` (local commands), `ping`, `snmp` (v1, v2c and v3), `ssh` (remote commands and remote files over SFTP), `wbem`, `winrm` or `wmi`.

### States

| State | The request... |
| --- | --- |
| `completed` | was answered, including with an empty result (no matching process, empty table, no SNMP value at this OID) or with a command that exits with a non-zero code |
| `timeout` | got no answer before the configured `timeout`, or was interrupted when its job ran out of time |
| `failed` | could not be sent (unknown host, connection refused), was rejected (authentication), or was answered with an error: HTTP status 400 or above (except a `401` to the HTTP connectivity probe, which sends no credentials and counts `completed`), WBEM, WMI or WinRM error, SQL error, IPMI completion code other than `00`, SFTP error |

### Counting rules

- **One count per request sent**: every retry is counted (HTTP retries, a new vCenter ticket after the previous one expired). Nothing is counted when no request is sent: a cached result (such as a valid vCenter ticket), a query or URL rejected before sending, a wait for an SSH connection slot, or a request not started because its job had already run out of time.
- **Composite requests count once**: an SNMP `walk` or `table`, a JMX fetch (connection, query and attributes), a JDBC query (connection, query and results), a WMI query (connection and query) or an IPMI session (sensors, SEL). When the protocol library returns a partial result (for example, a sensor that could not be read), the request counts as `completed`.
- **Health checks count**: a health-check request can be `failed` while the protocol is still reported up (for example, an HTTP `404` answer to the connectivity probe).
- **One outcome per request**: a request that answers after its timeout is counted once, as `timeout`.
- **Resource attribution**: requests are counted for the configured resource, even when the protocol configuration overrides the `hostname` or goes through a vCenter server.
- **Counter lifecycle**: the counters start at `0` when MetricsHub starts, when the resource is added or its configuration changes, or when a global setting changes (the agent restarts internally). A protocol appears after its first request, then with its three states.
- **Not counted**: requests sent by the CLI tools, the Web UI or the MCP tools, and emulated resources.

### Protocol limits

Some protocols do not tell every outcome apart:

- **Ping**: an unreachable host and a host that does not answer both return no answer: the request counts as `timeout` when it took the whole timeout, as `failed` otherwise.
- **SNMP v1 and v2c**: a wrong community or an unreachable agent gets no answer and counts as `timeout`.
- **SNMP** `walk` and `table`: an agent that stops answering after the first request returns a partial result, which counts as `completed`.
- **JDBC**: a health check whose connection validation times out counts as `failed`.
- **IPMI**: a BMC that does not answer the session setup counts as `failed`.
- **JMX** and **WBEM**: a TCP connection that times out at the operating system level counts as `failed`.
- **WMI**: a WMI provider that times out while the results of a query are read counts as `failed`.
