# Security contract: configuration, security directory and KeyStore on Windows

What MetricsHub protects on a Windows host, who may change it, and what the installer guarantees.

## Why it matters

The MetricsHub agent runs as SYSTEM.

- It reads **every** file in `C:\ProgramData\MetricsHub\config` and runs what they describe, local commands included.
- `C:\ProgramData\MetricsHub\security` holds the KeyStore, whose master key decrypts the passwords of the configuration, the agent identity, and the address of the MetricsHub Central the agent connects to. That Central may call the agent's tools on the monitored hosts, commands included.

Whoever can change these files can run commands as SYSTEM on the host, and on the monitored hosts with the credentials of the configuration.

## Who is trusted

- **SYSTEM** and the local **Administrators** group, identified by their SIDs (`S-1-5-18` and `S-1-5-32-544`), so on any Windows language.
- **The account of an administrator of this computer.** Without elevation, what an administrator creates belongs to their own account, not to the Administrators group: a file copied into `config` from Explorer, or the KeyStore that a setup started by double-click created before 3.9.09. The installer accepts these files and gives them to Administrators.

Nobody else may own or change the files below `C:\ProgramData\MetricsHub`.

The installer asks Windows whether an account is an administrator of this computer, through nested and domain groups too. When Windows cannot tell, because the domain does not answer or the account is not a direct member of Administrators, the account is not trusted.

## Access

| Folder                                                                 | Read                          | Change                 |
| ---------------------------------------------------------------------- | ----------------------------- | ---------------------- |
| `C:\ProgramData\MetricsHub`, and every folder below it (`config`, ...) | SYSTEM, Administrators, Users | SYSTEM, Administrators |
| `C:\ProgramData\MetricsHub\security`                                   | SYSTEM, Administrators        | SYSTEM, Administrators |

After an installation, every file and folder below `C:\ProgramData\MetricsHub`:

- is owned by SYSTEM or Administrators;
- is not a link (junction, symbolic link), a file has no other hard link, and no name ends with a dot or a space;
- gives the accounts that are not trusted read access at most.

Users read the configuration because `C:\ProgramData` lets them. **When an administrator removed their access from `C:\ProgramData\MetricsHub`, or denied an access there to any account, the installer gives Users no access.** Do so when the configuration holds passwords that are not encrypted.

## Configuration files

- Edit or add a configuration file as an administrator. Elevation is needed: Explorer asks for it, an editor must be started as administrator.
- To deploy the same file on many hosts (a license, a shared configuration), copy it with your deployment tool running as SYSTEM or as an administrator: SCCM, Intune, a Group Policy computer startup script, Ansible, ...
- A file that an account which is not an administrator created makes the next installation or upgrade fail. On 3.9.08 and before, any user could create one.
- What a configuration template (`.vm`) reads remotely, from a URL, a file share or a database, becomes configuration that the agent runs as SYSTEM. Protect that source like the `config` folder: only administrators may change it. Whoever can change it controls every agent that reads it.
- Do not replace a file or a folder by a link: the installer refuses it.

## Security directory and KeyStore

- The installer creates the security directory as SYSTEM. Its access is SYSTEM and Administrators only, and it does not inherit the access of `C:\ProgramData\MetricsHub`.
- The installer creates the KeyStore as SYSTEM, whoever starts the installation. Only SYSTEM and Administrators may read it.
- An upgrade keeps the KeyStore it finds: the encrypted passwords of the configuration stay valid.
- Do not copy, link, edit or delete these files or this directory by hand. A security directory that the product creates again, after it was deleted, inherits the read access of Users until the next installation.

## What the installer does, on installation and upgrade

1. It removes the previous version and copies the program files, in one transaction: when a later step fails, Windows restores the version that was installed, and it keeps running.
2. **As SYSTEM, before the service starts, it checks every file and folder below `C:\ProgramData\MetricsHub`.** It refuses the installation when one of them is a link, is a file with another hard link, has a name that ends with a dot or a space, or is owned or may be changed by an account that is not trusted.
3. It creates the missing folders, applies the access above, gives to Administrators what an administrator's own account owned, and checks everything again.
4. As SYSTEM, it creates the KeyStore when missing. The KeyStore inherits the access of the security directory.
5. It starts the service.

**The installer never takes over what an account that is not trusted created.** Through a hard link, it would change the access of another file elsewhere. And a program that already has the file open can still write to it afterwards, whatever its new owner and access. An administrator removes these files, with the procedure below.

## When the installation fails

A refused installation ends on the page "MetricsHub Setup Wizard ended prematurely", which does not give the reason. An upgrade sent by MetricsHub Central is refused the same way: the agent stays on its version and reports the failure. The reason is in the installation log.

1. Get the log:
   - for an upgrade sent by MetricsHub Central: `C:\ProgramData\MetricsHub\upgrade\msiexec.log`;
   - otherwise, run the installation again from an elevated prompt:

     ```
     msiexec /i metricshub-community-<version>.msi /l*v "%TEMP%\metricshub-install.log"
     ```

2. List the refused files and folders, from PowerShell (`findstr` cannot read this log):

   ```
   Select-String -Path "$env:TEMP\metricshub-install.log" -Pattern 'WixQuietExec'
   ```

   ```
   ... C:\ProgramData\MetricsHub\config\extra.yaml is owned by PC\bob.
   ```

   A `#` stands for a character the log cannot show: find that file in its folder.

3. As an administrator, for each of them:
   - **Delete it** when you do not know it.
   - **To keep a file**, copy it to a new file, check the content of the copy, delete the original, then rename the copy.
   - **Never take ownership of the original, and never reset its access** (`takeown`, `icacls /reset`): a program that has it open could still change it afterwards. Resetting the access of the whole tree would also let Users read the KeyStore.
   - A link: `rmdir` removes a junction, not its target; `del` removes a symbolic link to a file, or one name of a file with several hard links.
   - A name that ends with a dot or a space: `del "\\?\C:\ProgramData\MetricsHub\config\name."`, or `rmdir` for a folder.

4. Run the installation again.

## Upgrading from 3.9.08

- **Installed by an administrator**, from an elevated prompt or by double-click: the upgrade passes. The security directory and the KeyStore that a double-click setup left to the administrator's own account are given to Administrators.
- **Installed from the session of a standard user, who typed an administrator's password**: the upgrade is refused, and 3.9.08 is restored and keeps running. The security directory and the KeyStore belong to that user, who could read the master key: consider the encrypted passwords of the configuration exposed. Follow the procedure above. To keep the KeyStore, create a new folder as an administrator, copy the KeyStore into it, delete the security directory and give its name to the new folder. Better: delete the security directory, upgrade, then change these passwords and encrypt them with the KeyStore the setup creates.
- **A user who is not an administrator added files below `C:\ProgramData\MetricsHub`**: the upgrade is refused the same way. Follow the procedure above.

## Limits

- This contract covers the Windows MSI of MetricsHub Community. The Windows ZIP package, Linux and Docker are not covered here.
- The protection is applied at installation and upgrade. Between two of them, the agent does not check the owner of the files it loads.
- A user who is not an administrator and was present before the upgrade, with a program left running, may keep an access the installer cannot see (a folder already open, a file created in a pending NTFS transaction). Restart the host before the upgrade when such a user is not trusted.
- The administrators' own accounts are trusted: a program running in an administrator's session without elevation can create a file that the installer accepts.
- The setup needs Windows PowerShell 5.1 in full language mode for SYSTEM. An application control policy that enforces the constrained language mode (WDAC, AppLocker) makes it fail.
- When MetricsHub is installed outside `C:\Program Files`, protect the installation directory yourself: the setup runs a script from it as SYSTEM.
