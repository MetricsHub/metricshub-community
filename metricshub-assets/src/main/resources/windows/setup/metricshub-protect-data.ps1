# MetricsHub data protection (Windows).
#
# Run by the MSI as SYSTEM, after the program files are copied and before the service starts. It enforces
# security-windows-contract.md on C:\ProgramData\MetricsHub, which holds the configuration the agent runs as
# SYSTEM and, in security\, the KeyStore, the agent identity and the address of MetricsHub Central:
# - every file and folder below it is owned by SYSTEM or Administrators, is not a link and has no other hard
#   link, and gives other accounts at most what Windows gives Users in ProgramData;
# - then Users may only read it, and only SYSTEM and Administrators may open security\.
#
# It refuses, it never repairs: a file another account owns or may change fails the installation (exit code 1)
# with a message that the installation log keeps: each refused entry and the commands that fix it. Taking such a
# file over as SYSTEM could change another file through a hard link. The MSI runs this file through
# Invoke-Expression, so that a Group Policy execution policy does not block it.

$ErrorActionPreference = 'Stop'

$root = Join-Path $env:ProgramData 'MetricsHub'
$security = Join-Path $root 'security'
$sidType = (New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-18').GetType()
$system = 'S-1-5-18'
$administrators = 'S-1-5-32-544'
$users = 'S-1-5-32-545'
$creatorOwner = 'S-1-3-0'
# Read and execute: FILE_GENERIC_READ, FILE_GENERIC_EXECUTE, GENERIC_READ, GENERIC_EXECUTE
$readRights = 0x1200A9 -bor 0x80000000 -bor 0x20000000
# What ProgramData gives Users: read, and create files and folders (FILE_GENERIC_WRITE, GENERIC_WRITE)
$createRights = $readRights -bor 0x120116 -bor 0x40000000
$problems = New-Object System.Collections.Generic.List[string]

function Stop-Setup($message) {
	Write-Output $message
	exit 1
}

# Fails the installation when an entry was refused, with the commands that fix each one. Never one command for the
# whole tree: resetting the access of security\ or of the KeyStore would let Users read them until the next setup
function Assert-Safe {
	if ($problems.Count -gt 0) {
		Stop-Setup (@($problems) + 'As an administrator, run the commands above, then run the setup again.')
	}
}

# Records why an entry is refused and the commands that fix it. Returns $false for a link: the walk never goes
# through one
function Test-Entry($path) {
	$item = Get-Item -LiteralPath $path -Force
	if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
		$remove = 'del'
		if ($item.PSIsContainer) {
			$remove = 'rmdir'
		}
		$problems.Add($path + ' is a link: remove it.' + "`r`n" + '  ' + $remove + ' "' + $path + '"')
		return $false
	}
	if (-not $item.PSIsContainer -and @(fsutil.exe hardlink list $path).Count -gt 1) {
		$problems.Add($path + ' has another hard link: remove it.' + "`r`n" + '  del "' + $path + '"')
		return $true
	}
	$inSecurity = $path -eq $security -or $path.StartsWith($security + '\', [System.StringComparison]::OrdinalIgnoreCase)
	$reasons = @()
	$fixes = @()
	$acl = Get-Acl -LiteralPath $path
	$owner = $acl.GetOwner($sidType).Value
	if ($owner -ne $system -and $owner -ne $administrators) {
		$reasons += 'is owned by ' + $acl.Owner
		$fixes += 'takeown /F "' + $path + '" /A'
	}
	foreach ($rule in $acl.GetAccessRules($true, $true, $sidType)) {
		$sid = $rule.IdentityReference.Value
		if ($rule.AccessControlType -ne 'Allow' -or $sid -eq $system -or $sid -eq $administrators -or $sid -eq $creatorOwner) {
			continue
		}
		$allowed = $readRights
		if ($rule.IsInherited -and $sid -eq $users) {
			$allowed = $createRights
		}
		if (($rule.FileSystemRights.value__ -band -bnot $allowed) -ne 0) {
			$account = $sid
			try {
				$account = $rule.IdentityReference.Translate([System.Security.Principal.NTAccount]).Value
			} catch {}
			$reasons += 'gives access to ' + $account
			if ($inSecurity -and -not $rule.IsInherited) {
				$fixes += 'icacls "' + $path + '" /remove:g *' + $sid
			}
		}
	}
	if ($reasons.Count -gt 0) {
		if ($inSecurity) {
			# Never reset: until the setup protects security\, it inherits the read access of Users
			$full = 'F'
			if ($item.PSIsContainer) {
				$full = '(OI)(CI)F'
			}
			$fixes += 'icacls "' + $path + '" /inheritance:r /grant:r *' + $system + ':' + $full + ' *' + $administrators + ':' + $full
		} else {
			$fixes += 'icacls "' + $path + '" /reset'
		}
		$problems.Add($path + ' ' + ($reasons -join ', ') + '.' + "`r`n" + '  ' + ($fixes -join ("`r`n" + '  ')))
	}
	return $true
}

function Test-Tree($path) {
	if ((Test-Entry $path) -and (Get-Item -LiteralPath $path -Force).PSIsContainer) {
		foreach ($child in Get-ChildItem -LiteralPath $path -Force) {
			Test-Tree $child.FullName
		}
	}
}

function Set-Access($path, $sddl) {
	$access = New-Object System.Security.AccessControl.DirectorySecurity
	$access.SetSecurityDescriptorSddlForm($sddl)
	Set-Acl -LiteralPath $path -AclObject $access
}

# New-Item fails when the folder appeared meanwhile: the installation then fails, nothing is changed
if (Get-Item -LiteralPath $root -Force -ErrorAction SilentlyContinue) {
	Test-Tree $root
	Assert-Safe
} else {
	New-Item -ItemType Directory -Path $root | Out-Null
}

# Protected: nothing is inherited from ProgramData any more, Users may only read, below as well. From here on, other
# accounts may create nothing below the root but through an entry's own grants, which Test-Tree refuses. The
# propagation of this access does not walk through links
Set-Access $root 'D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)'

# A security\ another account created before the root was protected is checked here, before its access changes;
# once checked, no other account may replace it
if (-not (Get-Item -LiteralPath $security -Force -ErrorAction SilentlyContinue)) {
	New-Item -ItemType Directory -Path $security | Out-Null
}
Test-Entry $security | Out-Null
Assert-Safe
Set-Access $security 'D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)'

# The entries of security\ keep no access of their own: they inherit the folder's only
foreach ($entry in Get-ChildItem -LiteralPath $security -Force -Recurse) {
	icacls.exe $entry.FullName /reset /Q | Out-Null
	if ($LASTEXITCODE -ne 0) {
		Stop-Setup ('Cannot reset the access of ' + $entry.FullName + '.')
	}
}

# Entries created before the root was protected: none may be left
Test-Tree $root
Assert-Safe
