# Security contract: configuration, security directory and KeyStore on Windows

What MetricsHub protects on a Windows host, who may change it, and what the installer guarantees.

## Why it matters

The MetricsHub agent runs as SYSTEM.

- It reads **every** file in `C:\ProgramData\MetricsHub\config` and runs what they describe, local commands included.
- `C:\ProgramData\MetricsHub\security` holds the KeyStore, whose master key decrypts the passwords of the configuration, the agent identity, and the address of the MetricsHub Central the agent connects to. That Central may call the agent's tools on the monitored hosts, commands included.

Whoever can change these files can run commands as SYSTEM on the host, and on the monitored hosts with the credentials of the configuration.

## Who is trusted

- **SYSTEM** and the local **Administrators** group, identified by their SIDs (`S-1-5-18` and `S-1-5-32-544`), so on any Windows language.
- **The account of an administrator of this computer.** Without elevation, what an administrator creates belongs to their own account, not to the Administrators group: a file copied into `config` from Explorer, or the KeyStore that a setup started by double-click created before 3.9.09. The installer keeps these files and gives them to Administrators.

Every other account is **not trusted**: it may read the configuration at most.

The installer asks Windows whether an account is an administrator of this computer, through nested and domain groups too. When Windows cannot tell, the account is not trusted, and the installation log says so:

- the domain does not answer;
- the account is a Microsoft Entra ID account: Windows cannot compute its groups. It is trusted only when the account itself is a member of Administrators, not when it is an administrator through an Entra role or group.

## Access

| Folder                                                                 | Read                          | Change                 |
| ---------------------------------------------------------------------- | ----------------------------- | ---------------------- |
| `C:\ProgramData\MetricsHub`, and every folder below it (`config`, ...) | SYSTEM, Administrators, Users | SYSTEM, Administrators |
| `C:\ProgramData\MetricsHub\security`                                   | SYSTEM, Administrators        | SYSTEM, Administrators |
| `C:\ProgramData\MetricsHub\quarantine-...`                             | SYSTEM, Administrators        | SYSTEM, Administrators |

After an installation, every file and folder the agent uses below `C:\ProgramData\MetricsHub`:

- is owned by SYSTEM or Administrators;
- is not a link (junction, symbolic link), a file has no other hard link, and no name ends with a dot or a space;
- gives the accounts that are not trusted read access at most.

Users read the configuration because `C:\ProgramData` lets them. **They keep it only when `C:\ProgramData\MetricsHub` already gives them that read access, inherited by its files and folders, and denies no access to any account. When an administrator gave them less, the installer gives Users no access.** Do so when the configuration holds passwords that are not encrypted.

The installer sets the access of `C:\ProgramData\MetricsHub` itself at each installation and upgrade: any other entry on that folder is removed. To give another account read access, grant it on a folder below (`config`): the installer keeps it. A right to change given to an account that is not trusted is removed.

## What the installer does, on installation and upgrade

As SYSTEM, after the program files are copied and before the service starts, the installer makes `C:\ProgramData\MetricsHub` safe. **It refuses nothing a real installation holds, deletes nothing, and never follows a link.** What it cannot trust, it moves to a [quarantine folder](#quarantine) that the agent never reads.

### The folder `C:\ProgramData\MetricsHub`

| It is...                                             | The installer...                                                                                                                                                   |
| ---------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| missing                                              | creates it, with the access above from its first moment.                                                                                                           |
| owned by a trusted account (every real installation) | applies the access above.                                                                                                                                          |
| a link, or owned by an account that is not trusted   | renames it to `C:\ProgramData\MetricsHub.aside-<random>` and creates a new one. When it cannot, [the installation fails](#when-the-installation-fails).           |

A folder that an account which is not trusted prepared before the installation is the one case that is never repaired where it is: a program of that account that has it open could give its access back. The installer of MetricsHub never creates such a folder.

### The folders below it (`config`, `otel`, `upgrade`, ...)

| The folder is...                                             | The installer...                                                      |
| ------------------------------------------------------------ | --------------------------------------------------------------------- |
| owned by a trusted account                                   | keeps it. It gives it to Administrators when an administrator's own account owned it. |
| owned by an account that is not trusted                      | gives it to Administrators and resets its access, where it is.        |
| changeable by an account that is not trusted                 | resets its access.                                                    |
| a link, or its name ends with a dot or a space               | moves it to quarantine, without following it.                         |

A folder is repaired where it is, never moved: Windows cannot move a folder while a file below it is open.

### The files

| The file is...                                                                                  | The installer...                                                       |
| ----------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------- |
| owned by a trusted account                                                                      | keeps it. It gives it to Administrators when an administrator's own account owned it. |
| owned by a trusted account, but changeable by an account that is not trusted                    | keeps it and resets its access.                                        |
| owned by an account that is not trusted                                                         | **moves it to quarantine.**                                            |
| a link, a file with another hard link, a name that ends with a dot or a space, or unreadable    | **moves it to quarantine.**                                            |

### The security directory

| `security` is...                         | The installer...                                             |
| ---------------------------------------- | ------------------------------------------------------------ |
| missing                                  | creates it.                                                  |
| owned by a trusted account               | keeps it.                                                    |
| owned by an account that is not trusted  | gives it to Administrators, where it is.                     |
| a link                                   | moves the link to quarantine and creates a new directory.    |

Then, in every case, only SYSTEM and Administrators may open it, and it does not inherit the access of `C:\ProgramData\MetricsHub`. Its files inherit that access only. The files of the security directory follow the rules of the files above: one that an account which is not trusted owns goes to quarantine. The KeyStore is the exception.

### The KeyStore (`security\metricshub-keystore.p12`)

The KeyStore holds the master key that decrypts every encrypted password of the configuration, the API keys and the users of the web interface. Without it, all of them are lost at once. So it is never just set aside.

| The KeyStore is...                                                     | The installer...                                                                                                                                                         |
| ---------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| missing                                                                | creates it as SYSTEM, whoever starts the installation.                                                                                                                   |
| owned by a trusted account                                             | keeps it as it is: same key, the encrypted passwords stay valid.                                                                                                         |
| owned by an account that is not trusted, or has another hard link      | **copies it**: the original goes to quarantine, and a new file, created by SYSTEM, receives the same bytes. The encrypted passwords stay valid.                          |
| a link                                                                 | moves it to quarantine without copying it, then creates a new KeyStore: the passwords must be encrypted again.                                                           |

The KeyStore is copied before the original moves. When it cannot be copied, or the copy cannot take its place, because a program has it open, the original stays where it is and [the installation fails](#when-the-installation-fails): the key is never lost.

A copied KeyStore works, but its key is no longer a secret: the account that owned the original could read it, and could add API keys or users to it. The installation log names that account. Follow [After a KeyStore was copied](#after-a-keystore-was-copied).

### Then

1. As SYSTEM, the installer creates the KeyStore when missing.
2. It checks the tree again. See [When the installation fails](#when-the-installation-fails).
3. It starts the service.

## Quarantine

The quarantine folder is `C:\ProgramData\MetricsHub\quarantine-<date>-<random>`, one per installation that moved something. Only SYSTEM and Administrators may open the folder. The agent never reads it, and a later installation leaves it as it is. A file in it keeps the owner and the access it had: the account that owned it can still open it by its full path, and change it. Each entry keeps the path it had: `quarantine-...\config\extra.yaml` was `config\extra.yaml`.

**The hosts and settings that a quarantined configuration file described are no longer monitored**, until an administrator puts the file back. When no configuration file is left in `config`, the agent writes the example configuration there.

To know whether an installation moved something:

- look for a `quarantine-...` folder in `C:\ProgramData\MetricsHub`;
- or read the installation log, which names each entry and why it was moved. For an upgrade sent by MetricsHub Central, it is `C:\ProgramData\MetricsHub\upgrade\msiexec.log`. Otherwise, start the installation from an elevated PowerShell prompt with a log, then list its lines:

  ```
  msiexec /i metricshub-community-<version>.msi /l*v "$env:TEMP\metricshub-install.log"
  ```

  ```
  Select-String -Path "$env:TEMP\metricshub-install.log" -Pattern 'WixQuietExec64:'
  ```

  ```
  ... Moved C:\ProgramData\MetricsHub\config\extra.yaml to C:\ProgramData\MetricsHub\quarantine-20261211-101502-3f9a1c2e: it is owned by PC\bob.
  ```

  A `#` stands for a character the log cannot show.

To put a file back, as an administrator:

1. Read it. A configuration file is run by the agent as SYSTEM: keep only what you know. Its owner may still change it in the quarantine folder: read the copy again once it is in its folder.
2. **Copy** it to its folder, from an elevated prompt or from Explorer. Never move it back: a moved file keeps its owner, and the next installation moves it to quarantine again.
3. Delete the quarantine folder when nothing in it is needed any more.

### After a KeyStore was copied

The account named in the installation log could read the master key. When it is not an account you trust with every password of the configuration:

1. Stop the MetricsHub service and delete `security\metricshub-keystore.p12`.
2. Change the passwords of the configuration and encrypt them again with `metricshub-encrypt`, from an elevated prompt: it creates a new KeyStore.
3. Create the API keys and the users of the web interface again, then start the service.

## Configuration files

- Edit or add a configuration file as an administrator. Elevation is needed: Explorer asks for it, an editor must be started as administrator.
- Copy a file into `config`, never move it there: a moved file keeps the owner and the access it had where it was.
- To deploy the same file on many hosts (a license, a shared configuration), copy it with your deployment tool running as SYSTEM or as an administrator: SCCM, Intune, a Group Policy computer startup script, Ansible, ...
- A file that an account which is not an administrator created is moved to quarantine by the next installation or upgrade. On 3.9.08 and before, any user could create one.
- What a configuration template (`.vm`) reads remotely, from a URL, a file share or a database, becomes configuration that the agent runs as SYSTEM. Protect that source like the `config` folder: only administrators may change it. Whoever can change it controls every agent that reads it.
- Do not replace a file or a folder by a link: the installer moves it to quarantine.
- Do not copy, link, edit or delete the files of the security directory by hand, except to keep a backup that only administrators may read. A security directory that the product creates again, after it was deleted, inherits the read access of Users until the next installation.

## When the installation fails

The installation fails, on the page "MetricsHub Setup Wizard ended prematurely", in two cases only:

- `C:\ProgramData\MetricsHub` is a link or belongs to an account that is not trusted, and it cannot be renamed;
- a file or folder that is not safe is left in `config`, `otel` or `security`, which the agent loads: it could be neither moved nor repaired, after five tries, because a program has it open.

Both need a program of an account that is not trusted, running during the installation. What cannot be made safe anywhere else is written to the installation log, and the installation goes on.

**As in every earlier version, an upgrade removes the previous version before it installs the new one: after a failed upgrade, MetricsHub is no longer installed.** The configuration and the KeyStore are still in `C:\ProgramData\MetricsHub`.

1. Get the installation log, as in [Quarantine](#quarantine). It names the entries, each followed by `is not safe`.
2. Close the program that has them open, or restart the computer.
3. Run the installation again.

## Upgrading from 3.9.08

- **Installed by an administrator**, from an elevated prompt or by double-click: the upgrade passes and nothing is moved. The security directory and the KeyStore that a double-click setup left to the administrator's own account are given to Administrators. From then on, elevation is needed to add or edit a configuration file.
- **Installed from the session of a standard user, who typed an administrator's password**: the upgrade passes. The security directory, which belonged to that user, is given to Administrators, and the KeyStore is copied: the encrypted passwords keep working. That user could read the master key: follow [After a KeyStore was copied](#after-a-keystore-was-copied).
- **A user who is not an administrator added files below `C:\ProgramData\MetricsHub`**: the upgrade passes, and these files are in quarantine. What they described is no longer monitored until an administrator puts them back, see [Quarantine](#quarantine).
- **An administrator through a Microsoft Entra ID role or group** created files there: Windows cannot confirm that account, so these files are in quarantine too. Put them back the same way.
- **On a Windows in a language other than English**, 3.9.08 left the KeyStore readable by every user of the computer: its setup named the Administrators group in English. The upgrade passes and closes it. When users who are not administrators had access to the computer, consider the master key read: follow [After a KeyStore was copied](#after-a-keystore-was-copied).

## Limits

- This contract covers the Windows MSI of MetricsHub Community and of MetricsHub Enterprise. The Windows ZIP package, Linux and Docker are not covered here.
- The protection is applied at installation and upgrade. Between two of them, the agent does not check the owner of the files it loads.
- On 3.9.08 and before, any user of the computer could already make the agent run a configuration file as SYSTEM. The upgrade closes that door from then on; it cannot undo what such a user did before.
- A user who is not an administrator and has a program running during the upgrade may keep an access the installer cannot see: a folder they owned and still have open, a file an administrator owns that they had open for writing, a file created in a pending NTFS transaction. Restart the host before the upgrade when such a user is not trusted.
- A hard link from the tree to a file elsewhere that an account which is not trusted could already write: the access of that file is reset when its owner is trusted.
- The administrators' own accounts are trusted: a program running in an administrator's session without elevation can create a file that the installer keeps.
- Moving the data elsewhere through a link (`C:\ProgramData\MetricsHub`, `config` or `security` replaced by a junction) is not supported: the link is put aside, and the product starts with empty folders.
- The quarantine is reported in the installation log and by the `quarantine-...` folder only: the agent does not warn about it yet.
- When an application control policy (WDAC, AppLocker) constrains Windows PowerShell for SYSTEM, the installer cannot examine the tree. It only restricts the security directory and its files to SYSTEM and Administrators, and says so in the installation log: `config` stays as it was, and the owner of the files is not examined. When the security directory or `C:\ProgramData\MetricsHub` is a link, it protects nothing.
- The installer needs Windows PowerShell 5.1 with .NET Framework 4.6.2 or later, which Windows 10 (1607), Windows Server 2016 and later include.
- When MetricsHub is installed outside `C:\Program Files`, protect the installation directory yourself: the setup runs a script from it as SYSTEM.
