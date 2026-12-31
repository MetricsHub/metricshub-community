># Central Fleet Management — OpAMP and Tunnel

**Audience:** maintainers of the MetricsHub Community Edition.
**Scope:** the two channels an agent opens toward its fleet — the embedded OpAMP client (`metricshub-opamp-client`), which reports status and health and performs automatic package upgrades ([§1](#1-what-fleet-management-means-here)-[§12](#12-test-map)), and the Central tunnel, over which the agent advertises its tools and hosts and runs the tools Central invokes ([§13](#13-central-tunnel)).

This document starts generic and drills down progressively:

| Section | Level |
|---|---|
| [1. What fleet management means here](#1-what-fleet-management-means-here) | Bird's eye |
| [2. Module map](#2-module-map) | Modules |
| [3. Protocol — messages currently supported](#3-protocol--messages-currently-supported) | Wire |
| [4. Component responsibilities](#4-component-responsibilities) | Classes |
| [5. Workflows](#5-workflows) | Sequences |
| [6. Upgrade state machine](#6-upgrade-state-machine) | States |
| [7. Threading model](#7-threading-model) | Runtime |
| [8. On-disk state](#8-on-disk-state) | Persistence |
| [9. Configuration reference](#9-configuration-reference) | Operator |
| [10. Security decisions](#10-security-decisions) | Hardening |
| [11. Extending the client](#11-extending-the-client) | Contributor |
| [12. Test map](#12-test-map) | Verification |
| [13. Central tunnel](#13-central-tunnel) | Second channel |

---

## 1. What fleet management means here

MetricsHub agents are managed remotely through **OpAMP** (Open Agent Management Protocol). Two capabilities are implemented today:

1. **Observation** — every agent reports *who it is* (`AgentDescription`), *how it is doing* (`ComponentHealth`) and *what it has installed* (`PackageStatuses`).
2. **Automatic upgrade** — the server offers a package (`PackagesAvailable`); the agent downloads, validates, installs it through a detached runner, restarts, and reports the verdict.

Remote configuration is **not** implemented (see [§3.4](#34-not-implemented)).

### 1.1 Connection model

```mermaid
flowchart LR
    subgraph Fleet["Managed fleet"]
        A1["MetricsHub Agent A"]
        A2["MetricsHub Agent B"]
        A3["MetricsHub Agent N"]
    end

    S["OpAMP Server<br/>fleet management backend"]
    R["Package repository<br/>HTTPS"]

    A1 -->|"1 - POST AgentToServer<br/>application/x-protobuf"| S
    S -.->|"2 - ServerToAgent<br/>in the HTTP response body"| A1
    A2 --> S
    A3 --> S
    A1 -->|"3 - GET package<br/>HTTPS, SHA-256 verified"| R
```

Three properties drive the whole design:

* **The agent always dials out.** The server never opens a connection to an agent. Only outbound HTTPS egress is required — no inbound firewall rule, no listener on the agent side.
* **Plain HTTP transport, not WebSocket.** One `POST` carries the agent's status *up* and the server's instructions *down*, in the same request/response pair. The server cannot push or wake an agent: an offer waits server-side until the agent's next poll.
* **The agent decides.** Every server instruction is an *offer*. The agent validates it against its own local policy (`central.upgrade:` section) and may refuse it. A compromised server cannot make the agent fetch credentials-bearing downloads from an arbitrary host ([§10](#10-security-decisions)).

### 1.2 Poll cadence

| Situation | Next poll |
|---|---|
| Nominal | `central.opamp.pollInterval` (default 30 s) |
| Server set the `ReportFullState` flag | Immediately, with the full state |
| Terminal package status reached (`Installed` / `InstallFailed`) | Immediately, via `OpampClient.pollNow()` |
| Transport failure or HTTP != 200 | Exponential backoff with jitter, capped at 10 min, floored by `Retry-After` |
| HTTP 401, the first in a row | The client's `onUnauthorized` hook runs (the owner of the credential drops it), then the next attempt waits exactly `Retry-After`, or not at all without one, and the backoff does not grow. A second 401 in a row follows the backoff above |
| Server answered `ServerErrorResponse(Unavailable)` | Same backoff, floored by `RetryInfo.retry_after_nanoseconds` |
| Server answered `ServerErrorResponse(BadRequest / Unknown)` | Normal interval — the message is *not* retried |

---

## 2. Module map

```mermaid
flowchart TB
    subgraph agent["metricshub-agent"]
        direction TB
        App["OpAmpStartupHook<br/><i>StartupHook: wiring and shutdown hook</i>"]
        subgraph opamp_pkg["org.metricshub.agent.opamp"]
            Svc["OpAmpService<br/><i>lifecycle supervisor</i>"]
            MapD["OpAmpAgentDescriptionMapper"]
            MapH["OpAmpHealthMapper"]
        end
        subgraph upgrade_pkg["org.metricshub.agent.upgrade"]
            Adapter["opamp.OpampUpgradeAdapter<br/><i>protocol ⇄ domain bridge</i>"]
            Mgr["UpgradeManager<br/><i>upgrade pipeline</i>"]
            Support["download / validate / runner<br/>transaction / lock"]
        end
    end

    subgraph client["metricshub-opamp-client"]
        direction TB
        API["OpampClient · OpampClientCallbacks · OpampClientSettings"]
        Impl["impl.HttpPollingOpampClient<br/>impl.AgentToServerAssembler<br/>impl.PackageStatusAggregator"]
        Infra["http.OpampHttpTransport · retry.RetrySchedule<br/>state.InstanceUidStore · state.UuidV7"]
        Proto["generated protobuf<br/><i>src/main/proto/opamp/v1</i>"]
    end

    Ext1["OpAMP Server"]
    Ext2["Package repository"]

    App --> Svc
    App --> Mgr
    Svc --> API
    Svc --> MapD
    Svc --> MapH
    Adapter --> Mgr
    Svc -->|registers handler| Adapter
    API --> Impl
    Impl --> Infra
    Impl --> Proto
    Infra -->|HTTPS POST| Ext1
    Support -->|HTTPS GET| Ext2
```

### 2.1 Why two modules

| Module | Knows about | Deliberately does **not** know about |
|---|---|---|
| `metricshub-opamp-client` | The OpAMP wire protocol, protobuf, polling, retry, instance identity | MetricsHub, its configuration model, upgrades, installers |
| `metricshub-agent` | MetricsHub semantics: version, health, deployment kind, installers | Protobuf wire details, outside the two mapper classes and the adapter |

The seam is three interfaces owned by the client module and implemented by the agent module:

```mermaid
flowchart LR
    subgraph client_side["metricshub-opamp-client (SPI)"]
        H["OpampPackagesHandler<br/><i>server → agent</i>"]
        SK["PackageStatusSink<br/><i>agent → server</i>"]
        DC["PackageDownloadContext<br/><i>connection material</i>"]
    end
    subgraph agent_side["metricshub-agent"]
        AD["OpampUpgradeAdapter"]
        UM["UpgradeManager"]
    end
    AD -.implements.-> H
    AD -->|uses| SK
    AD --> UM
    UM -->|may reuse| DC
```

`metricshub-opamp-client` depends only on `protobuf-java`, `slf4j-api` and Lombok. The protobuf sources are the **vendored upstream opamp-spec protos** under [`src/main/proto/opamp/v1/`](metricshub-opamp-client/src/main/proto/opamp/v1/opamp.proto), compiled by `protobuf-maven-plugin`. The full spec is generated; only a subset is used ([§3](#3-protocol--messages-currently-supported)).

---

## 3. Protocol — messages currently supported

### 3.1 `AgentToServer` — what the agent sends

Assembled by [`AgentToServerAssembler.assemble()`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/impl/AgentToServerAssembler.java).

| # | Field | Sent | Populated by | When |
|---|---|---|---|---|
| 1 | `instance_uid` | ✅ always | `InstanceUidStore` (UUIDv7, persisted) | Every message |
| 2 | `sequence_num` | ✅ always | `AgentToServerAssembler` | Incremented on **every** assembled message, retries included |
| 3 | `agent_description` | ✅ | `OpAmpAgentDescriptionMapper` | Full-state report, or when the value changed since the last **acknowledged** report |
| 4 | `capabilities` | ✅ always | `HttpPollingOpampClient.computeCapabilities()` | Every message |
| 5 | `health` | ✅ | `OpAmpHealthMapper` | Same delta rule; suppressed when `central.opamp.reportHealth: false` |
| 6 | `effective_config` | ❌ | — | Not implemented |
| 7 | `remote_config_status` | ❌ | — | Not implemented |
| 8 | `package_statuses` | ✅ | `PackageStatusAggregator.toProto()` | Same delta rule; only when a packages handler is registered |
| 9 | `agent_disconnect` | ✅ | `AgentToServerAssembler.assembleDisconnect()` | Best-effort final message on `stop()` |
| 10 | `flags` | ❌ | — | Never set |
| 11 | `connection_settings_request` | ❌ | — | Not implemented |
| 12 | `custom_capabilities` | ❌ | — | Not implemented |
| 13 | `custom_message` | ❌ | — | Not implemented |
| 14 | `available_components` | ❌ | — | Not implemented |
| 15 | `connection_settings_status` | ❌ | — | Not implemented |

**Delta compression rule.** Fields 3, 5 and 8 are omitted when unchanged. The comparison baseline advances only in `commit()`, which runs **after** a successful exchange — so a value lost to a network failure is resent, never silently dropped. A `ReportFullState` flag or any transport failure calls `requestFullState()`, forcing the next message to carry everything.

#### Capabilities bitmask

| Capability | Advertised when |
|---|---|
| `ReportsStatus` (`0x1`) | Always — mandatory |
| `ReportsHealth` (`0x800`) | `central.opamp.reportHealth: true` (default) |
| `AcceptsPackages` (`0x8`) | A packages handler is registered: `central.upgrade.enabled` **and** the deployment is `deb`/`rpm`/`msi` |
| `ReportsPackageStatuses` (`0x10`) | Same condition as `AcceptsPackages` |

All other capability bits are 0, which is how the server learns not to send remote config, connection-settings offers or restart commands.

#### `AgentDescription` attributes

The reported attributes are merged in three layers, each overriding the previous:

1. the pre-built `AgentInfo` attributes;
2. the agent-level `attributes:` section of `metricshub.yaml` — the same precedence the agent applies to its self-observability resource;
3. the `central.attributes` section, which **always wins**: it tailors the identity exposed to the fleet manager without touching the attributes attached to the exported metrics. Both channels report it, because both read it from there.

| Attribute | Identifying | Source |
|---|---|---|
| `service.name` | ✅ | Agent attributes |
| `service.version` | ✅ | Agent `service.version` attribute, falling back to `version` |
| `host.name` | ✅ | Agent host name attribute |
| `host.arch` | ❌ | `System.getProperty("os.arch")` |
| `installer.type` | ❌ | `DeploymentDetector.detect()` → `deb`, `rpm`, `msi`, `archive`, `docker` |
| *every other agent attribute* | ❌ | `AgentInfo` (`os.type`, `host.type`, `agent.host.name`, `name`, `build_number`, `build_date`, `cc_version`), the agent-level `attributes:` and `central.attributes` (e.g. `site`, `env`, `fleet`) |

`installer.type` is what lets an OpAMP server pick the right artifact. Without it the server cannot tell a Debian host from an RPM host and must not offer anything. Blank values are skipped; a failed detection simply omits the attribute. A configured attribute overrides the derived one, so `host.arch` and `installer.type` can be forced from `metricshub.yaml`. Attributes are reported in a stable, sorted order so an unchanged configuration never looks like a change to the client.

#### `ComponentHealth`

| Field | Value |
|---|---|
| `healthy` | `ApplicationStatus.status == UP` |
| `status` | The application status string |
| `start_time_unix_nano` | JVM start time (`RuntimeMXBean`) |
| `status_time_unix_nano` | Now |
| `component_health_map["otel_collector"]` | Collector sub-status; healthy when `running` or `disabled` |
| `component_health_map["resources"]` | Only for an agent enrolled into Central: one state sheet per monitored resource (below) |

Resource counters, memory and CPU are **deliberately excluded** — they already flow through the OTLP self-monitoring pipeline.

The `resources` component (`OpAmpResourcesMapper`) is healthy when every resource is `ok`, its status is `<n> resources`, and it holds one entry per resource keyed `<resource_group>/<resource_key>`, the pair of the tunnel's host inventory, with `%` and `/` in a part written `%25` and `%2F` so that two resources never share a key. Each entry carries states and counts only, never a metric value nor a collect time, so an unchanged resource gives an equal entry and `health` is not sent again:

| Field | Value |
|---|---|
| `status` | `discovering` (no collect ended yet), `unreachable` (`metricshub.host.observed` = 0), `no_connector` (no connector `ok`), `critical` (a monitor `failed` or `missing`), `warning` (a monitor `degraded`, or a connector failed), else `ok` |
| `last_error` | What is wrong, at most 512 characters: the protocols that are down, the failed connector, or counts such as `1 fan failed, 1 physical disk degraded` |
| `status_time_unix_nano` | Time of the last status change |
| `start_time_unix_nano` | First time this agent process reported the resource |
| `attributes` | `host.name`, `host.type`, `os.type`, `metricshub.monitors.total` / `.failed` / `.degraded` / `.missing` (from `hw.status`), `metricshub.collect.late` (no collect ended for 2 collect periods, monotonic clock) |
| `component_health_map["connector:<id>"]` | `ok` or `failed`; `last_error` = start of the connector's `StatusInformation` |
| `component_health_map["protocol:<protocol>"]` | `up` or `down` (`not answering`, `credentials refused`), from `metricshub.host.up` |

It is read from the telemetry managers by the supervisor tick, without a lock, so the collect pool is never blocked. A failure of that read keeps the sheets reported last.

#### `PackageStatuses`

One entry, keyed `metricshub` (`UpgradeManager.PACKAGE_NAME`), built by [`OpampUpgradeAdapter.toPackageStatus()`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/opamp/OpampUpgradeAdapter.java).

| `PackageStatus` field | Sent | Source |
|---|---|---|
| `name` | ✅ | Constant `metricshub` |
| `agent_has_version` | ✅ | Running agent version |
| `agent_has_hash` | ✅ when known | Identity hash learned from a previous OpAMP-driven install (`installed-package.json`) |
| `server_offered_version` | ✅ during an attempt | `PackageAvailable.version` |
| `server_offered_hash` | ✅ during an attempt | `PackageAvailable.hash` |
| `status` | ✅ | Mapped from `UpgradeState` ([§6](#6-upgrade-state-machine)) |
| `error_message` | ✅ on failure | Upgrade failure cause |
| `download_details` | ✅ while downloading | `download_percent`, `download_bytes_per_second`, throttled to 1/s |
| `PackageStatuses.server_provided_all_packages_hash` | ✅ | Echo of the last **accepted** offer's `all_packages_hash` |
| `PackageStatuses.error_message` | ❌ | Not set — per-package errors are used instead |

The `all_packages_hash` echo is only updated once the handler accepted the offer. On failure the previous hash keeps being echoed, so the server sees the offer is unsynchronized and offers it again.

### 3.2 `ServerToAgent` — what the agent understands

Processed by [`HttpPollingOpampClient.processServerToAgent()`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/impl/HttpPollingOpampClient.java).

| # | Field | Handled | Effect |
|---|---|---|---|
| 1 | `instance_uid` | ✅ | Must match the request UID; a non-empty mismatch discards the whole message (multiplexing guard). Empty is tolerated |
| 2 | `error_response` | ✅ | `Unavailable` → backoff, state **not** committed, resent. `BadRequest`/`Unknown` → committed and not retried, per spec |
| 3 | `remote_config` | ⚠️ forwarded only | Delivered raw to `OpampClientCallbacks.onMessage`; no built-in handling |
| 4 | `connection_settings` | ⚠️ forwarded only | Same |
| 5 | `packages_available` | ✅ | Dispatched to the registered `OpampPackagesHandler` |
| 6 | `flags` | ✅ partially | Only `ServerToAgentFlags_ReportFullState` is acted on: full state, re-poll immediately. `ReportAvailableComponents` is ignored |
| 7 | `capabilities` | ⚠️ forwarded only | The agent does not adapt its behavior to server capabilities |
| 8 | `agent_identification` | ✅ | `new_instance_uid` adopted in memory **and** persisted. Rejected unless exactly 16 bytes — a malformed UID cannot poison the identity. For an enrolled agent, always refused: the uid is the one Central assigned at enrollment |
| 9 | `command` | ⚠️ forwarded only | `RESTART` is **not** implemented (`AcceptsRestartCommand` is not advertised) |
| 10 | `custom_capabilities` | ⚠️ forwarded only | — |
| 11 | `custom_message` | ⚠️ forwarded only | — |

> "Forwarded only" means the parsed message reaches `OpampClientCallbacks.onMessage(ServerToAgent)`, which the agent currently implements as a no-op (`OpAmpService.LoggingCallbacks` only overrides connectivity callbacks). That callback is the designated extension point.

#### `PackagesAvailable` fields consumed

| Field | Used | Note |
|---|---|---|
| `packages["metricshub"]` | ✅ | Any other key is ignored; an offer without this key is logged and dropped |
| `all_packages_hash` | ✅ | Echoed back after acceptance |
| `PackageAvailable.version` | ✅ | Target version, compared with the running one |
| `PackageAvailable.hash` | ✅ | Package **identity**; drives "already installed?" and is echoed as `server_offered_hash` |
| `PackageAvailable.type` | ❌ | Not inspected — `TopLevel` is assumed |
| `DownloadableFile.download_url` | ✅ | Validated against `central.upgrade.hostAllowlist` and the deployment's expected extension |
| `DownloadableFile.content_hash` | ✅ | Mandatory SHA-256, verified while streaming **and** recomputed from disk |
| `DownloadableFile.headers` | ✅ | Merged under locally configured `central.upgrade.downloadHeaders` — local wins ([§10](#10-security-decisions)) |
| `DownloadableFile.signature` | ❌ | Detached signatures unsupported. On Windows, MSI Authenticode is verified instead (`central.upgrade.msiSignatureSubjectContains`) |

### 3.3 Transport

| Aspect | Value |
|---|---|
| Method / content type | `POST`, `Content-Type: application/x-protobuf` |
| Client | JDK `HttpClient` ([`OpampHttpTransport`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/http/OpampHttpTransport.java)) |
| Success | HTTP 200 only; anything else is a transport failure |
| `Retry-After` | Parsed (delta-seconds or HTTP-date) and used as a backoff floor; after a first 401, as the exact delay ([§1.2](#12-poll-cadence)) |
| TLS | System trust store, or a PEM pinned via `central.certificateFile` |
| Auth | Arbitrary configured headers (typically `Authorization`), values decryptable from the MetricsHub keystore; or, through `OpampClientSettings.headersSupplier`, headers computed for each POST (a credential renewed while the client runs) |

### 3.4 Not implemented

| OpAMP feature | Status | What it would take |
|---|---|---|
| Remote configuration (`AcceptsRemoteConfig`, `ReportsEffectiveConfig`, `ReportsRemoteConfig`) | Not implemented | Handle `remote_config`, write `metricshub.yaml`, report `RemoteConfigStatus` + `EffectiveConfig` |
| Connection settings offers | Not implemented | Handle `connection_settings`, rewrite the `central:`/OTLP config, report `ConnectionSettingsStatus` |
| Restart command | Not implemented | Advertise `AcceptsRestartCommand`, handle `command` |
| Own telemetry redirection (`ReportsOwnMetrics/Traces/Logs`) | Not implemented | Reconfigure the OTLP exporters from the offer |
| Custom capabilities / messages | Not implemented | Advertise `CustomCapabilities`, exchange `CustomMessage` |
| Available components | Not implemented | Advertise and populate `available_components` |
| WebSocket transport | Not implemented | New `OpampTransport` implementation + server-push loop |
| Heartbeat capability | Not implemented | Honor `OpAMPConnectionSettings.heartbeat_interval_seconds` |

---

## 4. Component responsibilities

### 4.1 `metricshub-opamp-client`

| Class | Responsibility |
|---|---|
| [`OpampClient`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/OpampClient.java) | Public contract: `start` / `stop` / `setAgentDescription` / `setHealth` / `setPackagesHandler` / `packageStatusSink` / `pollNow` |
| [`OpampClientSettings`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/OpampClientSettings.java) | Immutable settings — endpoint, headers (defensively copied), CA file, poll interval, timeout, max backoff, instance-UID file, health toggle |
| [`OpampClientCallbacks`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/OpampClientCallbacks.java) | `onConnect` / `onConnectFailed` / `onErrorResponse` / `onMessage` — all defaulted, all invoked on the polling thread |
| [`HttpPollingOpampClient`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/impl/HttpPollingOpampClient.java) | **The engine.** Owns the polling chain and generation counter, capability computation, response dispatch, instance-UID adoption, disconnect, callback containment |
| [`AgentToServerAssembler`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/impl/AgentToServerAssembler.java) | Message construction and the delta/full-state compression rules (`assemble` / `commit` / `requestFullState`) |
| [`PackageStatusAggregator`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/impl/PackageStatusAggregator.java) | Thread-safe `PackageStatusSink`: status map, 1/s progress throttling, terminal-status fast poll, `all_packages_hash` echo |
| [`OpampHttpTransport`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/http/OpampHttpTransport.java) | One HTTP exchange; PEM trust material; header sanitation; `Retry-After` parsing |
| [`RetrySchedule`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/retry/RetrySchedule.java) | Exponential backoff with `[delay/2, delay]` jitter, capped, floored by server hints |
| [`InstanceUidStore`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/state/InstanceUidStore.java) / [`UuidV7`](metricshub-opamp-client/src/main/java/org/metricshub/opamp/client/state/UuidV7.java) | Stable agent identity across restarts **and upgrades**; atomic write (temp file + move) |

### 4.2 `metricshub-agent` — OpAMP side

| Class | Responsibility |
|---|---|
| [`OpAmpStartupHook`](metricshub-agent/src/main/java/org/metricshub/web/service/OpAmpStartupHook.java) | **The wiring**, as a `StartupHook`: reconcile pending upgrade → decide whether the deployment is upgradable → build handler → start `OpAmpService` → register shutdown hook. Runs on `ApplicationReadyEvent`, so the enterprise agent — which boots the same Spring context — needs no wiring of its own |
| [`MetricsHubAgentApplication`](metricshub-agent/src/main/java/org/metricshub/agent/MetricsHubAgentApplication.java) | Boots the agent context and the Spring server; no longer wires OpAMP itself |
| [`OpAmpService`](metricshub-agent/src/main/java/org/metricshub/agent/opamp/OpAmpService.java) | **Lifecycle supervisor.** Lives *outside* the restartable `AgentContext`. Every 30 s: re-reads `central.opamp`, rebuilds the client only on change, otherwise refreshes description and health |
| [`OpAmpAgentDescriptionMapper`](metricshub-agent/src/main/java/org/metricshub/agent/opamp/OpAmpAgentDescriptionMapper.java) | `AgentInfo` + `attributes:` + `central.attributes` + `DeploymentKind` → `AgentDescription` |
| [`OpAmpHealthMapper`](metricshub-agent/src/main/java/org/metricshub/agent/opamp/OpAmpHealthMapper.java) | `ApplicationStatus` → `ComponentHealth` |
| [`OpAmpResourcesMapper`](metricshub-agent/src/main/java/org/metricshub/agent/opamp/OpAmpResourcesMapper.java) | Telemetry managers → the `resources` component, for an agent enrolled into Central |
| [`OpAmpConfig`](metricshub-agent/src/main/java/org/metricshub/agent/config/OpAmpConfig.java) | The `central.opamp:` channel, resolved against the roof it hangs from |

**Why a supervisor rather than a context-scoped bean:** the MetricsHub configuration is hot-reloadable and rebuilds the whole `AgentContext`. Tying the OpAMP client to that lifecycle would drop the connection on every unrelated edit. The supervisor compares the `central.opamp` (and `central.upgrade.enabled`) values and rebuilds *only* when they actually change. A failed startup clears `activeConfig`, so the next tick retries — a transient error (missing CA file) doesn't disable OpAMP until restart.

### 4.3 `metricshub-agent` — upgrade side

| Class | Responsibility |
|---|---|
| [`OpampUpgradeAdapter`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/opamp/OpampUpgradeAdapter.java) | The bridge, both ways: `PackagesAvailable` → `PackageOffer`, and `UpgradeEvent` → `PackageStatus`. Also rebinds the sink when the client is rebuilt (`bindSink`, `republishSnapshot`) |
| [`UpgradeManager`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/UpgradeManager.java) | **The pipeline.** Offer admission, transaction persistence, download, validation, detached launch, and startup reconciliation |
| [`PackageOffer`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/api/PackageOffer.java) / [`UpgradeEvent`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/api/UpgradeEvent.java) | Protobuf-free domain records crossing the bridge |
| [`PackageDownloader`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/download/PackageDownloader.java) | Streaming HTTPS download to `.part`, SHA-256 while streaming, size cap, redirect policy, per-origin header binding, deadline watchdog |
| [`PackageValidator`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/validate/PackageValidator.java) | Offer admission (extension vs deployment kind, downgrade policy, mandatory SHA-256) and staged-file checks (size, re-hash from disk, disk-space preflight) |
| [`DeploymentDetector`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/runner/DeploymentDetector.java) / [`DeploymentKind`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/runner/DeploymentKind.java) | Is this host `DEB`, `RPM`, `MSI`, `ARCHIVE` or `DOCKER`? Only the first three are upgradable. Cached — but an indeterminate probe throws instead of caching a wrong verdict |
| [`RunnerLauncherFactory`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/runner/RunnerLauncherFactory.java) + `LinuxSystemdRunnerLauncher` / `WindowsScheduledTaskRunnerLauncher` / `UnsupportedRunnerLauncher` | Launch the **detached** installer that outlives the agent process |
| [`RunnerMarkers`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/runner/RunnerMarkers.java) | `runner.result` (`INSTALL_OK` / `INSTALL_FAILED …`) — the runner's verdict, read at the next startup |
| [`UpgradeTransactionStore`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/transaction/UpgradeTransactionStore.java) / [`UpgradeTransaction`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/transaction/UpgradeTransaction.java) | The crash-safe journal that survives the restart, plus the installed-package identity record |
| [`UpgradeLock`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/UpgradeLock.java) | One upgrade at a time |
| [`UpgradeDirectories`](metricshub-agent/src/main/java/org/metricshub/agent/upgrade/UpgradeDirectories.java) | Staging directory that survives the package upgrade itself |
| [`UpgradeConfig`](metricshub-agent/src/main/java/org/metricshub/agent/config/UpgradeConfig.java) | The `central.upgrade:` section |

---

## 5. Workflows

### 5.1 Startup and first report

The sequence below is driven by [`OpAmpStartupHook`](metricshub-agent/src/main/java/org/metricshub/web/service/OpAmpStartupHook.java), a [`StartupHook`](metricshub-agent/src/main/java/org/metricshub/web/service/StartupHook.java) that [`AgentStartupRunner`](metricshub-agent/src/main/java/org/metricshub/web/service/AgentStartupRunner.java) runs once on `ApplicationReadyEvent`. Both editions boot the same Spring context, so fleet management starts identically in each with no edition-specific bootstrap. One consequence worth knowing: OpAMP now starts only if the Spring context comes up.

```mermaid
sequenceDiagram
    autonumber
    participant App as OpAmpStartupHook
    participant UM as UpgradeManager
    participant Svc as OpAmpService
    participant AD as OpampUpgradeAdapter
    participant C as HttpPollingOpampClient
    participant St as InstanceUidStore
    participant T as OpampHttpTransport
    participant S as OpAMP Server

    App->>UM: new UpgradeManager(holder)
    App->>UM: reconcileOnStartup()
    Note over UM: Resolves any pending upgrade<br/>BEFORE anything is reported,<br/>so the verdict rides in message 1
    App->>UM: isPackageUpgradeSupported()
    UM-->>App: true for deb/rpm/msi
    App->>AD: new OpampUpgradeAdapter(upgradeManager)
    AD->>UM: setStatusListener(this::forwardEvent)
    App->>Svc: new OpAmpService(holder, adapter) + start()

    Note over Svc: supervise() runs every 30s.<br/>The first tick builds the client.

    Svc->>C: build from OpampClientSettings
    Svc->>C: setPackagesHandler(adapter)
    Svc->>AD: bindSink(client.packageStatusSink())
    Svc->>C: setAgentDescription(...) / setHealth(...)
    Svc->>C: start()
    C->>St: loadOrCreate()
    St-->>C: 16-byte UUIDv7
    C->>C: computeCapabilities()
    Svc->>AD: republishSnapshot()

    C->>T: send first AgentToServer — FULL state
    T->>S: POST /v1/opamp (application/x-protobuf)
    S-->>T: 200 + ServerToAgent
    T-->>C: TransportResponse
    C->>C: commit() · retrySchedule.reset() · onConnect()
```

Two ordering details worth preserving:

* `reconcileOnStartup()` runs **before** the client starts, so a `SUCCEEDED`/`FAILED` verdict from the previous process is part of the very first report.
* `republishSnapshot()` runs **after** `start()`, because the client seeds its statuses from a pre-start snapshot; a transition racing the handoff would otherwise be overwritten by the older snapshot.

### 5.2 Steady-state poll

```mermaid
sequenceDiagram
    autonumber
    participant Sup as OpAmpService<br/>supervisor thread
    participant C as HttpPollingOpampClient<br/>polling thread
    participant A as AgentToServerAssembler
    participant T as OpampHttpTransport
    participant S as OpAMP Server

    Sup->>C: setAgentDescription(...) / setHealth(...)
    Note over C: Stored in AtomicReferences —<br/>any thread may call these

    C->>A: assemble()
    A->>A: sequence_num++ · include changed fields only
    A-->>C: AgentToServer
    C->>T: send(bytes)
    T->>S: POST
    S-->>T: 200 + ServerToAgent

    alt instance_uid mismatch
        C->>C: discard, wait pollInterval
    else error_response
        C->>C: processErrorResponse() → backoff or normal
    else success
        C->>A: commit() — advance the delta baseline
        opt ReportFullState flag is set
            C->>A: requestFullState() → next poll immediate
        end
        opt agent_identification.new_instance_uid
            C->>C: adopt (16 bytes only) + persist
        end
        opt packages_available
            C->>C: dispatchPackagesAvailable()
        end
        C->>C: callbacks.onMessage(response)
    end
    C->>C: scheduleNext(delay, generation)
```

**The generation counter.** `pollGeneration` guards the single polling chain. `pollNow()` bumps it, which turns any pending or in-flight poll's rescheduling attempt into a no-op — so an urgent poll never forks the chain into two concurrent loops.

### 5.3 Package offer → upgrade → restart → reconciliation

This is the only flow that spans **two agent processes** and an external installer.

```mermaid
sequenceDiagram
    autonumber
    participant S as OpAMP Server
    participant C as OpampClient
    participant AD as OpampUpgradeAdapter
    participant UM as UpgradeManager<br/>upgrade worker thread
    participant V as PackageValidator
    participant D as PackageDownloader
    participant TX as UpgradeTransactionStore
    participant L as RunnerLauncher
    participant R as Detached runner<br/>systemd unit or scheduled task

    S-->>C: ServerToAgent.packages_available
    C->>AD: onPackagesAvailable(offer, sink, downloadContext)
    AD->>AD: extract the metricshub entry and its headers
    AD->>UM: onPackageOffer(PackageOffer)
    Note over AD,C: Returns immediately —<br/>the polling thread must not block
    C->>C: echo all_packages_hash

    UM->>UM: central.upgrade.enabled? same version+identity? lock.tryAcquire()
    UM->>V: validateOffer(...)
    Note right of V: extension vs deployment kind<br/>downgrade policy · mandatory SHA-256

    UM->>TX: write(UPDATE_AVAILABLE)
    UM-->>AD: UpgradeEvent → sink.report(InstallPending)

    UM->>TX: write(DOWNLOADING)
    UM->>D: download(offer, config, staging, progressListener)
    loop while streaming
        D-->>AD: onProgress(percent, bytes/s)
        AD-->>C: sink.reportDownloadProgress(...) — throttled 1/s
    end
    D-->>UM: staged .part → renamed on hash match

    UM->>TX: write(VALIDATING)
    UM->>V: validateStagedPackage(...)
    Note right of V: size bounds · SHA-256 recomputed<br/>from disk · disk-space preflight

    UM->>TX: write(READY_TO_INSTALL) then INSTALLING
    UM->>L: launch(transaction, stagedPackage, staging)
    L->>R: systemd-run --collect / schtasks /Run
    UM->>TX: write(RESTARTING)
    Note over UM: The lock and the transaction stay —<br/>the verdict is reconciled next startup

    R->>R: stop service · install package · start service
    R->>R: write runner.result
    R-x C: agent process is stopped

    Note over R,C: agent process restarts

    C->>UM: (new process) reconcileOnStartup()
    UM->>TX: read()
    UM->>UM: RunnerMarkers.readResult(staging)
    alt marker present and INSTALL_OK and target version running
        UM->>UM: SUCCEEDED — adopt installed identity
    else marker present otherwise
        UM->>UM: FAILED
    else no marker, deadline not elapsed
        UM->>UM: stay INSTALLING, retry in 30s
    else no marker, deadline elapsed, target version running
        UM->>UM: SUCCEEDED — runner died without reporting
    else
        UM->>UM: FAILED
    end
    UM->>TX: archive + delete staged file + release lock
    UM-->>C: first PackageStatus of the new process carries the verdict
    C->>S: AgentToServer (Installed or InstallFailed)
```

**Why a detached runner.** The installer must stop the very service that launched it. A child process would be killed with its parent's process tree, so:

| Platform | Mechanism | Script |
|---|---|---|
| Linux | `systemd-run --unit=metricshub-upgrade-<id> --collect` — a transient one-shot unit in its own cgroup. The script installs through whichever package manager it finds (`apt-get`, then `dnf`, then `yum`), falling back to `dpkg -i` / `rpm -U`, so the distribution's own dependency handling is used where it exists | [`metricshub-upgrade-runner.sh`](metricshub-assets/src/main/resources/linux/upgrade-runner/metricshub-upgrade-runner.sh) |
| Windows | One-shot Scheduled Task running as SYSTEM, outside the service's process tree (NSSM would otherwise kill it). The MSI is Authenticode-verified before `msiexec` runs | [`metricshub-upgrade-runner.ps1`](metricshub-assets/src/main/resources/windows/upgrade-runner/metricshub-upgrade-runner.ps1) + a generated `metricshub-upgrade-launch.cmd` wrapper |
| Archive / Docker | `UnsupportedRunnerLauncher` — defensive only; these deployments never advertise `AcceptsPackages` | — |

**Why the runner marker decides, not the running version.** Package hooks and MSI service controls can start the upgraded agent while the installer is still finalizing — and it may still fail afterwards. A running target version alone is therefore not proof of success. The marker is authoritative; the version check is the fallback once the deadline elapses. This also covers the same-version hotfix case, where comparing versions proves nothing.

### 5.4 Failure and recovery

```mermaid
flowchart TD
    P["pollOnce()"] --> X{"exchange"}
    X -->|"IOException / HTTP != 200"| F1["onTransportFailure()"]
    X -->|"200 + error_response"| F2["processErrorResponse()"]
    X -->|"200 + payload"| OK["commit() · reset() · onConnect()"]

    F1 --> RS["assembler.requestFullState()<br/>connected = false"]
    RS --> BO["retrySchedule.nextDelayAfterFailure(Retry-After)"]
    F2 --> T{"error type"}
    T -->|Unavailable| NC["do NOT commit — state is resent"] --> BO2["backoff floored by RetryInfo"]
    T -->|"BadRequest / Unknown"| CM["commit — never resend a rejected state"] --> NI["normal pollInterval"]

    BO --> SCH["scheduleNext(delay, generation)"]
    BO2 --> SCH
    NI --> SCH
    OK --> SCH
```

Backoff: `base << min(failures-1, 16)`, capped at `maxBackoff` (10 min), jittered into `[delay/2, delay]`, then raised to the server-provided floor if any. Reset on the first success.

Callback containment: every consumer callback runs inside `safely(...)`, which swallows anything short of a `VirtualMachineError`. A throwing callback must never break the polling chain — an exception escaping the loop would skip rescheduling and silently stop the client forever.

---

## 6. Upgrade state machine

`UpgradeState` is the agent's fine-grained internal state; OpAMP only has five coarse package statuses. The mapping lives in `OpampUpgradeAdapter.toPackageStatusEnum()`.

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> UPDATE_AVAILABLE: offer accepted
    UPDATE_AVAILABLE --> DOWNLOADING
    DOWNLOADING --> VALIDATING: hash matches
    VALIDATING --> READY_TO_INSTALL
    READY_TO_INSTALL --> INSTALLING: runner launched
    INSTALLING --> RESTARTING
    RESTARTING --> VERIFYING: agent restarted
    VERIFYING --> SUCCEEDED
    VERIFYING --> FAILED
    UPDATE_AVAILABLE --> FAILED
    DOWNLOADING --> FAILED
    VALIDATING --> FAILED
    READY_TO_INSTALL --> FAILED
    INSTALLING --> INSTALLING: deadline not elapsed, re-check in 30s
    SUCCEEDED --> [*]
    FAILED --> [*]
```

| `UpgradeState` | OpAMP `PackageStatusEnum` | Process |
|---|---|---|
| `IDLE`, `SUCCEEDED` | `Installed` | Current |
| `UPDATE_AVAILABLE`, `READY_TO_INSTALL` | `InstallPending` | Current |
| `DOWNLOADING`, `VALIDATING` | `Downloading` | Current |
| `INSTALLING`, `RESTARTING` | `Installing` | Current (then killed) |
| `VERIFYING` | `Installing` | **Next** — reconciliation |
| `FAILED` | `InstallFailed` | Either |

`INSTALLING`, `RESTARTING` and `VERIFYING` are the *install phase* (`UpgradeState.isInstallPhase()`) — the window where the agent process is expected to disappear. That predicate is what tells `reconcileOnStartup()` a transaction needs a verdict rather than an error.

---

## 7. Threading model

| Thread | Owner | Created by | Work |
|---|---|---|---|
| `metricshub-opamp-supervisor` | `OpAmpService` | Single-thread scheduled executor, daemon, fixed delay 30 s | Config reconciliation, description/health refresh |
| `metricshub-opamp-client` | `HttpPollingOpampClient` | Single-thread scheduled executor, daemon | **All** protocol state: assemble, send, parse, dispatch, callbacks |
| `metricshub-upgrade` | `UpgradeManager` | Single-thread executor, daemon | Offer pipeline: download, validate, launch; deferred reconciliation retries |
| `metricshub-upgrade-download-watchdog` | `PackageDownloader` | Static single-thread scheduler | Closes body streams past the download deadline |

Concurrency contracts:

* Protocol state is **confined** to the polling thread. Only the setters (`setAgentDescription`, `setHealth`) and `pollNow()` are cross-thread, and they hand off through `AtomicReference` / a lifecycle lock.
* `PackageStatusAggregator` is a `ConcurrentHashMap` and is written from the upgrade thread while read from the polling thread. `reportDownloadProgress` uses `computeIfPresent` so a progress update racing a terminal `report()` can never resurrect a `Downloading` status.
* `lifecycleLock` also synchronizes the `start()` handoff: values set before `start()` land in `earlyStateBuffer` and are copied into the live assembler, with no window for an update to fall between the two.
* Callbacks run on the polling thread and **must return quickly** — this is why `onPackagesAvailable` only enqueues work on the upgrade thread.

---

## 8. On-disk state

| File | Location | Written by | Purpose |
|---|---|---|---|
| `metricshub-agent-uid` | Security directory, next to the MetricsHub keystore | `InstanceUidStore`, or the `enroll` command (`AgentCredentialStore.complete`) | Stable `instance_uid` across restarts **and upgrades**. Canonical UUID string, atomic write |
| `metricshub-agent-token` | Security directory | `AgentCredentialStore.writeToken` | Once enrolled, and only with `central.metrics.enabled: false`: the agent's current Central access token, for the embedded collector ([§9.1.1](#911-the-enrolled-agent)). Deleted when the agent sends its metrics to Central itself. Restricted like the keystore, atomic write, replaced at each new token |
| `bootstrap.json` | Security directory | The `enroll` command (`AgentEnrollment`), from the enroll or recover answer | Central's issuer and its OpAMP, tunnel and metrics URLs. Kept; replaced by the next enrollment. Restricted like the keystore, atomic write |
| `metricshub-enrollment-state.json` | Security directory | `AgentCredentialStore` | The enrollment journal: `pending` with the attempt id, then `ready`. Never delete it on its own: without it, the identity reads as absent |
| `metricshub-agent-secret`, `metricshub-enrollment-recovery` | Aliases in `metricshub-keystore.p12` | `AgentCredentialStore` | The agent's client secret, and the recovery proof of the attempt until the first token |
| `metricshub-agent.lock` | Security directory | `AgentCredentialStore` | Serializes the enrollment's writes between processes |
| `upgrade-transaction.json` | Staging directory | `UpgradeTransactionStore` | The crash-safe journal: id, from/to version, URL, hashes, deployment kind, state, `installStartedAt`, `installTimeoutSeconds` |
| `upgrade-transaction.json.<suffix>` | Staging directory | `UpgradeTransactionStore.archive()` | Archived finished transactions (and `.corrupt` for unparseable ones) |
| `installed-package.json` | Staging directory | `UpgradeTransactionStore` | `{version, packageHash}` of the last OpAMP-installed package — the source of `agent_has_hash` |
| `upgrade.lock` | Staging directory | `UpgradeLock` | One upgrade at a time; released on failure, held across the restart |
| `runner.result` | Staging directory | The **detached runner** | `INSTALL_OK` or `INSTALL_FAILED …`; the authoritative install verdict |
| `<package>.part` → `<package>` | Staging directory | `PackageDownloader` | Streaming download, renamed only once the SHA-256 matches |
| Staged runner script | Staging directory | `RunnerScripts.stageScript` | Copy of the shipped runner script, permissions restricted to the owner |

On Windows, the MSI protects `%ProgramData%\MetricsHub` at each install and upgrade, as SYSTEM, before the service starts: Users may only read it, the security directory is for SYSTEM and Administrators only, and the KeyStore is created by SYSTEM. A file there that an account which is not an administrator of the computer owns, and any link, is moved to a quarantine folder that the agent never reads; a KeyStore such an account owns is copied to a new file. [security-windows-contract.md](security-windows-contract.md) is the contract.

Keep the security directory closed to every account but the one that runs the agent and the administrators. It holds the agent's identity, the master key that decrypts the passwords of the configuration, the API keys and the users of the web interface. On Linux, the `enroll` command and the enrolled agent restrict it: `0700` on the directory, and `0600` on the files they write there. For an agent that is not enrolled, restrict it yourself: the directory must belong to the account that runs the agent, then `chmod 700 /opt/metricshub/lib/security`. Keep a backup of the directory, restricted in the same way: without the keystore, the passwords of the configuration must be encrypted again, the API keys and the users of the web interface created again, and an enrolled agent enrolled again.

Staging directory (`UpgradeDirectories.resolveStagingDirectory()`):

* Windows — `%ProgramData%\MetricsHub\upgrade`
* Others — `<install>/lib/upgrade` (files unowned by dpkg/rpm survive the package upgrade)

Both locations are chosen to **survive the upgrade that writes them** — that is the whole premise of reconciliation.

---

## 9. Configuration reference

Everything lives under one root, `central:`, because everything here is about ONE server. The two
channels reach it at the same host with the same credential and the same trusted certificate, so
those are written once; what stays on a channel is what only that channel has.

`upgrade:` sits beside them rather than under `opamp:`: a package offer arrives over OpAMP, but the
download speaks to a **repository** — its own hosts, its own credentials, its own certificate
authority. Nothing here happens without a Central server, which is why it is under this roof; it is
not an OpAMP transport setting, which is why it is not under that key.

### 9.1 `central:`

```yaml
central:
  enabled: true
  url: https://central.example.com:4320
  headers:
    Authorization: Bearer ${env::CENTRAL_TOKEN}
  attributes:
    site: data-center-1
  # certificateFile: /opt/metricshub/security/central-ca.pem
```

| Key | Default | Notes |
|---|---|---|
| `enabled` | `false` | Being managed is opt-in. It turns on **both** channels; either is refused on its own below. Not written, Central is on for an enrolled agent: a complete identity and `security/bootstrap.json` ([§9.1.2](#912-joining-with-the-install-command)). `false` is the only off switch, even with an identity |
| `url` | — | `http(s)://host[:port]`, no path: each channel adds its own. Blank, an enrolled agent uses `security/bootstrap.json`; without it, `enabled: true` logs a warning and starts nothing |
| `headers` | `{}` | Presented on both channels. Values may be keystore-encrypted. Entries with a null value are skipped, not fatal |
| `certificateFile` | system trust store | PEM for the **server**. The one for package repositories is `central.upgrade.trustedCertificateFile`, and they are rarely the same |
| `insecure` | `false` | Accepts cleartext where the agent otherwise requires TLS: a `ws://` tunnel to **any** host, and package downloads over plain `http://` from **any** host. Off, both accept cleartext for loopback only. On, the tunnel's handshake headers — the credential included — travel unencrypted, and a downloaded package is protected only by the SHA-256 of an offer that may itself have arrived in cleartext ([§10](#10-security-decisions)). For a lab or a first deployment; every cleartext use logs a warning. OpAMP is not gated by it: it accepts `http://` to any host already. Read from this roof only — written under a channel it does nothing |
| `attributes` | `{}` | Reported as this agent's identity by both channels. Merged **last**, so they override both the pre-built agent attributes and the agent-level `attributes:` — the fleet identity can be tailored without touching the attributes attached to the exported metrics |
| `metrics` | — | The Central metrics destination the agent builds once enrolled: `enabled`, `endpoint`, `timeout`, `poolSize`, `headers`, `certificateFile` ([§9.1.3](#913-centralmetrics-the-central-metrics-destination)) |

#### 9.1.1 The enrolled agent

An agent joins Central with the `enroll` command ([§9.1.2](#912-joining-with-the-install-command)), never on its own: it holds no enrollment key, and `metricshub.yaml` has no key for it. The command leaves three things in the security directory: the `agent_uid` Central assigned (`security/metricshub-agent-uid`), the agent's secret, in the keystore, and `security/bootstrap.json`, which holds Central's issuer and its OpAMP, tunnel and metrics URLs.

At its start and at each reload, the agent reads them (`CentralBootstrap`, `EnrollmentCoordinator`):

* **A complete identity and `security/bootstrap.json`.** Central is on, unless `central.enabled: false`. The issuer comes from `security/bootstrap.json` only. The agent obtains its token (`client_credentials`, `CentralTokenProvider`) before OpAMP or the tunnel connects; after its first token it deletes the recovery proof of the enrollment from the keystore, and after the next one when that deletion failed.
* **An enrollment that did not finish, or an identity without `security/bootstrap.json`.** The agent logs a warning that says what to do, does not use the identity, and runs as an agent that is not enrolled.
* **Nothing.** Nothing changes: the agent presents the static `headers`, as before.

`url` can be left out: the channels of an enrolled agent use the URLs Central answered, kept in `security/bootstrap.json`.

Keep the security directory: without it the agent is not enrolled any more, and becomes a new agent only with a new command. The agent refuses to start when it is enrolled and a static `Authorization` header is also configured (`central.headers`, `central.opamp.headers` or `central.tunnel.headers`), or when `security/bootstrap.json` is invalid.

For an enrolled agent with `central.metrics.enabled: false` ([§9.1.3](#913-centralmetrics-the-central-metrics-destination)), the agent also keeps its current access token in `security/metricshub-agent-token`, for the embedded OpenTelemetry Collector, which then exports the metrics to Central and authenticates with it. Only one of them exports to Central: when the agent sends its metrics itself, the file is not written, and a file left by an earlier configuration is deleted. The file is replaced atomically (a temporary file of the security directory, then a rename) at each new token: the first one, each renewal, and the one that follows a `401` or a `4004`; it is restricted like the keystore: `0600` on Linux; on Windows, full control for the file's owner and for the principals that may already change the security directory's access list (typically `SYSTEM` and `Administrators`), every other principal removed, deny entries kept. A file deleted or changed by someone else is written again within 30 seconds. A token is valid for minutes and the agent renews it: the file needs no backup, and a copy of it expires. The collector gets the file's path in `METRICSHUB_AGENT_TOKEN_FILE`, never the token, the agent uid or its secret, and starts only once the agent is enrolled and a token of the configured issuer is written. For an agent that is not enrolled, or when the agent sends its metrics to Central itself, the file is neither written nor read, and the collector starts at once, as before.

#### 9.1.2 Joining with the install command

The `enroll` command (`/opt/metricshub/bin/enroll`, `enroll.exe` in the installation directory on Windows) enrolls the agent, before the service is started or restarted. It is the only way in. Run it as the user the agent runs as (root on Linux, an administrator on Windows):

```sh
METRICSHUB_ENROLLMENT_KEY=<KEY> /opt/metricshub/bin/enroll --issuer-url https://api.metricshub.com
```

* **Inputs.** `--issuer-url`, or the environment variable `METRICSHUB_ISSUER_URL`: an origin without a path, `https://`, or `http://` on a loopback address. The key only from the environment variable `METRICSHUB_ENROLLMENT_KEY`, never an argument. The key is needed for a new attempt only: an interrupted attempt is resumed with its stored recovery proof.
* **What it does.** It records an attempt id and a recovery proof in the security directory (`AgentCredentialStore`), calls `POST {issuer}/v1/agents/enroll` with the key, writes `security/bootstrap.json`, then the identity, and proves the secret with one token. An answer lost, or a crash between two writes, is resumed by the next run as **the same attempt** (`POST /v1/enrollment-attempts/{id}/recover`), never a second identity. An outage, a `429` or a `5xx` is retried with a backoff, `Retry-After` honoured, for about 2 minutes.
* **Output.** One line on stdout, which never quotes the key or the secret.
* **Exit codes.** `0` enrolled, or already enrolled at this issuer (the key is not used); `1` local error (issuer or key missing or invalid, `security/` not writable or owned by another user, identity of another issuer); `2` refused by Central: generate a new command; `3` Central unreachable within about 2 minutes: run the same command again; `4` the stored identity was revoked or deleted: see *Re-attaching after a revocation* below. On `0`, restart the service.
* **Bootstrap.** Central's answer carries a `bootstrap`: its issuer, its OpAMP, tunnel and metrics URLs. The issuer must be the one given to the command; otherwise, or when the bootstrap is missing or invalid, the command stores no identity and exits `2` (`bootstrap_issuer_mismatch`, `invalid_bootstrap`). Central has committed the identity at that point, and a recovery of the same attempt answers the same bootstrap: the next run must be given the issuer Central answers.
* **Activation.** With `central.enabled` not written (no `central:` block, or one holding only `attributes:`), an enrolled identity with `security/bootstrap.json` turns Central on: deleting the `central:` block does not turn off an enrolled agent. `central.enabled: false` turns Central off, and no file is read or touched; removing it resumes with the same uid.
* **Precedence.** A channel's `endpoint`, then `central.url`, wins over `security/bootstrap.json`, channel by channel; for the metrics, `central.metrics.endpoint` wins over its `metrics_url`. The issuer is never read from `metricshub.yaml`.
* **Re-runs.** A restart of an enrolled agent makes no enrollment call and connects from `security/bootstrap.json`. The command run again for an agent enrolled at the same issuer exits `0` and does not use the key.
* **Docker.** With `METRICSHUB_ENROLLMENT_KEY` set, the entrypoint of the image runs the command before the agent, with the issuer of `METRICSHUB_ISSUER_URL`, and removes the key from the agent's environment. On `3`, the container ends, and its restart tries again; any other outcome is the command's line in the container's output, and the agent starts. Keep `/opt/metricshub/lib/security` on a volume: a container without it is not enrolled, and needs a new command.
* **Kubernetes.** To keep the key out of the agent's container, run the command in an init container of the same image, on the same security volume; the pod starts only on `0`:

  ```yaml
  initContainers:
    - name: enroll
      image: <the image of the agent's container>
      command: ["/opt/metricshub/bin/enroll"]
      env:
        - name: METRICSHUB_ISSUER_URL
          value: https://api.metricshub.com
        - name: METRICSHUB_ENROLLMENT_KEY
          valueFrom:
            secretKeyRef:
              name: metricshub-enrollment
              key: enrollment-key
      volumeMounts:
        - name: security
          mountPath: /opt/metricshub/lib/security
  ```
* **Re-attaching after a revocation.** A revoked agent stops connecting, and the command exits `4`. Stop the service, then delete these files of the security directory: `metricshub-agent-uid`, `metricshub-enrollment-state.json`, `metricshub-agent-token` and `bootstrap.json`. The keystore aliases `metricshub-agent-secret` and `metricshub-enrollment-recovery` need no manual step: the next attempt removes the first and replaces the second. Then run a new Install New Agent command: the agent gets a new uid. Never delete the whole security directory or `metricshub-keystore.p12`: the keystore also holds the master key that decrypts the passwords of the configuration.
* **Images and copies.** Never put the security directory or the enrollment key in an image: container image, virtual machine template or disk clone. The machines started from it are the same agent for Central, with the same uid and secret, and their tunnels close each other (`4001`, [§13.2](#132-connection-lifecycle)). The `enroll` command does not separate them: it finds an identity and does not use the key. On a copy, follow *Re-attaching after a revocation* before its agent starts. On Kubernetes, the security volume is persistent and belongs to one agent: a volume claim per pod of a StatefulSet, or a directory of the node for a DaemonSet, never an `emptyDir`. It must belong to the user of the container (`metricshub`, UID 1000 in the image), or the command exits `1`: a new volume usually belongs to root, so change its owner first, for instance in an earlier init container that runs as root.

#### 9.1.3 `central.metrics`: the Central metrics destination

Once enrolled, the agent sends its metrics to Central itself, with no YAML: it builds a dedicated OTLP exporter, `http/protobuf` to the `metrics_url` of `security/bootstrap.json` ([§9.1.2](#912-joining-with-the-install-command)). An agent that is not enrolled has no metrics URL and sends nothing to Central; the restart that follows the `enroll` command adds the destination. `central.metrics`, beside `central.opamp` and `central.tunnel`, only overrides or tunes it:

```yaml
central:
  metrics:
    # enabled: true      # false: the embedded collector exports to Central instead, with the token file
    # endpoint: https://metrics.example.com/opentelemetry/v1/metrics   # default: metrics_url of security/bootstrap.json
    # timeout: 10s
    # poolSize: 20
    # headers:
    #   X-Site: lab
    # certificateFile: /opt/metricshub/security/central-ca.pem   # default: central.certificateFile
```

| Key | Default | Notes |
|---|---|---|
| `enabled` | `true` | `false` turns the Central metrics destination off and logs it; OpAMP and the tunnel stay connected, and the token file is written for the embedded collector |
| `endpoint` | `metrics_url` of `security/bootstrap.json` | `https://`, or `http://` on a loopback address: the token never travels in cleartext |
| `timeout` | `10s` | At least one second |
| `poolSize` | `20` | How many exports run in parallel |
| `headers` | `{}` | Sent with each export, never `Authorization` (the agent sends its own token). Values may be keystore-encrypted |
| `certificateFile` | `central.certificateFile`, else the system trust store | Never `security/otel.crt` |

A value the agent cannot run with refuses the startup, naming the key. The Central destination never appends the resource attributes to the data points: VictoriaMetrics promotes them to labels itself.

Each batch carries `Authorization: Bearer <token>`, the agent's current token read at each send (`EnrollmentCoordinator`, the same provider as the channels), never a copy taken at startup. The token is asked on the exporter's threads, never on a collection's; while Central is slow to give one, at most one batch per exporter thread waits for it and the others are dropped with a warning, never queued and sent late. A `401` drops that token, gets a new one and sends the batch once more, never more, one renewal at a time (another batch refused meanwhile is dropped and leaves the token alone, and the renewal counts as a batch waiting for a token); when the renewed token is refused too, later batches refused with it no longer drop the token the Central channels share, until the agent renews it on its own. Any `2xx` is a success; an error answer is logged with its status only, never its body, which a proxy may fill with the request's headers. Without a token (Central unreachable) the batch is not sent and a warning is logged; once the agent is revoked (`invalid_client`), nothing is sent. After a reload that moves the issuer (another `security/bootstrap.json`), nothing is sent until the agent has applied the new settings: a token of the former issuer never goes to the new endpoint. A failed batch is lost: there is no queue and no retry.

The `otel:` destination is sent the same batches, never with the Central token, and each destination has its own threads: one that fails or hangs never stops the other. `otel.exporter.otlp.metrics.append_resource_attributes` applies to the `otel:` destination only. For an enrolled agent with `central.metrics.enabled` not `false`, `otel:` is a destination only when it sets a protocol or an endpoint: an absent, empty or comment-only `otel:`, or one holding only `append_resource_attributes`, no longer sends to the default `localhost:4317`. The same applies with at least one `otel/<id>` block ([§9.1.4](#914-otelid-the-customers-named-destinations)). For an agent that is not enrolled, with Central turned off, or with `central.metrics.enabled: false`, and without `otel/<id>` blocks, `otel:` behaves as before, default included.

#### 9.1.4 `otel/<id>`: the customer's named destinations

Any number of top-level blocks whose key is literally `otel/<id>` add OTLP destinations next to `otel:` and to Central, for instance a production and a lab backend. Each takes the keys of `otel:`, and each batch goes to every destination:

```yaml
otel/prod:
  otel.exporter.otlp.metrics.protocol: grpc
  otel.exporter.otlp.metrics.endpoint: https://otlp.example.com:4317
  otel.exporter.otlp.metrics.headers: Authorization=Bearer ${env::PROD_OTLP_TOKEN}
otel/lab:
  otel.exporter.otlp.metrics.protocol: http/protobuf
  otel.exporter.otlp.metrics.endpoint: http://lab-collector.example.com:4318/v1/metrics
```

| Key (`otel.exporter.otlp.metrics.` +) | Default | Notes |
|---|---|---|
| `protocol` | `grpc` | `grpc`, `http/protobuf`, or `noop`: the destination is off, and a line says so at startup |
| `endpoint` | — | Required unless `noop`: never a `localhost` fallback. `http://`, `https://` or no scheme (`https://` is prepended). Never user information nor a fragment, which neither client sends, nor a percent-encoded host such as an IPv6 zone (`[fe80::1%25eth0]`), which neither client resolves. With `grpc`, a host and a port only: no path or query, which the gRPC channel would drop |
| `headers` | none | `key=value` pairs separated by commas, `Authorization` included: the customer's own credential for the customer's own backend. Names of letters, digits, `.`, `_` or `-`, never ending with `-bin`, each name once whatever its case, never `Connection`, `Content-Length`, `Expect`, `Host` or `Upgrade` (the transport's own), and printable ASCII values: what both gRPC and HTTP send. Never `Content-Type`, which the HTTP client sets itself; with `grpc`, never `TE`, `User-Agent`, `Content-Encoding`, `Accept-Encoding`, `grpc-encoding` or `grpc-accept-encoding` either, which gRPC drops |
| `certificate` | the system trust store | Only an explicit file: never `security/otel.crt`, since a certificate replaces the system trust store. Read only for TLS: ignored with an `http://` endpoint |
| `timeout` | `10` seconds | At least one second |
| `pool.size` | `20` | At least 1 |
| `append_resource_attributes` | `false` | `true` or `false`: appends the resource attributes to this destination's data points only |

* **Id.** 1 to 64 letters, digits, `_` or `-`, starting with a letter or a digit; case-sensitive.
* **Strict.** A block that is not a map, an unknown key (`auth` included), a value that is not a scalar, an invalid value, a missing endpoint, or a client that cannot be built (malformed endpoint, unreadable certificate) refuses the startup, or the reload, naming the block and the key. Unlike `otel:`, which keeps its fallbacks (an unknown protocol gives a no-op client). The web UI's validation of a file reports what a single file can show: the id, the shape, the keys and their values. Whether the endpoint is set is checked once the files are merged, since a block may be split over several files of the configuration directory.
* **Never the Central token.** A block is built from its own keys only: no `central` setting and no token ever reach it.
* **Independent.** Each destination has its own threads; one that fails, hangs or is unreachable never delays the others. Every send error names its destination and its endpoint's scheme, host and port, e.g. `otel/lab (http://lab-collector.example.com:4318)`; one startup line per destination gives them with its protocol. Never its headers, the endpoint's user information, path or query, nor an error response's body, which a proxy may fill with the request's headers or target.
* **Reload.** Adding, removing or changing an `otel/<id>` block restarts the agent context, which rebuilds the destinations.
* Any other unknown top-level key is still ignored.

### 9.2 `central.opamp:`

```yaml
central:
  opamp:
    # enabled: true
    # path: /v1/opamp
    # pollInterval: 30s
    # requestTimeout: 10s
    # reportHealth: true
```

| Key | Default | Notes |
|---|---|---|
| `enabled` | `true` | Which `central.enabled` still has to allow. Set it to `false` to be managed without being polled |
| `path` | `/v1/opamp` | On `central.url` |
| `endpoint` | — | A complete URL that overrides `central.url` and `path` entirely; for the deployment whose channels do not share an ingress. With neither, an enrolled agent uses the URL of `security/bootstrap.json` ([§9.1.2](#912-joining-with-the-install-command)) |
| `headers` | `{}` | Merged over `central.headers` key by key. Same rule: only when the deployment splits the channels |
| `certificateFile` | `central.certificateFile` | Same rule |
| `pollInterval` | `30s` | Values below 1 s fall back to the default — a tight loop must never hammer the server |
| `requestTimeout` | `10s` | Same guard |
| `reportHealth` | `true` | Drives the `ReportsHealth` capability |

### 9.3 `central.tunnel:`

See [§13.4](#134-configuration-reference--centraltunnel) — the tunnel's own section documents it
beside the implementation it configures.

### 9.4 `central.upgrade:`

```yaml
central:
  upgrade:
    enabled: true
    allowDowngrade: false
    hostAllowlist: [ repo.metricshub.com ]
    # serviceName: metricshub-community-service.service
    # installTimeout: 30m
    # trustedCertificateFile: /opt/metricshub/security/repo-ca.pem
    # downloadHeaders:
    #   nexus.example.com:
    #     Authorization: Basic ${env::REPO_CREDENTIALS}
```

| Key | Default | Notes |
|---|---|---|
| `enabled` | `true` | Honored only when `central.opamp.enabled` is true: an offer arrives over that channel |
| `allowDowngrade` | `false` | Offers older than the running version are refused |
| `maxPackageSizeBytes` | 1 GiB | |
| `downloadTimeout` | `1800s` | Per attempt, enforced by the watchdog |
| `downloadRetries` | `3` | |
| `installTimeout` | `1800s` | Reconciliation deadline; persisted in the transaction so both processes agree |
| `hostAllowlist` | `[]` | Empty allows any HTTPS host |
| `downloadHeaders` | `{}` | Keyed by repository **authority** (`host` or `host:port`) — see [§10](#10-security-decisions). Values may be keystore-encrypted, like `central.headers` |
| `trustedCertificateFile` | system trust store | PEM for the repository |
| `serviceName` | auto-discovered | The installed MetricsHub service, found by pattern — `metricshub-*-service.service` unit files on Linux, `MetricsHub *` services on Windows — so Community and Enterprise both work unpinned. Set it when discovery finds nothing, or several |
| `msiSignatureSubjectContains` | `MetricsHub` | Windows Authenticode subject check |

---

## 10. Security decisions

These are load-bearing; read the rationale before relaxing any of them.

| Decision | Rationale |
|---|---|
| **Configured download credentials are bound to an operator-named authority** (`host` or `host:port`; a bare host means the scheme's default port) | A compromised OpAMP server must not be able to choose where the agent's credentials are sent. An offer pointing at another host — or another *port* of the same host, which is a different service — receives none of them |
| **Configured credentials travel over HTTPS only** | An `http` offer matches no configured header set, whatever its host. The loopback plain-HTTP tolerance exists only for unauthenticated development downloads |
| **`central.insecure` lifts the source's TLS requirement, never the credentials'** | Set, a package may be downloaded over plain `http://` from any host — the allowlist and the SHA-256 still apply — but `downloadHeaders` still match only an `https` origin, so no configured credential crosses the wire in cleartext. On Linux nothing signs the package: with OpAMP in cleartext too, whoever is on the path supplies the offer, its hash and the file alike. That is the price of the switch, and why it is off by default |
| **Redirects are followed by hand, and the headers stop at the offered origin** | The client runs with `Redirect.NEVER` so every hop is re-validated against the HTTPS requirement and the allowlist; an allowed host could otherwise bounce the download anywhere. The request headers are replayed only to the scheme, host and port originally offered — a same-origin hop keeps them, anything else receives nothing |
| **Local configuration wins on header name conflicts** (case-insensitive, HTTP semantics) | Operator intent on the machine overrides server metadata; merging into one map also avoids duplicate header lines, since `HttpRequest.Builder.header` appends |
| **SHA-256 is mandatory** and verified twice: while streaming and recomputed from disk | The streaming hash guards the transfer; the on-disk hash guards everything between download and install |
| **`server_offered_hash` is package identity, not just a checksum** | A same-version offer with a different identity is installed (hotfix); an offer whose identity matches the recorded installed one is a no-op |
| **A malformed `new_instance_uid` is rejected** (must be exactly 16 bytes) | A bad server response cannot permanently poison the agent's identity |
| **Response `instance_uid` must match the request** | Guards against cross-agent multiplexing mistakes |
| **Only the runner's marker blesses an install** | Version-only evidence is forgeable by timing: installers can start the new agent before finishing |
| **Package offers are refused outright on non-upgradable deployments** | `archive`/`docker` never advertise `AcceptsPackages`; `UnsupportedRunnerLauncher` is a second line of defence |
| **Runner scripts are staged with owner-only permissions** | The staged script runs as root/SYSTEM |
| **Header values are capped at ISO-8859-1** | The JDK HTTP client's wire encoding; invalid configured headers are skipped rather than failing every poll |

---

## 11. Extending the client

Adding a new OpAMP capability follows a stable recipe:

1. **Advertise it** — add the bit in `HttpPollingOpampClient.computeCapabilities()`, gated on whatever makes it available (a config flag, a registered handler).
2. **Send the new `AgentToServer` field** — add the state holder and the `shouldInclude` / `commit` pair in `AgentToServerAssembler`, so the field participates in delta compression and is correctly resent after a failure.
3. **Handle the new `ServerToAgent` field** — either in `processServerToAgent()` for protocol-level concerns, or by consuming `OpampClientCallbacks.onMessage`, which already receives every parsed message.
4. **Keep MetricsHub semantics out of the client module** — define an SPI interface in `org.metricshub.opamp.client.*` (as `OpampPackagesHandler` does) and implement it in `metricshub-agent`.
5. **Never block the polling thread** — hand long work to a dedicated executor and report back through a sink.

Remote configuration, the most likely next capability, would follow exactly this shape: an `OpampRemoteConfigHandler` SPI, an agent-side implementation writing `metricshub.yaml` and triggering the existing reload path, plus `RemoteConfigStatus` and `EffectiveConfig` on the way back.

---

## 12. Test map

| Concern | Test |
|---|---|
| Delta vs full-state compression, sequence numbers, commit semantics | `AgentToServerAssemblerTest` |
| Polling chain, generations, error responses, identity adoption, disconnect | `HttpPollingOpampClientTest` (with `RecordingTransport`) |
| Status aggregation, progress throttling, terminal fast-poll | `PackageStatusAggregatorTest` |
| Backoff, jitter bounds, server-provided floors | `RetryScheduleTest` |
| Identity persistence and recovery from a corrupt file | `InstanceUidStoreTest`, `UuidV7Test` |
| Settings immutability (defensive header copy) | `OpampClientSettingsTest` |
| **End-to-end over real HTTP** — full state then deltas, package offer round-trip to `Installed`, recovery from a server outage, `AgentDisconnect` on stop | `OpampClientIT` against `FakeOpampServer` (`src/it`) |
| Config reconciliation, client rebuild, settings mapping | `OpAmpServiceTest`, `OpAmpConfigTest` |
| Description and health mapping | `OpAmpMappersTest`, `OpAmpResourcesMapperTest` |
| Offer translation and status conversion | `OpampUpgradeAdapterTest` |
| Pipeline, failure paths, startup reconciliation | `UpgradeManagerTest`, `UpgradeReconciliationTest` |
| Download source restrictions and header binding | `PackageDownloaderTest` |

Golden protobuf fixtures are produced by `GoldenFixtureWriter`, so wire-format regressions surface as byte-level diffs.

---

## 13. Central tunnel

The second fleet channel. Where OpAMP carries *status and upgrades* by polling, the Central tunnel is a persistent **outbound WebSocket** through which Central discovers what an agent can do (its tool registry and monitored hosts) and asks it to run troubleshooting tools. Both channels report the **same identity** (§13.5). The wire protocol is specified in [`central-tunnel-protocol.md`](central-tunnel-protocol.md); this section covers the agent-side implementation.

### 13.1 Component map

```mermaid
flowchart TB
    Hook["TunnelStartupHook<br/><i>StartupHook, both editions</i>"] --> Svc["TunnelService<br/><i>supervisor: config → client lifecycle</i>"]
    Svc --> Client["tunnel.client.TunnelClient<br/><i>JDK WebSocket, one owner thread</i>"]
    Svc --> Snap["ToolRegistrySnapshot<br/><i>from the Spring AI ToolCallbackProvider</i>"]
    Svc --> Inv["HostInventory<br/><i>active telemetry managers</i>"]
    Svc --> Desc["AgentDescriptorMapper<br/><i>identity + edition</i>"]
    Svc --> Bridge["ToolBridge<br/><i>tool.invoke → ToolCallback.call</i>"]
    Client -->|"agent.register · heartbeat.ping · hosts.updated · tool.result/error"| Gov["Central"]
    Gov -->|"agent.registered · heartbeat.pong · tool.invoke"| Client
    Client -->|onInvoke| Bridge
    Bridge --> Tools["IMCPToolService beans<br/>ListHosts, GetMetricsFromCacheForHost, …"]
    Uid["fleet.AgentInstanceUid"] -.shared with OpAMP.-> Client
```

| Class | Responsibility |
|---|---|
| `agent.config.CentralConfig` | The `central:` section (§9, §13.4): the server, and the channels that reach it. A change triggers a configuration reload |
| `agent.config.TunnelConfig` | The `central.tunnel:` channel alone (§13.4) |
| `web.service.TunnelStartupHook` | Starts `TunnelService` on `ApplicationReadyEvent`, registers its shutdown; runs in both editions |
| `agent.tunnel.TunnelService` | Supervisor outside the restartable `AgentContext`: 30 s tick, rebuilds the client when `central:` changes, retries a failed start on the next tick, pushes `hosts.updated` after a reload that changed the hosts |
| `agent.tunnel.client.TunnelClient` | The WebSocket: handshake headers, registration, heartbeat and idle detection, reconnection with `RetrySchedule`, connection generations |
| `agent.tunnel.client.TunnelSettings` | Resolved connection settings; refuses `ws://` outside loopback unless `central.insecure` is set |
| `agent.tunnel.ToolRegistrySnapshot` | The advertised tools (`name`, `description`, `inputSchema`, `access`): the agent's own and `ListHostTools`; and the callbacks of every tool Central may invoke, the protocol-extension and connector ones included, from the runtime `ToolCallbackProvider`, minus `excludedTools`; `sha256:` revision over the canonical JSON of the advertised tools |
| `agent.tunnel.HostToolsLookup` | `ListHostTools`: the protocol-extension and connector tools of one host, those of the protocols configured on it and of the connectors detected on it, each with its `access`. Shared with `GetHostDetails`, which names those tools (through the tunnel, among the ones Central is offered) and, with `toolSchemas`, describes them for the clients of the agent's own MCP server, which run them with `InvokeHostTool` |
| `agent.tunnel.HostInventory` | Hosts with an active `TelemetryManager`, identified by (resource group, resource key) |
| `agent.tunnel.AgentDescriptorMapper` | Reuses `OpAmpAgentDescriptionMapper.resolveAttributes`, adds the edition |
| `agent.tunnel.ToolBridge` | Executes `tool.invoke`: exact-name lookup, in-flight cap, deadline, payload cap; exactly one answer per request. Runs each tool with the snapshot's tools bound as the caller's, which `GetHostDetails` names a host's tools from |
| `agent.tunnel.protocol.*` | `TunnelMessage` (sealed envelope), `ToolErrorCode`, `TunnelJson` (lenient mapper, canonical fingerprint) |
| `agent.fleet.AgentInstanceUid`, `agent.fleet.FleetHeaders` | Identity file and header decryption shared by both channels |

Adding a tool needs **no protocol change**: implement an `IMCPToolService`, declare each `@Tool` method's class with `@ToolAccess` (the agent refuses to start without it), and the next (re)connection advertises it.

### 13.2 Connection lifecycle

```
CONNECTING ──open──► REGISTERING ──agent.registered──► CONNECTED
     ▲                    │ no ack in connectTimeout        │ close / idle 2.5×heartbeat / binary frame / send failure
     └──── backoff ◄──────┴─────────────────────────────────┘
```

* Every asynchronous continuation carries the **connection generation** it belongs to; a callback from a superseded socket is dropped.
* Any inbound frame counts as liveness. A silent peer is dropped after 2.5 heartbeat intervals with close `4003`; the server's `4001` (another instance owns this uid) is logged loudly and retried with backoff like any loss.
* Every close is the same event to the agent — reconnect with backoff — and the code only decides how loudly it is logged. Two of them the backoff cannot fix, and they fail at different points, which is what makes them distinguishable in a log:
  * `4004`, the agent's credential was revoked. With a static secret, the reconnection is refused **at the handshake**, 401, before a frame is sent, and the agent retries with the backoff until the secret is fixed. For an enrolled agent ([§9.1.1](#911-the-enrolled-agent)), a 401 is fixed by renewing: the agent drops its token, connects once at once with a new one, then follows the backoff. When Central refuses the agent's credential itself (`invalid_client`, a revoked or deleted agent), the agent logs it and stops connecting on both channels: it never enrolls again on its own. Re-enrolling takes the re-attach steps of [§9.1.2](#912-joining-with-the-install-command) and a new Install New Agent command, and gives a new agent uid.
  * For an enrolled agent: `4006`, the token expired. The agent renews it and reconnects at once, without growing the backoff. A token renewed while the tunnel is up (7 minutes before `exp`) is used by a reconnection at the first supervisor tick with no invocation in flight, or whatever runs after 5 minutes, or 60 seconds before the previous token expires when a delayed renewal brings that sooner; the decision is taken on the tunnel thread, so no invocation starts and no answer is left behind in between. A handshake `403` (a valid token for another uid, permission or principal type) is logged as an error and retried after the longest backoff. The tunnel and OpAMP use the uid the agent was enrolled with, check that each token carries it (`agent_uid`), and OpAMP refuses a `new_instance_uid` from the server.
  * `1002`, the fleet does not implement the protocol version. The handshake **succeeds**: `protocolVersion` is not in it, it is in `agent.register`, so the version is only rejected after the socket is up, with `error` `UNSUPPORTED_PROTOCOL_VERSION` and then the close. A repeated `1002` therefore looks like a connect-register-close loop, not a refused handshake — fix the version of one side.
* Each reconnection rebuilds the registration from the current context, so an upgraded agent replaces its previous tool registry on the server.
* That is also how a changed **identity** is published: `agent.register` is the only frame carrying a descriptor, so a reload that renames the host or adds an attribute makes the supervisor reconnect — immediately rather than through the retry backoff, since nothing failed. A changed host inventory needs no reconnection: `hosts.updated` carries it.

### 13.3 Threading model

| Thread | Owner | Work |
|---|---|---|
| `metricshub-tunnel-supervisor` | `TunnelService` | Config reconciliation, `hosts.updated` |
| `metricshub-tunnel-client` | `TunnelClient` | **All** tunnel state: connect, frames, heartbeats, sends (chained: the JDK client refuses concurrent sends), reconnection |
| `metricshub-tunnel-tool-N` | `ToolBridge` | One tool execution each. Bounded pool: `maxInFlight` limits live invocations, but a timed-out one gives back its slot and not its thread — a callback blocked in a socket read never observes its interruption — so a hard thread ceiling is what actually bounds the pile-up |
| `metricshub-tunnel-tool-timer` | `ToolBridge` | Request deadlines |

Two listeners, and they are not the same thing:

* **`WebSocket.Listener`** (the JDK's) is called on the HTTP client's own threads, and does deliberately as little as possible: bound the accumulation, reassemble a text frame, hand it to the tunnel thread, ask for the next one. Keep it that way — the next frame is only requested at the END of each callback, so blocking there stops frames arriving at all, and the heartbeat check then reports a peer that is talking as silent.
  * Three bounds, because a peer chooses how big a message is, how many pieces it arrives in, and whether those pieces carry anything. A **complete** message is backpressured by **demand**: the next message is requested only once this one has been handled. The `CompletionStage` `onText` returns is not what does it — the JDK is explicit that the stage has nothing to do with the invocation counter — so not asking for more is the thing that actually holds the peer back. An **incomplete** one is bounded by `maxPayloadBytes` of accumulated **UTF-8 bytes** — counted, not characters, since a character is a lower bound on its encoded size and 4 096 CJK characters would slip past a 4 096-byte cap at some 12 KiB on the wire — and separately by a fragment count, because an empty non-final fragment is legal and adds nothing to the size, so a stream of them would never trip the byte bound. Past any of them the connection is dropped `1009` and — the part that matters — no further fragment is requested.
* **`TunnelListener`** (ours) is called **on the tunnel thread**, and it does real work synchronously: `buildRegistration()` reads and maps the current agent context, `onRegistered` and `onDisconnected` change bridge state — the latter giving back the `maxInFlight` slots the lost connection's work was holding, which the bridge, outliving that connection, would otherwise hold until each invocation's own deadline. Only `onInvoke` hands off — to the tool pool, carrying the connection generation the answer will be bound to. Anything blocking added to the others stalls registration, heartbeats and reconnection alike, because that one thread owns them all.
  * **One exception**, and it is the one that matters when writing a listener: a `stop()` that cannot reach the tunnel thread at all — interrupted, or timed out because a callback is holding that thread — calls `onDisconnected` from the **stopping** thread instead. That case is precisely the one where the tunnel thread is unavailable, so a listener must not assume `onDisconnected` sees tunnel-thread state consistently; treat it as “discard what you were doing” and nothing more.

The bridge frees an invocation's in-flight slot exactly once, by whichever of three paths reaches it first: the worker's `finally` when it finishes, the deadline when the invocation timed out with its worker still running (or cancelled before it ever ran), and the rejection path when no thread was free to take it. So the deadline does not release the slot when the worker is *gone* — it releases it precisely when the worker has **not** finished, which is the whole point: Central has been told the invocation is over, so the slot is its to reuse even though the thread is not.

### 13.4 Configuration reference — `central.tunnel:`

```yaml
central:
  enabled: true
  url: https://central.example.com:4320
  headers:
    Authorization: Bearer ${env::CENTRAL_TOKEN}
  tunnel:
    # enabled: true
    # path: /ws/agent
    # heartbeatInterval: 30s
    # excludedTools: [ ssh_runCommand, winrm_runCommand ]
```

| Key | Default | Notes |
|---|---|---|
| `enabled` | `true` | Which `central.enabled` still has to allow. Set it to `false` for fleet management without exposing this agent's tools to Central |
| `path` | `/ws/agent` | On `central.url`, whose scheme becomes `ws` or `wss` accordingly — `ws` is accepted for loopback only, unless `central.insecure` is set |
| `endpoint` | — | A complete URL that overrides `central.url` and `path` entirely; for the deployment whose channels do not share an ingress. With neither, an enrolled agent uses the URL of `security/bootstrap.json` ([§9.1.2](#912-joining-with-the-install-command)) |
| `headers` | `{}` | Merged over `central.headers` key by key. Same rule: only when the deployment splits the channels |
| `certificateFile` | `central.certificateFile` | Same rule |
| `heartbeatInterval` | `30s` | Until the server imposes its own in `agent.registered`; values below 1 s fall back to the default |
| `excludedTools` | `[]` | Never advertised nor listed for a host, hence never invokable |

The payload cap and the concurrency cap are **not** configurable on the agent: the server sets them in `agent.registered`. The invocation timeout is not configurable either, but it does not come from the registration — every `tool.invoke` carries its own `timeoutMs`, and the agent falls back to five minutes if a request omits it.

### 13.5 On-disk state

None of its own. For an agent that is not enrolled, the uid comes from `security/metricshub-agent-uid` through `AgentInstanceUid` — the file OpAMP created, or creates it when OpAMP is disabled — so the fleet sees one agent whichever channel reports. For an enrolled agent, the uid is the one Central assigned at enrollment, which the tunnel takes from the enrollment coordinator; neither channel loads, creates nor rewrites it.

One exception, deliberate, and only for an agent that is not enrolled (for an enrolled one, OpAMP refuses `new_instance_uid`): an OpAMP server may reassign an agent's identity with `AgentIdentification.new_instance_uid`. The OpAMP client adopts it immediately and rewrites the file, but the tunnel reads the uid once, when its client is built, so the two channels report different identities until the `central:` configuration changes or the agent restarts. Reassignment is rare and neither channel loses data — the fleet simply sees two identities for the interval. Rebuilding the tunnel on reassignment is the fix if that ever matters.

### 13.6 Security decisions

| Decision | Rationale |
|---|---|
| Outbound only, `wss://` required outside a loopback **literal** | Credentials travel in the handshake headers, so cleartext is granted to `localhost`, `127.0.0.0/8` and `::1` as written — never to a name that merely resolves to one. The resolution that would matter is the one the HTTP client does when it connects, and a record can change between the two. `central.insecure` lifts the rule for every host, and a tunnel configured in cleartext that way logs a warning |
| Only the advertised tools and the protocol-extension and connector tools are invokable; `excludedTools` removes a tool from both | The registry is the security boundary; an operator withdraws a capability without touching the fleet |
| The local flag `metricshub.mcp.tool.destructive.enabled` gates only the agent's own MCP server and chat: every tool, the destructive ones included, is offered to Central with its access class (`write` for a destructive one), and Central decides itself (its tool classes, the user's permissions, an approval for every `write` tool) before invoking one | A remotely invoked tool never has more rights than a locally invoked one |
| Every outbound frame is bounded, and weighed in bytes | Measured at the socket, so it covers a registration and a `hosts.updated` as well as an answer: a fleet monitoring thousands of hosts can produce either above the cap, and sending it would close the tunnel (`1009`) rather than lose one frame. Above the cap, a result becomes `RESULT_TOO_LARGE`, a failure's detail is truncated rather than the failure going unreported, and anything still too large is dropped with an error in the log — the server's own deadline then ends that one invocation |
| Only actively monitored hosts are advertised | Central never routes to a resource the agent could not validate |
| `maxInFlight` bounds concurrent **invocations**; the work inside one is bounded by the tool, but it is cancelled with the invocation | A multi-host tool fans out internally, exactly as it does for the agent's own AI features — the tunnel exposes that concurrency, it does not introduce it. Bound it where it is configured (the tool's own pool size), not at the bridge, which cannot tell one tool's fan-out from another's. The deadline's interruption does reach that fan-out: `MultiHostToolExecutor` waits interruptibly and shuts its per-call pool down, so a timed-out invocation stops its per-host work instead of leaving it to run to completion unattended. Per-host work that ignores its interruption keeps its thread, as ever — and keeps the worker too, until its pool has terminated, so it stays under the same thread ceiling rather than accumulating a pool per cancelled invocation |
| Approvals for sensitive tools live in Central | The agent cannot tell an approved call from any other; the policy lives where the users are |

### 13.7 Test map

| Concern | Test |
|---|---|
| `central:` deserialization, and what a channel inherits from the roof | `CentralConfigTest`, `TunnelConfigTest`, `OpAmpConfigTest` |
| Registry snapshot: sorting, exclusion, defaults, revision stability | `ToolRegistrySnapshotTest` |
| Host inventory: group scoping, inactive resources skipped | `HostInventoryTest` |
| Identity and edition | `AgentDescriptorMapperTest` |
| Wire shape (golden `agent.register`), round trips, unknown types, fingerprint | `TunnelJsonTest` |
| **Tunnel over a real WebSocket** — headers, limits, invocation round trip, unknown types, reconnection, `4001`, heartbeat timeout, binary frame, unacknowledged registration, stop, TLS | `TunnelClientTest` against `FakeCentralServer` |
| Bridge: every error code, deadline answered once, caps, slots released when work outlives its session | `ToolBridgeTest` |
| Supervisor: config lifecycle, retries, `hosts.updated` | `TunnelServiceTest` |
| StartupHook wiring and Spring instantiation | `TunnelStartupHookTest` |
| **End to end** — real `ToolCallbackProvider`, `ListHosts` executed over the tunnel | `TunnelServiceEndToEndTest` |
| A cancelled invocation stops the multi-host fan-out inside it | `MultiHostToolExecutorTest` |

---

## Appendix — glossary

| Term | Meaning |
|---|---|
| **Offer** | Anything the server proposes: a package, a remote config, connection settings. The agent may refuse |
| **Full state report** | An `AgentToServer` carrying every reportable field, sent first, after a failure, or on `ReportFullState` |
| **Identity hash** | `PackageAvailable.hash` — identifies a *package build*, not just its content |
| **Detached runner** | The out-of-process installer that stops, upgrades and restarts the agent service |
| **Reconciliation** | The next process resolving the outcome of an upgrade whose result the previous process could not observe |
| **Deployment kind** | How MetricsHub was installed: `DEB`, `RPM`, `MSI`, `ARCHIVE`, `DOCKER`. Only the first three are upgradable |
