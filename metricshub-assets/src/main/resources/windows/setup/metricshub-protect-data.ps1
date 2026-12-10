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
# with a message that the installation log keeps. Taking such a file over as SYSTEM could change another file
# through a hard link. The MSI runs this file through Invoke-Expression, so that a Group Policy execution
# policy does not block it.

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
$repair = 'As an administrator, run takeown /F "' + $root + '" /R /A /D Y and icacls "' + $root + '" /reset /T /Q, then run the setup again.'

function Stop-Setup($message) {
	Write-Output $message
	exit 1
}

function Test-Entry($path) {
	$item = Get-Item -LiteralPath $path -Force
	if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
		Stop-Setup ($path + ' is a link: remove it, then run the setup again.')
	}
	if (-not $item.PSIsContainer -and @(fsutil.exe hardlink list $path).Count -gt 1) {
		Stop-Setup ($path + ' has another hard link: remove it, then run the setup again.')
	}
	$acl = Get-Acl -LiteralPath $path
	$owner = $acl.GetOwner($sidType).Value
	if ($owner -ne $system -and $owner -ne $administrators) {
		Stop-Setup ($path + ' is owned by ' + $acl.Owner + '. ' + $repair)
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
			Stop-Setup ($path + ' gives access to ' + $account + '. ' + $repair)
		}
	}
}

# The links are refused before the recursion reaches them: it never walks through a link
function Test-Tree($path) {
	Test-Entry $path
	if ((Get-Item -LiteralPath $path -Force).PSIsContainer) {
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
Test-Entry $security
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
