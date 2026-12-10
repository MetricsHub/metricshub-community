# MetricsHub data protection (Windows).
#
# Run by the MSI as SYSTEM, after the program files are copied and before the service starts. It enforces
# security-windows-contract.md on C:\ProgramData\MetricsHub, which holds the configuration the agent runs as
# SYSTEM and, in security\, the KeyStore, the agent identity and the address of MetricsHub Central.
#
# 1. It checks every file and folder: none is a link, has another hard link, or is owned or may be changed by an
#    account that is not an administrator of this computer. Otherwise it fails the installation (exit code 1) and
#    lists the refused entries in the installation log.
# 2. It gives the tree its access: SYSTEM and Administrators change it, Users read it at most, and only SYSTEM and
#    Administrators open security\. It gives to Administrators what an administrator's own account owned.
#
# It never takes over what another account created: through a hard link that would change another file, and a
# program that already has the file open could still write to it. An administrator removes these entries.
# The MSI runs this file through Invoke-Expression, so that a Group Policy execution policy does not block it.

$ErrorActionPreference = 'Stop'

$root = Join-Path $env:ProgramData 'MetricsHub'
$security = Join-Path $root 'security'
$sidType = [System.Security.Principal.SecurityIdentifier]
$system = 'S-1-5-18'
$administrators = 'S-1-5-32-544'
$users = 'S-1-5-32-545'
# CREATOR OWNER and OWNER RIGHTS stand for the owner, which is checked
$ownerSids = @('S-1-3-0', 'S-1-3-4')
# Read and execute: FILE_GENERIC_READ, FILE_GENERIC_EXECUTE, GENERIC_READ, GENERIC_EXECUTE
$readRights = 0x1200A9 -bor 0x80000000 -bor 0x20000000
# What ProgramData gives Users: read, and create files and folders (FILE_GENERIC_WRITE, GENERIC_WRITE)
$createRights = $readRights -bor 0x120116 -bor 0x40000000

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
	Write-Output 'MetricsHub setup cannot ask Windows for the groups of an account: only the direct members of Administrators are trusted.'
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
# only: a name written as it is could show as the name of another file
function Write-Log($line) {
	Write-Output ($line -replace '[^\x20-\x7E]|[\[\]{}]', '#')
}

function Stop-Setup($lines) {
	foreach ($line in $lines) {
		Write-Log $line
	}
	exit 1
}

$problems = New-Object System.Collections.Generic.List[string]
# Entries an administrator's own account owns: given to Administrators once the tree is checked
$personal = New-Object System.Collections.Generic.List[string]
# Once the root is protected, nothing gives Users the right to create any more
$strict = $false

# Fails the installation when an entry was refused. It names no command: a command built from a name another
# account chose is not safe to paste, and taking these entries over is not safe either
function Assert-Safe {
	if ($problems.Count -gt 0) {
		Stop-Setup (@($problems) + @(
			'MetricsHub setup refused the entries above: an account that is not an administrator of this computer, or that Windows could not confirm as one, created them or can change them, and the agent, which runs as SYSTEM, would use them.',
			'As an administrator, delete each of them. To keep a file, copy it to a new file, check the copy, delete the original, then rename the copy. To keep a folder, create a new folder, copy its files into it, delete the original, then rename the new one. Do not take ownership of the original: a program that has it open could still change it. Then run the setup again.',
			'A # stands for a character this log cannot show.'
		))
	}
}

# Records why an entry is refused. Returns $false when the walk must not go below it
function Test-Entry($item) {
	$path = $item.FullName
	# Windows opens such a name as the name without its dot or space: another entry would be examined
	if ($item.Name -match '[. ]$') {
		$problems.Add($path + ' has a name that ends with a dot or a space.')
		return $false
	}
	if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
		$problems.Add($path + ' is a link.')
		return $false
	}
	try {
		if (-not $item.PSIsContainer) {
			$links = @(fsutil.exe hardlink list $path)
			if ($LASTEXITCODE -ne 0 -or $links.Count -ne 1) {
				$problems.Add($path + ' has another hard link, or its links cannot be listed.')
				return $false
			}
		}
		$acl = Get-Acl -LiteralPath $path
		$owner = $acl.GetOwner($sidType).Value
		if (-not (Test-Trusted $owner)) {
			$problems.Add($path + ' is owned by ' + (Get-Account $owner) + '.')
		} elseif ($owner -ne $system -and $owner -ne $administrators) {
			$personal.Add($path)
		}
		foreach ($rule in $acl.GetAccessRules($true, $true, $sidType)) {
			$sid = $rule.IdentityReference.Value
			if ($rule.AccessControlType -ne 'Allow' -or $ownerSids -contains $sid -or (Test-Trusted $sid)) {
				continue
			}
			$allowed = $readRights
			# On a folder only: what Users create there is theirs, and refused. On a file, it is the right to write it
			if (-not $strict -and $item.PSIsContainer -and $rule.IsInherited -and $sid -eq $users) {
				$allowed = $createRights
			}
			$problem = $path + ' can be changed by ' + (Get-Account $sid) + '.'
			if (($rule.FileSystemRights.value__ -band -bnot $allowed) -ne 0 -and -not $problems.Contains($problem)) {
				$problems.Add($problem)
			}
		}
	} catch {
		$problems.Add($path + ' cannot be examined: ' + $_.Exception.Message)
		return $false
	}
	return $true
}

# The entries come from the listing of their folder, with their real name and attributes, and a link is never
# walked through
function Test-Tree($item) {
	if ((Test-Entry $item) -and $item.PSIsContainer) {
		foreach ($child in Get-ChildItem -LiteralPath $item.FullName -Force) {
			Test-Tree $child
		}
	}
}

# The access list only: the audit list of the folder is kept
function Set-Access($path, $sddl) {
	$access = New-Object System.Security.AccessControl.DirectorySecurity
	$access.SetSecurityDescriptorSddlForm($sddl, 'Access')
	[System.IO.Directory]::SetAccessControl($path, $access)
}

# Users read the tree only when the root already lets them, as ProgramData does: read and execute (0x1200a9), for
# the folder, its files and its folders. An administrator who gave them less, or who denied an access to some
# account, which the new access list would not keep, closed the tree: it stays closed
$usersRead = '(A;OICI;0x1200a9;;;BU)'
if (Get-Item -LiteralPath $root -Force -ErrorAction SilentlyContinue) {
	Test-Tree (Get-Item -LiteralPath $root -Force)
	Assert-Safe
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
} else {
	# New-Item fails when the folder appeared meanwhile: the installation then fails, nothing is changed
	New-Item -ItemType Directory -Path $root | Out-Null
}

# Protected: nothing is inherited from ProgramData any more, below as well. From here on, other accounts may
# create nothing below the root but through an entry's own grants, which Test-Tree refuses. The propagation of
# this access does not walk through links
Set-Access $root ('D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)' + $usersRead)
$strict = $true

# Until then Users could write the attributes of the root, so turn it, when empty, into a link: security\ would
# be outside the tree
Test-Entry (Get-Item -LiteralPath $root -Force) | Out-Null
Assert-Safe

# A security\ another account created before the root was protected is checked here, before its access changes;
# once checked, no other account may replace it
if (-not (Get-Item -LiteralPath $security -Force -ErrorAction SilentlyContinue)) {
	New-Item -ItemType Directory -Path $security | Out-Null
}
Test-Entry (Get-Item -LiteralPath $security -Force) | Out-Null
Assert-Safe
Set-Access $security 'D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)'

# The entries of security\ keep no access of their own: they inherit the folder's only. They are checked first:
# none is a link, so that the reset below changes nothing outside security\
Test-Tree (Get-Item -LiteralPath $security -Force)
Assert-Safe
foreach ($entry in Get-ChildItem -LiteralPath $security -Force -Recurse) {
	icacls.exe $entry.FullName /reset /Q | Out-Null
	if ($LASTEXITCODE -ne 0) {
		Stop-Setup ('Cannot reset the access of ' + $entry.FullName + '.')
	}
}

# Entries created before the root was protected: none may be left
$personal.Clear()
Test-Tree (Get-Item -LiteralPath $root -Force)
Assert-Safe

# What an administrator's own account owns goes to Administrators: its owner could change its access without
# elevation. Each entry was just checked: it is no link, and no other account may replace it
foreach ($path in $personal) {
	icacls.exe $path /setowner ('*' + $administrators) /Q | Out-Null
	if ($LASTEXITCODE -ne 0) {
		Stop-Setup ('Cannot give ' + $path + ' to Administrators.')
	}
}
