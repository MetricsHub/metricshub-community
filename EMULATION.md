# MetricsHub Recording and Emulation Guide

This guide explains how to:

- record protocol exchanges from a real target
- replay recorded data offline with emulation flags
- run protocol-specific CLI examples

## 1) Quick start

1. Run your normal `metricshub` CLI command with `--record`.
2. Keep the generated protocol folders.
3. Re-run with `--emulate-* <directory>` to replay without live calls.

## 2) Recording mode

Enable recording with:

- `-rec`
- `--record`

Example:

```bash
metricshub SER01 -t oob --https -u USER -c +RedFish --record
```

This will record the HTTP requests and responses to the RedFish API under the `http` folder (Linux: `/opt/metricshub/logs/http` / Windows: `C:\Program Files\MetricsHub\logs\http`)

When recording is enabled, MetricsHub writes protocol-specific folders under its default output directory (Linux: `/opt/metricshub/logs` / Windows: `C:\Program Files\MetricsHub\logs`), for example `http`, `wbem`, `command`, `jdbc`, `ipmi`, `jmx`, `wmi`, each containing an `image.yaml` index plus response files.

Each response file is named after its request, with a number that keeps every response to the same request: for example `usysfault-1.txt` for a command, `api-rest-filesystems-1.txt` for an HTTP request, `win32_diskdrive-1.csv` for a WMI query. The names leave out the arguments, query strings, identifiers and credentials. The replay reads the file name from `image.yaml`, so a file can be renamed as long as its entry is updated.

## 3) Emulation mode

Use one or more emulation flags to replay recorded data:

- `--emulate-http <dir>`
- `--emulate-snmp <dir>`
- `--emulate-ssh <dir>`
- `--emulate-wbem <dir>`
- `--emulate-jdbc <dir>`
- `--emulate-ipmi <dir>`
- `--emulate-jmx <dir>`
- `--emulate-wmi <dir>`

Example:

```bash
metricshub SER01 -t oob --emulate-http /opt/metricshub/logs/http -c +RedFish 
```

## 4) SNMP recording and emulation

- SNMP emulation expects `.walk` files in the provided directory.
- SNMP is replayed from walk files (not from an `image.yaml` recorder index).

### SNMP recording mode

Use the `snmpcli` CLI tool to record SNMP walk files.

```bash
snmpcli dev-01 --walk 1.3.6.1 --community public --version v1 --port 161 --timeout 60 > /opt/metricshub/logs/snmp/1.3.6.1.walk
```

### SNMP emulation mode

Use the `--emulate-snmp` flag to replay the recorded SNMP walk files.

```bash
metricshub --host demo.local --emulate-snmp /opt/metricshub/logs/snmp -c +MIB2
```

## 5) Emulation mode through metricshub.yaml

The following example shows how to use the emulation mode through the `metricshub.yaml` file:

```yaml
resources:
  localhost:
    attributes:
      host.name: localhost
      host.type: windows
    protocols:
      emulation:
        wmi: # protocol name (accepted values: http, snmp, ssh, wbem, jdbc, ipmi, jmx, wmi)
          directory: src/it/resources/WinStorageSpaces/emulation/wmi # directory containing the emulation files
    connectors: [ +WinStorageSpaces ] # connectors to use for the emulation
```

## 6) Tips and troubleshooting

- Use absolute paths for emulation directories to avoid ambiguity.
- Make sure each protocol flag points to the matching protocol folder.
- Do not combine an emulation with live protocols on the same resource: the recordings answer first, for every request that they can hold.
- The commands are recorded in the `command` folder, whatever runs them (SSH, WMI, WinRM or the collector), and replayed with `--emulate-ssh <dir>/command`, in addition to `--emulate-wmi <dir>/wmi` for a Windows connector.
- If a source fails with `No recorded ... response`, verify the expected request exists in that protocol's recorded files. The error of a source says why the recording cannot be read (no input directory, a missing or invalid `image.yaml`, an unreadable response file), except for HTTP and IPMI, whose reason is in the agent log.

## 7) Limitations

- Only the requests that answered are recorded: a request that failed (a timeout, an HTTP error status, an SQL error...) fails again when it is replayed, and so does its source.
- The `listFiles`, `readFile` and `eventLog` sources are not recorded. When replayed, their sources fail: with `continueOnFailure: false` (the default), the job of such a source stops.
