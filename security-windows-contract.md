# Security contract: configuration, security directory and KeyStore on Windows

What MetricsHub protects on a Windows host, who may change it, and what the installer guarantees.

## Why it matters

The MetricsHub agent runs as SYSTEM.

- It reads **every** file in `C:\ProgramData\MetricsHub\config` and runs what they describe, local commands included.
- `C:\ProgramData\MetricsHub\security` holds the KeyStore, whose master key decrypts the passwords of the configuration, the agent identity, and the address of the MetricsHub Central the agent connects to. That Central may call the agent's tools on the monitored hosts, commands included.

Whoever can change these files can run commands as SYSTEM on the host, and on the monitored hosts with the credentials of the configuration.

## Who is trusted

**SYSTEM** and the local **Administrators** group, identified by their SIDs (`S-1-5-18` and `S-1-5-32-544`), so on any Windows language. Nobody else may own or change the files below `C:\ProgramData\MetricsHub`.

## Access

| Folder                                                                 | Read                          | Change                 |
| ---------------------------------------------------------------------- | ----------------------------- | ---------------------- |
| `C:\ProgramData\MetricsHub`, and every folder below it (`config`, ...) | SYSTEM, Administrators, Users | SYSTEM, Administrators |
| `C:\ProgramData\MetricsHub\security`                                   | SYSTEM, Administrators        | SYSTEM, Administrators |

Every file and folder below `C:\ProgramData\MetricsHub`:

- is owned by SYSTEM or Administrators;
- is not a link (junction, symbolic link), and a file has no other hard link;
- gives the other accounts read access at most.

## Configuration files

- Edit or add a configuration file from an elevated editor or prompt.
- To deploy the same file on many hosts (a license, a shared configuration), copy it with your deployment tool running as SYSTEM or as an administrator: SCCM, Intune, a Group Policy computer startup script, Ansible, ... A file copied by a standard account, or by a Group Policy logon script, is owned by that account: the next installation or upgrade is refused.
- What a configuration template (`.vm`) reads remotely, from a URL, a file share or a database, becomes configuration that the agent runs as SYSTEM. Protect that source like the `config` folder: only administrators may change it. Whoever can change it controls every agent that reads it.
- Do not replace a file or a folder by a link: the installer refuses it.

## Security directory and KeyStore

- The installer creates the security directory as SYSTEM. Its access is SYSTEM and Administrators only, and it does not inherit the access of `C:\ProgramData`.
- The installer creates the KeyStore as SYSTEM, whoever starts the installation. Only SYSTEM and Administrators may read it.
- The agent and the `enroll` command keep it that way: each file they write there is restricted to its owner, SYSTEM and Administrators.
- Do not copy, link or edit these files by hand.

## What the installer does, on installation and upgrade

1. It removes the previous version and copies the program files, in one transaction: when a later step fails, Windows restores the version that was installed, and it keeps running.
2. **As SYSTEM, before the service starts, it checks every file and folder below `C:\ProgramData\MetricsHub`.** It refuses the installation when one of them is a link, is a file with another hard link, is owned by another account than SYSTEM or Administrators, or gives another account more access than Windows gives Users in `C:\ProgramData` (read, and create files).
3. It creates the missing folders, applies the access above, then checks everything again.
4. As SYSTEM, it creates the KeyStore when missing. The KeyStore inherits the access of the security directory.
5. It starts the service.

**The installer never repairs.** It does not take over a file owned by another account: through a hard link, taking a file over as SYSTEM would change the access of another file elsewhere. An administrator decides, with the procedure below.

## When the installation fails

A refused installation ends on the page "MetricsHub Setup Wizard ended prematurely", which does not give the reason. To find it:

1. Run the installation again with a log, from an elevated prompt:

   ```
   msiexec /i metricshub-community-<version>.msi /l*v "%TEMP%\metricshub-install.log"
   ```

2. Find the reason. The log lists every refused file or folder, each followed by the commands that put it right:

   ```
   findstr /C:"WixQuietExec:" "%TEMP%\metricshub-install.log"
   ```

   ```
   C:\ProgramData\MetricsHub\config\extra.yaml is owned by PC\alice.
     takeown /F "C:\ProgramData\MetricsHub\config\extra.yaml" /A
     icacls "C:\ProgramData\MetricsHub\config\extra.yaml" /reset
   ```

3. Read what is listed, then run its commands from an elevated prompt:
   - `... is owned by <account>` or `... gives access to <account>`: that account could change the file. Check its content, or delete it, before giving it to Administrators with the commands listed.
   - `... is a link`: `rmdir` removes a junction, not its target; `del` removes a symbolic link to a file.
   - `... has another hard link`: `del` removes that name. The other links keep the content.

   **Do not reset the access of the whole `C:\ProgramData\MetricsHub` tree** (`icacls /reset /T`): until the next successful installation, Users could read the KeyStore. The commands listed never give more access than the file had: inside the security directory, they leave SYSTEM and Administrators only.

4. Run the installation again.

## Upgrading from 3.9.08

- **Installed by an administrator from an elevated session**: the upgrade passes and applies the access above.
- **Installed by a standard user who typed an administrator's password**, or a user added files below `C:\ProgramData\MetricsHub`: the upgrade is refused, and 3.9.08 is restored and keeps running. Follow the procedure above. That user could read the master key of the KeyStore: consider the encrypted passwords of the configuration exposed.

## Limits

- This contract covers Windows. Linux and Docker are not covered here.
