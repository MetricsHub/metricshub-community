
---

<div align=center>

[![Website](https://img.shields.io/website?up_message=available&down_message=down&url=https%3A%2F%2Fmetricshub.com&style=for-the-badge)](https://metricshub.com)
[![GitHub release (with filter)](https://img.shields.io/github/v/release/metricshub/metricshub-community?style=for-the-badge)](https://github.com/metricshub/metricshub-community/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/metricshub/metricshub-community/build-main.yml?style=for-the-badge)](https://github.com/MetricsHub/metricshub-community/actions/workflows/build-main.yml)
![GitHub top language](https://img.shields.io/github/languages/top/metricshub/metricshub-community?style=for-the-badge)
[![License](https://img.shields.io/badge/license-AGPL%203.0-7b3e7b?style=for-the-badge)](https://github.com/metricshub/metricshub-community/blob/main/LICENSE)

<a href="https://metricshub.com" target="_blank">
    <picture>
        <source media="(prefers-color-scheme: dark)" srcset=".github/images/logo-dark.svg">
        <source media="(prefers-color-scheme: light)" srcset=".github/images/logo-light.svg">
        <img alt="MetricsHub" src=".github/images/logo-light.svg" width="250">
    </picture>
</a>
<h4>MetricsHub®, is an open-source metrics collection tool that leverages OpenTelemetry for vendor-neutral observability.</h4>
</div>

---

## How to Install (Red Hat, Debian Linux)

```shell-session
curl -fsSL https://get.metricshub.com | bash
```

## Project Structure

This is a multi-module project:

- **/**: The root (parent of all submodules)
- **metricshub-engine**: The brain, the heart of this project. It houses the core logic and essential functionalities that power the entire system. It also loads each extension in its own dedicated class loader, so one extension's libraries and service registrations can never conflict with another's; extensions declare dependencies on sibling extensions through the `MetricsHub-Extension-Requires` manifest attribute.
- **metricshub-agent**: The MetricsHub Agent module includes a Command-Line Interface (CLI) and is responsible for interacting with the MetricsHub engine. It acts as an entry point, collecting and transmitting data to the OpenTelemetry Collector.
- **metricshub-ipmi-extension**: Provides support for the Intelligent Platform Management Interface (IPMI) to monitor and manage hardware at the firmware level.
- **metricshub-oscommand-extension**: Configures the commands and scripts that run on the collector itself.
- **metricshub-ssh-extension**: Runs commands and scripts over SSH, and reads files over SFTP.
- **metricshub-snmp-extension-common**: Contains common functionalities and utilities used by SNMP-based extensions.
- **metricshub-snmp-extension**: Enables Simple Network Management Protocol (SNMP) for monitoring and managing network devices.
- **metricshub-snmpv3-extension**: Adds support for SNMPv3, which includes enhanced security features like authentication and encryption.
- **metricshub-internaldb-extension**: Executes internal database queries using MetricsHub's internal database engine.
- **metricshub-win-extension-common**: Contains common functionalities and utilities used by Windows-specific extensions.
- **metricshub-wmi-extension**: Provides support for Windows Management Instrumentation (WMI) to gather detailed information about Windows systems.
- **metricshub-winrm-extension**: Enables the use of Windows Remote Management (WinRM) for remote management and monitoring of Windows-based systems.
- **metricshub-wbem-extension**: Supports the Web-Based Enterprise Management (WBEM) standard for accessing management information.
- **metricshub-ping-extension**: Enables testing the reachability of hosts using ICMP-based ping commands.
- **metricshub-jawk-extension**: Allows execution of Jawk scripts.
- **metricshub-jdbc-extension**: Provides support for monitoring SQL databases.
- **metricshub-jmx-extension**: Enables monitoring of Java applications through JMX (Java Management Extensions).
- **metricshub-emulation-extension**: Replays recorded protocol exchanges (HTTP, SNMP, WMI, WBEM, SSH, IPMI, JDBC, JMX) from local files, enabling offline testing and development without live infrastructure.
- **metricshub-hardware**: Hardware Energy and Sustainability module, dedicated to managing and monitoring hardware-related metrics, focusing on energy consumption and sustainability aspects.
- **metricshub-opamp-client**: In-house minimal [OpAMP](https://opentelemetry.io/docs/specs/opamp/) (Open Agent Management Protocol) client embedded in the MetricsHub Agent for remote management: status, identity and health reporting over HTTP polling, plus package-offer handling for automatic upgrades.
- **metricshub-yaml-configuration-extension**: Extension that loads configuration fragments from YAML files located in a configuration directory. The UI-managed `metricshub-ui.yaml` file is handled separately: it is always merged last, after the fragments of every configuration provider, so settings configured through the web UI override every other configuration source. An empty key (`key:`, `key: null` or `key: ~`) never erases a value set by another fragment, whatever the order in which the fragments are merged.
- **metricshub-programmable-configuration-extension**: Provides a programmable configuration mechanism, allowing users to define custom configurations through [Apache Velocity](https://velocity.apache.org/) scripts. Whitespace around Velocity directives in the generated YAML defaults to the `lines` mode, which prevents lines made only of `#set`, `#if`, `#foreach` or `#end` directives from producing blank lines, while preserving the indentation of the surrounding content. This default can be overridden with the `parser.space_gobbling` JVM system property, set through the JVM options of the MetricsHub launcher, for example `-Dparser.space_gobbling=structured`. The accepted values are `none`, `bc`, `lines` and `structured`; any other value is rejected with a warning and falls back to `lines`.
- **metricshub-web**: Provides a user interface for interacting with MetricsHub features and functionalities.
- **metricshub-it-common**: Contains common code and utilities used by integration tests across various modules.
- **metricshub-assets**: Generates the assets required to package MetricsHub Community for Windows, Debian, RedHat, and Docker platforms.

> [!TIP]
> Looking for connectors? Check the [MetricsHub Community Connectors](https://github.com/metricshub/community-connectors) repository.

## How to build the Project

### Requirements

- Have [Maven 3.x properly installed and configured](https://maven.apache.org/download.cgi).
- Latest LTS Release of [JDK 25 (Temurin)](https://adoptium.net).

### Embedded runtime

MetricsHub Community ships with a custom runtime built with `jlink` from [Eclipse Temurin](https://adoptium.net). The Temurin version is defined in the root `pom.xml` as `metricshub-jre.version` and is downloaded from the Adoptium API during packaging (see `metricshub-assets` scripts).

### Accessing the MetricsHub Maven Repository

MetricsHub artifacts (releases and *SNAPSHOT* versions, including the [MetricsHub Community Connectors](https://github.com/metricshub/community-connectors)) are published to the MetricsHub Maven repository:

* Releases: https://repo.metricshub.com/repository/maven-oss-releases/
* Snapshots: https://repo.metricshub.com/repository/maven-oss-snapshots/

To build the project, declare `https://repo.metricshub.com/repository/maven-public/` (for dependencies and plugins) and your credentials in your Maven `~/.m2/settings.xml`:

```xml
<settings>
  <servers>
    <server>
      <id>metricshub</id>
      <username>your-username</username>
      <password>your-token</password>
    </server>
  </servers>
  <profiles>
    <profile>
      <id>metricshub</id>
      <repositories>
        <repository>
          <id>metricshub</id>
          <url>https://repo.metricshub.com/repository/maven-public/</url>
          <snapshots>
            <enabled>true</enabled>
          </snapshots>
        </repository>
      </repositories>
      <pluginRepositories>
        <pluginRepository>
          <id>metricshub</id>
          <url>https://repo.metricshub.com/repository/maven-public/</url>
        </pluginRepository>
      </pluginRepositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>metricshub</activeProfile>
  </activeProfiles>
</settings>
```

> 💡 Releases are performed with the **Release** GitHub Actions workflow. The release repository refuses to redeploy an artifact: if a release fails while deploying, delete the components of this version on https://repo.metricshub.com before restarting the workflow, or release the next version instead.

### Build

To build the MetricsHub package, from `./metricshub`:

```sh
$ mvn clean package
```

#### Building Windows Packages (.msi)

- **Host:** Windows
- **Prerequisites:** [WiX Toolset 3.11](https://github.com/wixtoolset/wix3/releases/tag/wix3112rtm) configured in the `PATH`
- Execute the `mvn package` command within the MetricsHub root directory (`metricshub`).
- Execute the `metricshub-assets\target\assets-local\build-windows.cmd` command. The command will create a `packages` sub-directory containing the unsigned `.msi` file and the `MetricsHub` application folder.

#### Building Linux Packages (.deb, .rpm)

##### Building all Linux packages with Docker (recommended)

- **Host:** Windows
- **Prerequisites:** Docker Desktop with QEMU enabled for multi-arch builds
- Execute the `mvn package` command within the MetricsHub root directory (`metricshub`).
- Execute the `metricshub-assets\target\assets-local\build-docker-linux.cmd` command. The command will create a `packages` sub-directory containing the _x86_ and _arm64_ `.deb` and `.rpm` files and the `metricshub` application folder.

##### Building Linux package for your platform

- **Host:** Linux
- **Debian Prerequisites:** The following packages must be installed `fakeroot` and `gcc-multilib` (for _x86_)
- **RedHat Prerequisites:** The following package must be installed `rpm-build`
- Execute the `mvn package` command within the MetricsHub root directory (`metricshub`).
- Execute the `metricshub-assets/target/assets-local/build-linux.sh` command. The command will create a `packages` sub-directory containing the `.deb` **or** `.rpm` file and the `metricshub` application folder for your Linux distribution and CPU architecture.

## Checkstyle

In this project, we use Checkstyle to ensure consistent and clean Java code across our codebase.

Maven Checkstyle Plugin is configured globally in the main `pom.xml` file, and it verifies the Java code during the build process:

```xml
	<plugin>
		<artifactId>maven-checkstyle-plugin</artifactId>
		<version>3.3.0</version>
		<configuration>
			<sourceEncoding>${project.build.sourceEncoding}</sourceEncoding>
			<configLocation>checkstyle.xml</configLocation>
		</configuration>
		<executions>
			<execution>
				<id>validate</id>
				<phase>validate</phase>
				<goals>
					<goal>checkstyle</goal>
					<goal>check</goal>
				</goals>
			</execution>
		</executions>
	</plugin>
```

The Checkstyle rules that govern our code quality and style are defined in the `./checkstyle.xml` file. It's important to adhere to these rules to maintain code consistency and quality throughout the project.

The build will fail if one or more Checkstyle rules are violated.

To perform Checkstyle analysis and generate a report on violations, navigate to the directory of the Maven project you wish check and run the following `mvn` command:

```bash
mvn checkstyle:checkstyle
```

All the encountered Checkstyle issues are reported under the `target/site` directory.

To perform Checkstyle analysis and output violations to the console, navigate to the directory of the Maven project you wish check and run the following `mvn` command:

```bash
mvn checkstyle:check
```

## Code Formatting

Java code is formatted with the Eclipse formatter, through the [formatter-maven-plugin](https://github.com/revelc/formatter-maven-plugin) and the [`metricshub-eclipse-formatter.xml`](metricshub-eclipse-formatter.xml) profile at the root of the repository.

To format the Java code of a Maven module, or of the whole repository from its root, run:

```bash
mvn formatter:format
```

The build validates the formatting in the `validate` phase and fails if a file is not formatted.

Your IDE can format exactly like the build, with no extra tool:

* **VS Code** (Red Hat Java extension): set `java.format.settings.url` to the path of `metricshub-eclipse-formatter.xml`.
* **Eclipse**: import `metricshub-eclipse-formatter.xml` in *Preferences > Java > Code Style > Formatter*.
* **IntelliJ IDEA**: install the *Eclipse Code Formatter* plugin and point it at `metricshub-eclipse-formatter.xml`.

The React web UI in `metricshub-web/react` is still formatted with Prettier (`npm run format`).

## Submitting a PR

Before you submit a PR, make sure to use the available tools for code formatting, and ensure that the style checks and unit tests pass.

## License

License is GNU Affero General Public License v3.0. Each source file must include the AGPL-3.0 header (build will fail otherwise).
To update source files with the proper header, simply execute the below command:

```bash
mvn license:update-file-header
```

## Windows Installation and Upgrade

The Windows installer (`.msi`) protects `C:\ProgramData\MetricsHub`, because the agent runs as SYSTEM and runs
what the configuration files describe:

- only SYSTEM and administrators may change the configuration (`config`): edit or add a file as an
  administrator, with elevation;
- only SYSTEM and administrators may open the security directory (`security`), which holds the KeyStore;
- **a file that an account which is not an administrator of the computer created, and any link, is moved to a
  quarantine folder** (`C:\ProgramData\MetricsHub\quarantine-...`) at each installation and upgrade: the agent no
  longer uses it, so what such a configuration file described is no longer monitored until an administrator puts
  it back. On 3.9.08 and before, any user could create such a file. The KeyStore is never lost: it is copied.

See [Security Contract — Windows](security-windows-contract.md) for the rules, and its section
[Quarantine](security-windows-contract.md#quarantine) to see what an installation moved and to put a file back.

## MetricsHub Central

The agent can be managed by a **MetricsHub Central** server over two outbound channels, both
declared under the single `central:` section of `metricshub.yaml` and both **disabled by default**:

- **OpAMP** — the agent polls the server, reporting its identity, status and health, and performs
  the automatic package upgrades the server offers (Debian, RPM and Windows MSI installations).
- **The Central tunnel** — a persistent outbound WebSocket over which the agent advertises
  the troubleshooting tools it exposes and the hosts it actually monitors, so the Central can run
  those tools against any monitored host from a single assistant.

Neither channel needs an inbound firewall rule: the agent always dials out, and every server
instruction is an offer the agent validates against its own local policy before acting on it.

See [Fleet Management — OpAMP and the Central Tunnel](central-fleet-management.md) for the
`central:` configuration reference, the workflows and the security decisions, and
[Central Tunnel Protocol](central-tunnel-protocol.md) for the wire format.

## Documentation

### Product Documentation

The official MetricsHub product documentation is available at:

https://metricshub.com/docs/latest

### Internal / Intermediary Documentation

The following documents are intended for internal use or as intermediary technical references within the repository.

| Document                                                                       | What it covers                                                                                                                                                                                                                             |
| ------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| [Fleet Management — OpAMP and the Central Tunnel](central-fleet-management.md) | The two channels toward a MetricsHub Central server: connection model, protocol, component responsibilities, workflows, upgrade state machine, threading, on-disk state, the `central:` configuration reference and the security decisions |
| [Central Tunnel Protocol](central-tunnel-protocol.md)                          | The wire format of the Central tunnel: connection, envelope, messages, lifecycle, tool invocation, compatibility rules                                                                                                                     |
| [Security Contract — Windows](security-windows-contract.md)                    | What the Windows installer protects under `C:\ProgramData\MetricsHub` (configuration, security directory, KeyStore), who is trusted, when it refuses an installation or an upgrade, and what to do then                                    |
| [UI — Guided Configuration](UI.md)                                             | The guided configuration forms of the web interface                                                                                                                                                                                        |
| [Recording and Emulation Guide](EMULATION.md)                                  | Recording protocol exchanges from a real target and replaying them offline                                                                                                                                                                 |
| [Instructions for AI Agents](AGENTS.md)                                        | The build, formatting and validation workflow expected before a change is proposed                                                                                                                                                         |

### Technical notes

[TECHNICAL_NOTES.md](TECHNICAL_NOTES.md) collects the behavior and configuration details that have
no document of their own:

| Note                                                                                    | What it covers                                                                                                  |
| --------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------- |
| [MCP Server](TECHNICAL_NOTES.md#mcp-server)                                             | The MCP endpoints served on the web port, the `web:` settings that tune or disable the legacy SSE transport, and the metrics tools' `monitorTypes` filter |
| [listFiles and readFile sources](TECHNICAL_NOTES.md#listfiles-and-readfile-sources)     | How the listFiles and readFile sources access local, SSH and WinRM files, and how their wildcards match         |
| [Local command and SSH health checks](TECHNICAL_NOTES.md#local-command-and-ssh-health-checks) | Local execution, the `metricshub.host.up` protocol label, and the timeout of the local commands                            |
