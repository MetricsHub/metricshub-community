# MetricsHub data protection (Windows).
#
# Run by the MSI as SYSTEM, after the program files are copied and before the service starts. It enforces
# security-windows-contract.md on C:\ProgramData\MetricsHub, which holds the configuration the agent runs as
# SYSTEM and, in security\, the KeyStore, the agent identity and the address of MetricsHub Central.
#
# It trusts SYSTEM, Administrators and the administrators of this computer. It refuses nothing a real installation
# holds, and deletes nothing:
# 1. The root is created protected, or put aside when it is a link or such an account does not own it. Then
#    SYSTEM and Administrators change the tree, Users read it at most, and only SYSTEM and Administrators open
#    security\.
# 2. A file another account owns, a link, a file with another hard link, moves to a quarantine folder that only
#    SYSTEM and Administrators open and that the agent never reads. The KeyStore is copied to a new file first:
#    the encrypted passwords keep working.
# 3. A folder another account owns is given to Administrators, and what an administrator's own account owns too.
# 4. The installation fails only when the root cannot be made safe, or when an entry the agent loads (config\,
#    otel\, security\) could be neither moved nor repaired.
#
# The MSI runs this file through Invoke-Expression, so that a Group Policy execution policy does not block it.
# When a policy (WDAC, AppLocker) constrains PowerShell, this file cannot run: the MSI command protects security\
# alone instead, and says so in the installation log.

$ErrorActionPreference = 'Stop'

$root = Join-Path $env:ProgramData 'MetricsHub'
$security = Join-Path $root 'security'
$keyStore = Join-Path $security 'metricshub-keystore.p12'

$sidType = [System.Security.Principal.SecurityIdentifier]
$system = 'S-1-5-18'
$administrators = 'S-1-5-32-544'
$users = 'S-1-5-32-545'
# CREATOR OWNER and OWNER RIGHTS stand for the owner, which is examined
$ownerSids = @('S-1-3-0', 'S-1-3-4')
# Read and execute: FILE_GENERIC_READ, FILE_GENERIC_EXECUTE, GENERIC_READ, GENERIC_EXECUTE
$readRights = 0x1200A9 -bor 0x80000000 -bor 0x20000000
# SYSTEM and Administrators only, nothing inherited from the parent
$protected = 'D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)'

# The groups Windows would put in the token of an account on this computer, nested and domain groups included:
# an administrator's own account owns what it creates without elevation, and is trusted as Administrators is.
# Without this type, only the direct members of Administrators are known
try {
	Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.Principal;

public static class MetricsHubAuthz {
	[DllImport("authz.dll", SetLastError = true)]
	static extern bool AuthzInitializeResourceManager(int flags, IntPtr callback, IntPtr compute, IntPtr free, string name, out IntPtr manager);

	[DllImport("authz.dll", SetLastError = true)]
	static extern bool AuthzInitializeContextFromSid(int flags, byte[] sid, IntPtr manager, IntPtr expiration, long identifier, IntPtr args, out IntPtr context);

	[DllImport("authz.dll", SetLastError = true)]
	static extern bool AuthzGetInformationFromContext(IntPtr context, int infoClass, int size, out int required, IntPtr buffer);

	[DllImport("authz.dll")]
	static extern bool AuthzFreeContext(IntPtr context);

	[DllImport("authz.dll")]
	static extern bool AuthzFreeResourceManager(IntPtr manager);

	// AUTHZ_RM_FLAG_NO_AUDIT = 1, AuthzContextInfoGroupsSids = 2, SE_GROUP_ENABLED = 4
	public static string[] Groups(string sid) {
		SecurityIdentifier account = new SecurityIdentifier(sid);
		byte[] binary = new byte[account.BinaryLength];
		account.GetBinaryForm(binary, 0);
		IntPtr manager;
		if (!AuthzInitializeResourceManager(1, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, null, out manager)) {
			throw new Win32Exception();
		}
		try {
			IntPtr context;
			if (!AuthzInitializeContextFromSid(0, binary, manager, IntPtr.Zero, 0, IntPtr.Zero, out context)) {
				throw new Win32Exception();
			}
			try {
				int size;
				AuthzGetInformationFromContext(context, 2, 0, out size, IntPtr.Zero);
				IntPtr buffer = Marshal.AllocHGlobal(size);
				try {
					if (!AuthzGetInformationFromContext(context, 2, size, out size, buffer)) {
						throw new Win32Exception();
					}
					// TOKEN_GROUPS: a count, then SID_AND_ATTRIBUTES entries (a pointer and a DWORD, pointer-aligned)
					List<string> groups = new List<string>();
					int count = Marshal.ReadInt32(buffer);
					for (int i = 0; i < count; i++) {
						IntPtr entry = IntPtr.Add(buffer, IntPtr.Size + i * IntPtr.Size * 2);
						if ((Marshal.ReadInt32(entry, IntPtr.Size) & 4) != 0) {
							groups.Add(new SecurityIdentifier(Marshal.ReadIntPtr(entry)).Value);
						}
					}
					return groups.ToArray();
				} finally {
					Marshal.FreeHGlobal(buffer);
				}
			} finally {
				AuthzFreeContext(context);
			}
		} finally {
			AuthzFreeResourceManager(manager);
		}
	}
}
'@
} catch {
	[Console]::Out.WriteLine('MetricsHub setup cannot ask Windows for the groups of an account: only the direct members of Administrators are trusted.')
}

# The direct members of Administrators, by SID: Windows cannot always compute the groups of an account (an
# Entra ID account, a domain that does not answer)
$trusted = @{ $system = $true; $administrators = $true }
try {
	$group = (New-Object $sidType $administrators).Translate([System.Security.Principal.NTAccount]).Value.Split('\')[1]
	foreach ($member in ([ADSI]"WinNT://./$group,group").Invoke('Members')) {
		$binary = $member.GetType().InvokeMember('objectSid', 'GetProperty', $null, $member, $null)
		$trusted[(New-Object $sidType ($binary, 0)).Value] = $true
	}
} catch {}

# The accounts whose groups Windows could not compute: the log says so, they may be administrators
$unknown = @{}

# Is this account SYSTEM, Administrators, or an administrator of this computer? An account Windows cannot
# resolve is not
function Test-Trusted($sid) {
	if (-not $trusted.ContainsKey($sid)) {
		$trusted[$sid] = $false
		try {
			$trusted[$sid] = [MetricsHubAuthz]::Groups($sid) -contains $administrators
		} catch {
			$unknown[$sid] = $true
		}
	}
	return $trusted[$sid]
}

function Get-Account($sid) {
	$name = $sid
	try {
		$name = (New-Object $sidType $sid).Translate([System.Security.Principal.NTAccount]).Value
	} catch {}
	if ($unknown.ContainsKey($sid)) {
		$name += ' (Windows could not compute the groups of this account)'
	}
	return $name
}

# The installation log is the only output. It reads [x] and {x} as fields, whatever the escaping, and keeps ASCII
# only: a name written as it is could show as the name of another file. Written to the process output directly:
# Write-Output in a function would become part of what that function returns
function Write-Log($line) {
	[Console]::Out.WriteLine($line -replace '[^\x20-\x7E]|[\[\]{}]', '#')
}

function Stop-Setup($line) {
	Write-Log $line
	Write-Log 'A # stands for a character this log cannot show.'
	exit 1
}

# What an entry is: 'ok'; 'personal', an administrator's own account owns it; 'access', an account that is not
# trusted may change it; 'owner', such an account owns it, or it cannot be examined; 'unsafe', a link, a file
# with another hard link, a name Windows opens as another name. With the reason, for the installation log
function Get-Verdict($item) {
	$path = $item.FullName
	# Windows opens such a name as the name without its dot or space: another entry would be examined
	if ($item.Name -match '[. ]$') {
		return 'unsafe', 'its name ends with a dot or a space'
	}
	if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
		return 'unsafe', 'it is a link'
	}
	try {
		$acl = Get-Acl -LiteralPath $path
		$owner = $acl.GetOwner($sidType).Value
		if (-not (Test-Trusted $owner)) {
			return 'owner', ('it is owned by ' + (Get-Account $owner))
		}
		if (-not $item.PSIsContainer) {
			$links = @(fsutil.exe hardlink list $path)
			if ($LASTEXITCODE -ne 0 -or $links.Count -ne 1) {
				return 'unsafe', 'it has another hard link, or its links cannot be listed'
			}
		}
		foreach ($rule in $acl.GetAccessRules($true, $true, $sidType)) {
			$sid = $rule.IdentityReference.Value
			if ($rule.AccessControlType -eq 'Allow' -and $ownerSids -notcontains $sid -and -not (Test-Trusted $sid) -and
				($rule.FileSystemRights.value__ -band -bnot $readRights) -ne 0) {
				return 'access', ('it can be changed by ' + (Get-Account $sid))
			}
		}
		if ($owner -ne $system -and $owner -ne $administrators) {
			return 'personal', ''
		}
	} catch {
		return 'owner', ('it cannot be examined: ' + $_.Exception.Message)
	}
	return 'ok', ''
}

# The access list only: the audit list of the folder is kept
function Set-Access($path, $sddl) {
	$access = New-Object System.Security.AccessControl.DirectorySecurity
	$access.SetSecurityDescriptorSddlForm($sddl, 'Access')
	[System.IO.Directory]::SetAccessControl($path, $access)
}

# /L: the entry itself, never the target of a link put there meanwhile. takeown: for an access list that denies
# SYSTEM everything
function Set-Owner($path) {
	icacls.exe $path /setowner ('*' + $administrators) /L /Q | Out-Null
	if ($LASTEXITCODE -ne 0) {
		takeown.exe /A /F $path | Out-Null
		if ($LASTEXITCODE -ne 0) {
			throw 'it cannot be given to Administrators'
		}
	}
}

# The entry keeps no access of its own: it inherits its folder's only
function Reset-Access($path) {
	icacls.exe $path /reset /L /Q | Out-Null
	if ($LASTEXITCODE -ne 0) {
		throw 'its access cannot be reset'
	}
}

# \\?\: Windows takes the name as it is, with its last dot or space, and a long path. A move never follows a
# link: it moves the link. It fails when the target exists, and is tried again when a program, an antivirus for
# instance, has the entry open for a moment
function Move-Entry($item, $target) {
	for ($try = 1; ; $try++) {
		try {
			if ($item.PSIsContainer) {
				[System.IO.Directory]::Move('\\?\' + $item.FullName, '\\?\' + $target)
			} else {
				[System.IO.File]::Move('\\?\' + $item.FullName, '\\?\' + $target)
			}
			return
		} catch {
			if ($try -ge 5) {
				throw
			}
			Start-Sleep -Seconds 1
		}
	}
}

# The quarantine folder of this run. Created once the root is protected, under a name no account could prepare:
# New-Item fails when the name exists. Only SYSTEM and Administrators open it, and the agent never reads it
$quarantine = $null
$moved = $false
# Where the last entry moved
$quarantined = $null

function Move-ToQuarantine($item, $reason) {
	if (-not $script:quarantine) {
		$name = 'quarantine-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
		New-Item -ItemType Directory -Path (Join-Path $root $name) | Out-Null
		Set-Access (Join-Path $root $name) $protected
		$script:quarantine = Join-Path $root $name
	}
	# Under the path it had below the root
	$target = Join-Path $script:quarantine $item.FullName.Substring($root.Length + 1)
	[System.IO.Directory]::CreateDirectory('\\?\' + (Split-Path -Parent $target)) | Out-Null
	Move-Entry $item $target
	$script:moved = $true
	$script:quarantined = $target
	Write-Log ('Moved ' + $item.FullName + ' to ' + $script:quarantine + ': ' + $reason + '.')
}

# Makes an entry safe. Returns $false when it went to the quarantine folder. $reset: in security\, where an
# entry keeps no access of its own
function Protect-Entry($item, $reset) {
	$path = $item.FullName
	$kind, $reason = Get-Verdict $item
	# A folder is repaired where it is: it cannot move while a file below it is open, the installation log of an
	# upgrade MetricsHub Central started for instance. A file is, when its owner is trusted
	if ($kind -eq 'access' -or ($kind -eq 'owner' -and $item.PSIsContainer)) {
		if ($kind -eq 'owner') {
			Set-Owner $path
		}
		Reset-Access $path
		Write-Log ('Repaired ' + $path + ': ' + $reason + '.')
		$item = Get-Item -LiteralPath $path -Force
		$kind, $reason = Get-Verdict $item
	}
	if ($kind -eq 'personal') {
		Set-Owner $path
		$kind = 'ok'
	}
	if ($kind -ne 'ok') {
		# The KeyStore holds the key of every encrypted password: it is copied to a new file, which no program has
		# open and no hard link reaches, before the original moves. Whoever owned the original could read that key.
		# When the copy fails, the original stays and the final check stops the installation; when the copy cannot
		# take its place, the original comes back. The setup never goes on without the KeyStore it found: it would
		# create another one, with another key
		if ($path -ne $keyStore -or $item.PSIsContainer -or ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
			Move-ToQuarantine $item $reason
			return $false
		}
		$copy = $path + '.' + [System.Guid]::NewGuid().ToString('N')
		[System.IO.File]::Copy($path, $copy)
		try {
			Move-ToQuarantine $item $reason
			try {
				[System.IO.File]::Move($copy, $path)
			} catch {
				$failure = $_.Exception.Message
				try {
					[System.IO.File]::Move('\\?\' + $script:quarantined, '\\?\' + $path)
				} catch {
					Stop-Setup ('MetricsHub setup stopped: the KeyStore is in ' + $script:quarantined + ' and cannot be put back. As an administrator, copy it to ' + $path + ', then run the setup again.')
				}
				throw ('its copy cannot take its place, it was put back: ' + $failure)
			}
		} finally {
			[System.IO.File]::Delete($copy)
		}
		Write-Log ('Copied the KeyStore to a new file, ' + $path + ': the encrypted passwords keep working. The account named above could read its master key and add API keys or users to it: change them.')
		return $false
	}
	if ($reset) {
		Reset-Access $path
	}
	return $true
}

# The entries come from the listing of their folder, with their real name and attributes, and a link is never
# walked through. An entry that cannot be made safe is logged, and the final check decides
function Protect-Tree($item, $reset) {
	try {
		if ((Protect-Entry $item $reset) -and $item.PSIsContainer) {
			foreach ($child in @(Get-ChildItem -LiteralPath $item.FullName -Force)) {
				Protect-Tree $child $reset
			}
		}
	} catch {
		Write-Log ('Cannot protect ' + $item.FullName + ': ' + $_.Exception.Message)
	}
}

# A quarantine folder of this run or of an earlier one: SYSTEM created it, its entries stay as they are
function Test-Quarantine($item) {
	return $item.PSIsContainer -and $item.Name -like 'quarantine-*' -and (Get-Verdict $item)[0] -eq 'ok'
}

# 1. The root. A link, or a folder an account that is not trusted owns, is the folder that account prepared before
# the installation: it is put aside as a whole, never taken over, because a program that has it open could give
# its access back. No installation creates such a root
$usersRead = '(A;OICI;0x1200a9;;;BU)'
$item = Get-Item -LiteralPath $root -Force -ErrorAction SilentlyContinue
if ($item) {
	$kind, $reason = Get-Verdict $item
	if ($kind -eq 'owner' -or $kind -eq 'unsafe') {
		$aside = $root + '.aside-' + [guid]::NewGuid().ToString('N')
		try {
			Move-Entry $item $aside
		} catch {
			Stop-Setup ('MetricsHub setup stopped: ' + $root + ' is not safe, ' + $reason + ', and it cannot be put aside: ' + $_.Exception.Message + ' As an administrator, rename or delete it, then run the setup again.')
		}
		Write-Log ('Moved ' + $root + ' to ' + $aside + ': ' + $reason + '.')
		$item = $null
	} else {
		# Users read the tree only when the root already lets them, as ProgramData does: read and execute
		# (0x1200a9), for the folder, its files and its folders. An administrator who gave them less, or who
		# denied an access to some account, which the new access list would not keep, closed the tree: it stays
		# closed
		$rules = @((Get-Acl -LiteralPath $root).GetAccessRules($true, $true, $sidType))
		$open = @($rules | Where-Object {
				$_.AccessControlType -eq 'Allow' -and @($users, 'S-1-5-11', 'S-1-1-0') -contains $_.IdentityReference.Value -and
				($_.FileSystemRights.value__ -band 0x1200A9) -eq 0x1200A9 -and
				[int]$_.InheritanceFlags -eq 3 -and [int]$_.PropagationFlags -eq 0
			})
		$denied = @($rules | Where-Object { $_.AccessControlType -eq 'Deny' })
		if ($open.Count -eq 0 -or $denied.Count -gt 0) {
			$usersRead = ''
		}
	}
}
if (-not $item) {
	# Created with its access, in one step: there is no moment when Users may create below it
	$access = New-Object System.Security.AccessControl.DirectorySecurity
	$access.SetSecurityDescriptorSddlForm($protected + $usersRead, 'Access')
	[System.IO.Directory]::CreateDirectory($root, $access) | Out-Null
}

# Protected: nothing is inherited from ProgramData any more, below as well. From here on, an account that is not
# trusted creates or renames nothing below the root but through an entry's own grants, which are repaired. The
# propagation of this access does not walk through links
Set-Access $root ($protected + $usersRead)

# The root may have appeared, or changed, meanwhile: CreateDirectory keeps a folder that exists
$kind, $reason = Get-Verdict (Get-Item -LiteralPath $root -Force)
if ($kind -eq 'personal') {
	Set-Owner $root
} elseif ($kind -ne 'ok') {
	Stop-Setup ('MetricsHub setup stopped: ' + $root + ' is not safe, ' + $reason + '. As an administrator, rename or delete it, then run the setup again.')
}

# 2. security\: for SYSTEM and Administrators only, and so are its entries
try {
	$item = Get-Item -LiteralPath $security -Force -ErrorAction SilentlyContinue
	if ($item) {
		$kind, $reason = Get-Verdict $item
		if ($kind -eq 'unsafe' -or -not $item.PSIsContainer) {
			Move-ToQuarantine $item $(if ($kind -eq 'ok') { 'it is not a folder' } else { $reason })
			$item = $null
		} elseif ($kind -eq 'owner' -or $kind -eq 'personal') {
			Set-Owner $security
			if ($kind -eq 'owner') {
				Write-Log ('Repaired ' + $security + ': ' + $reason + '.')
			}
		}
	}
	if (-not $item) {
		New-Item -ItemType Directory -Path $security | Out-Null
	}
	Set-Access $security $protected
	foreach ($child in @(Get-ChildItem -LiteralPath $security -Force)) {
		Protect-Tree $child $true
	}
} catch {
	Write-Log ('Cannot protect ' + $security + ': ' + $_.Exception.Message)
}

# 3. The rest of the tree
foreach ($child in @(Get-ChildItem -LiteralPath $root -Force)) {
	if ($child.FullName -ne $security -and -not (Test-Quarantine $child)) {
		Protect-Tree $child $false
	}
}

# 4. The final check, on the tree as it is now. What is left in a folder the agent loads fails the installation:
# the agent would run it as SYSTEM. What is left elsewhere is logged only
$left = New-Object System.Collections.Generic.List[string]
function Test-Left($item) {
	$kind, $reason = Get-Verdict $item
	if ($kind -ne 'ok' -and $kind -ne 'personal') {
		$left.Add($item.FullName)
		Write-Log ($item.FullName + ' is not safe: ' + $reason + '.')
		if ($kind -eq 'unsafe') {
			return
		}
	}
	if ($item.PSIsContainer) {
		try {
			foreach ($child in @(Get-ChildItem -LiteralPath $item.FullName -Force)) {
				if ($item.FullName -ne $root -or -not (Test-Quarantine $child)) {
					Test-Left $child
				}
			}
		} catch {
			$left.Add($item.FullName)
			Write-Log ($item.FullName + ' cannot be listed: ' + $_.Exception.Message)
		}
	}
}
Test-Left (Get-Item -LiteralPath $root -Force)

if ($moved) {
	Write-Log ('MetricsHub setup moved the entries above to ' + $quarantine + ': an account that is not an administrator of this computer, or that Windows could not confirm as one, created them or could replace them, and the agent, which runs as SYSTEM, no longer uses them. As an administrator, read them, copy the ones to keep to a new file in their folder, then delete the quarantine folder.')
}

$loaded = @('config', 'otel', 'security') | ForEach-Object { Join-Path $root $_ }
foreach ($path in $left) {
	foreach ($folder in $loaded) {
		if ($path -eq $folder -or $path.StartsWith($folder + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
			Stop-Setup 'MetricsHub setup stopped: the entries above are not safe and the agent would use them. A program probably has them open: close it, or restart the computer, then run the setup again.'
		}
	}
}
if ($moved -or $left.Count -gt 0) {
	Write-Log 'A # stands for a character this log cannot show.'
}
