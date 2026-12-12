# Drives the detached Windows upgrade runner (metricshub-upgrade-runner.ps1) end-to-end and
# asserts the outcome. The runner is launched through the same one-shot SYSTEM scheduled task and
# launch wrapper the agent's WindowsScheduledTaskRunnerLauncher creates, so task creation, wrapper
# quoting, SYSTEM permissions and detachment are covered too.
#
# Scenarios:
#   keystore   - after the baseline install, the KeyStore ACL is SYSTEM and Administrators only (by
#                SID) and metricshub-encrypt still encrypts a password
#   corrupted  - a corrupted staged MSI with the pristine hash: the runner must fail with exit 10
#                (hash re-check) and leave the installed service running
#   reinstall  - the built MSI is force-reinstalled over itself (-Mode reinstall, the same-version
#                hotfix path: REINSTALL=ALL REINSTALLMODE=vamus); asserts INSTALL_OK, the service
#                Running, a single registry product, the expected DisplayVersion and the KeyStore ACL
#                restored over the ACL of an MSI that granted Administrators only
#
# The baseline is the built MSI itself: released MSIs are not attached to GitHub releases, so a
# version-changing upgrade cannot be sourced; the reinstall path exercises the same runner steps
# (hash, signature, msiexec, service wait, marker).
#
# Usage: upgrade-test-windows.ps1 -IdPrefix windows-x64-msi -PackagePattern 'metricshub-community-*.msi'

param(
	[Parameter(Mandatory = $true)][string]$IdPrefix,
	[Parameter(Mandatory = $true)][string]$PackagePattern
)

$ErrorActionPreference = 'Stop'
$script:failures = 0
New-Item -ItemType Directory -Path results -Force | Out-Null

$runnerScript = 'metricshub-assets/src/main/resources/windows/upgrade-runner/metricshub-upgrade-runner.ps1'
$staging = Join-Path $env:ProgramData 'MetricsHub\upgrade'
$keyStore = Join-Path $env:ProgramData 'MetricsHub\security\metricshub-keystore.p12'

function Write-Result([string]$scenario, [string]$status, [string]$details) {
	[pscustomobject]@{
		scenario = $scenario
		os = 'Windows'
		packageType = 'msi'
		arch = 'x86_64'
		status = $status
		details = $details
	} | ConvertTo-Json -Depth 3 | Out-File -FilePath (Join-Path 'results' "$scenario.json") -Encoding utf8
	if ($status -ne 'passed') {
		$script:failures++
		Write-Host "FAILED ${scenario}: $details"
		foreach ($diag in @('runner.result', 'runner.log', 'msiexec.log')) {
			$path = Join-Path $staging $diag
			if (Test-Path $path) {
				Get-Content $path -Tail 60 | Out-File -FilePath (Join-Path 'results' "$scenario-$diag.log") -Encoding utf8
			}
		}
	} else {
		Write-Host "PASSED ${scenario}: $details"
	}
}

function Get-MsiProperty([string]$Path, [string]$Name) {
	$installer = New-Object -ComObject WindowsInstaller.Installer
	$database = $installer.GetType().InvokeMember('OpenDatabase', 'InvokeMethod', $null, $installer, @($Path, 0))
	$view = $database.GetType().InvokeMember('OpenView', 'InvokeMethod', $null, $database, @("SELECT Value FROM Property WHERE Property='$Name'"))
	$view.GetType().InvokeMember('Execute', 'InvokeMethod', $null, $view, $null) | Out-Null
	$record = $view.GetType().InvokeMember('Fetch', 'InvokeMethod', $null, $view, $null)
	if ($record) {
		return $record.GetType().InvokeMember('StringData', 'GetProperty', $null, $record, 1)
	}
	return $null
}

# The access the MSI sets (security-windows-contract.md): security\ protected, and the KeyStore giving SYSTEM and
# Administrators full control only, inherited from it, or copied when the agent rewrote the KeyStore. Compared by
# SID so the check holds whatever the system's language. Returns the problem, or $null.
function Get-KeyStoreAclProblem {
	& icacls $keyStore | Out-Host
	if (-not (Get-Acl -Path (Split-Path $keyStore)).AreAccessRulesProtected) {
		return 'the security directory still inherits from MetricsHub'
	}
	$rules = @((Get-Acl -Path $keyStore).Access | ForEach-Object {
			'{0} {1} {2}' -f $_.IdentityReference.Translate([System.Security.Principal.SecurityIdentifier]).Value,
				$_.AccessControlType, $_.FileSystemRights
		} | Sort-Object) -join '; '
	if ($rules -ne 'S-1-5-18 Allow FullControl; S-1-5-32-544 Allow FullControl') {
		return "the KeyStore is not SYSTEM and Administrators full control only: $rules"
	}
	return $null
}

function Get-MetricsHubProducts {
	@('HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*',
	  'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*') |
		ForEach-Object { Get-ItemProperty -Path $_ -ErrorAction SilentlyContinue } |
		Where-Object { $_.DisplayName -like 'MetricsHub*' }
}

# Launches the runner exactly as WindowsScheduledTaskRunnerLauncher does: a launch wrapper in the
# staging directory and a one-shot SYSTEM scheduled task pointing at it, so the test also covers
# task creation, wrapper quoting, SYSTEM permissions and the runner's own task cleanup.
# The verdict is read from the RESULT line of runner.log, not from the runner.result marker: the
# marker is consumed by the running agent (startup reconciliation clears stale markers), so
# reading the file races the agent — the log line is written in the same breath and is durable.
function Invoke-Runner([string]$package, [string]$sha256, [string]$serviceName, [string]$subject, [string]$mode, [int]$waitSeconds) {
	$runnerLog = Join-Path $staging 'runner.log'
	Remove-Item -Path (Join-Path $staging 'runner.result'), $runnerLog -Force -ErrorAction SilentlyContinue
	$stagedScript = Join-Path $staging 'metricshub-upgrade-runner.ps1'
	Copy-Item -Path $runnerScript -Destination $stagedScript -Force

	$powershell = 'powershell -NoProfile -ExecutionPolicy Bypass -File "' + $stagedScript + '"' +
		' -Package "' + $package + '" -Sha256 ' + $sha256 +
		' -Service "' + $serviceName + '" -Staging "' + $staging + '"' +
		' -SignatureSubjectContains "' + $subject + '" -Mode ' + $mode + ' -InstallTimeoutSeconds 900'
	$wrapper = Join-Path $staging 'metricshub-upgrade-launch.cmd'
	Set-Content -Path $wrapper -Value ("@echo off`r`n" + $powershell + "`r`n") -Encoding Ascii -NoNewline

	& schtasks /Create /TN 'MetricsHub Upgrade' /F /RU SYSTEM /RL HIGHEST /SC ONCE /ST 00:00 /TR "`"$wrapper`"" | Out-Null
	if ($LASTEXITCODE -ne 0) { return "SCHTASKS_CREATE_FAILED exit=$LASTEXITCODE" }
	& schtasks /Run /TN 'MetricsHub Upgrade' | Out-Null
	if ($LASTEXITCODE -ne 0) { return "SCHTASKS_RUN_FAILED exit=$LASTEXITCODE" }

	$deadline = (Get-Date).AddSeconds($waitSeconds)
	while ((Get-Date) -lt $deadline) {
		if ((Test-Path $runnerLog) -and (Select-String -Path $runnerLog -Pattern ' RESULT: ' -Quiet)) { break }
		Start-Sleep -Seconds 2
	}
	if (-not ((Test-Path $runnerLog) -and (Select-String -Path $runnerLog -Pattern ' RESULT: ' -Quiet))) {
		return 'NO_RESULT'
	}
	# The runner logs the verdict before deleting the one-shot task: wait for the cleanup so
	# consecutive scenarios never race the shared task name and the post-run /Query is reliable
	$cleanupDeadline = (Get-Date).AddSeconds(60)
	while ((Get-Date) -lt $cleanupDeadline) {
		schtasks /Query /TN 'MetricsHub Upgrade' 2>&1 | Out-Null
		if ($LASTEXITCODE -ne 0) { break }
		Start-Sleep -Seconds 2
	}
	$verdict = Select-String -Path $runnerLog -Pattern ' RESULT: (.+) \(exit \d+\)$' | Select-Object -Last 1
	if ($verdict) {
		return $verdict.Matches[0].Groups[1].Value
	}
	return 'NO_RESULT'
}

# --------------------------------------------------------------------------------------------
# Locate the built MSI
# --------------------------------------------------------------------------------------------
$package = Get-ChildItem -Path packages -Filter $PackagePattern -File | Select-Object -First 1
if (-not $package) {
	Write-Result "$IdPrefix-setup" 'failed' "package not found for pattern $PackagePattern"
	exit 1
}
Write-Host "Package under test: $($package.Name)"

# --------------------------------------------------------------------------------------------
# Ensure the MSI carries a valid Authenticode signature (self-sign when the CI build is unsigned)
# --------------------------------------------------------------------------------------------
$signature = Get-AuthenticodeSignature -FilePath $package.FullName
if ($signature.Status -ne 'Valid') {
	Write-Host 'The built MSI is unsigned: signing it with a trusted self-signed CI certificate'
	$cert = New-SelfSignedCertificate -Type CodeSigningCert -Subject 'CN=MetricsHub CI Signing' `
		-CertStoreLocation Cert:\LocalMachine\My
	$cerPath = Join-Path $env:RUNNER_TEMP 'metricshub-ci.cer'
	Export-Certificate -Cert $cert -FilePath $cerPath | Out-Null
	Import-Certificate -FilePath $cerPath -CertStoreLocation Cert:\LocalMachine\Root | Out-Null
	Import-Certificate -FilePath $cerPath -CertStoreLocation Cert:\LocalMachine\TrustedPublisher | Out-Null
	$signResult = Set-AuthenticodeSignature -FilePath $package.FullName -Certificate $cert
	if ($signResult.Status -ne 'Valid') {
		Write-Result "$IdPrefix-setup" 'failed' "cannot produce a validly signed MSI: $($signResult.Status)"
		exit 1
	}
}

# The hash and version are computed on the (possibly re-signed) file the runner will verify
$packageSha256 = (Get-FileHash -Path $package.FullName -Algorithm SHA256).Hash.ToLower()
$expectedVersion = Get-MsiProperty $package.FullName 'ProductVersion'
Write-Host "MSI ProductVersion: $expectedVersion, sha256: $packageSha256"

# --------------------------------------------------------------------------------------------
# Baseline: install the MSI and wait for the service
# --------------------------------------------------------------------------------------------
$baselineLog = Join-Path $env:RUNNER_TEMP 'baseline-install.log'
$process = Start-Process -FilePath msiexec.exe `
	-ArgumentList @('/i', "`"$($package.FullName)`"", '/qn', '/norestart', '/L*v', "`"$baselineLog`"") -Wait -PassThru
if ($process.ExitCode -ne 0) {
	Write-Result "$IdPrefix-setup" 'failed' "baseline msi install failed with exit code $($process.ExitCode)"
	exit 1
}

$service = Get-Service | Where-Object { $_.Name -like 'MetricsHub*' } | Select-Object -First 1
if (-not $service) {
	Write-Result "$IdPrefix-setup" 'failed' 'no MetricsHub service found after the baseline installation'
	exit 1
}
$serviceName = $service.Name
Write-Host "Service under test: $serviceName"
if ($service.Status -ne 'Running') {
	Start-Service -Name $serviceName -ErrorAction SilentlyContinue
}
$deadline = (Get-Date).AddSeconds(120)
while ((Get-Date) -lt $deadline -and (Get-Service -Name $serviceName).Status -ne 'Running') {
	Start-Sleep -Seconds 2
}
if ((Get-Service -Name $serviceName).Status -ne 'Running') {
	Write-Result "$IdPrefix-setup" 'failed' "the $serviceName service did not reach Running after the baseline installation"
	exit 1
}

# --------------------------------------------------------------------------------------------
# Scenario - the KeyStore restricted by the baseline install, still usable by an administrator
# --------------------------------------------------------------------------------------------
Write-Host '=== Scenario: KeyStore ACL after install'
$scenario = "$IdPrefix-keystore"
$aclProblem = Get-KeyStoreAclProblem
$encrypt = Join-Path @(Get-MetricsHubProducts)[0].InstallLocation 'metricshub-encrypt.exe'
$encrypted = & $encrypt 'ci-password'
if ($aclProblem) {
	Write-Result $scenario 'failed' $aclProblem
} elseif ([string]::IsNullOrWhiteSpace($encrypted)) {
	Write-Result $scenario 'failed' 'metricshub-encrypt printed no encrypted password with the restricted KeyStore'
} else {
	Write-Result $scenario 'passed' 'KeyStore restricted to SYSTEM and Administrators, metricshub-encrypt works'
}

New-Item -ItemType Directory -Path $staging -Force | Out-Null

# --------------------------------------------------------------------------------------------
# Scenario 1 - corrupted MSI: hash re-check fails, the installed service keeps running
# --------------------------------------------------------------------------------------------
Write-Host '=== Scenario: corrupted package'
$corrupted = Join-Path $staging 'corrupted.msi'
Copy-Item -Path $package.FullName -Destination $corrupted -Force
# Corrupt by appending: the MSI compound-document format contains zero-padded regions, so
# overwriting a fixed offset can be a no-op; appending always changes the hash
[System.IO.File]::AppendAllText($corrupted, 'CORRUPTED-BY-CI')

$result = Invoke-Runner $corrupted $packageSha256 $serviceName 'MetricsHub' 'reinstall' 120
$scenario = "$IdPrefix-corrupted"
if ($result -ne 'INSTALL_FAILED exit=10 step=verify') {
	Write-Result $scenario 'failed' "expected 'INSTALL_FAILED exit=10 step=verify', got '$result'"
} elseif ((Get-Service -Name $serviceName).Status -ne 'Running') {
	Write-Result $scenario 'failed' 'the service is no longer running after the corrupted-package attempt'
} else {
	Write-Result $scenario 'passed' 'runner refused the corrupted package and left the service running'
}

# --------------------------------------------------------------------------------------------
# Scenario 2 - same-version reinstall (hotfix path)
# --------------------------------------------------------------------------------------------
Write-Host '=== Scenario: same-version reinstall'
$stagedMsi = Join-Path $staging $package.Name
Copy-Item -Path $package.FullName -Destination $stagedMsi -Force
# The ACL an older MSI left (Administrators only): the reinstall must replace it. The KeyStore inherits its access
# from security\, so /inheritance:r alone would leave it none: Administrators is granted again. A KeyStore the agent
# rewrote has its own SYSTEM entry, which is removed
& icacls $keyStore /inheritance:r /grant:r *S-1-5-32-544:F | Out-Host
& icacls $keyStore /remove:g *S-1-5-18 | Out-Host
$olderAcl = Get-KeyStoreAclProblem

$result = Invoke-Runner $stagedMsi $packageSha256 $serviceName 'MetricsHub' 'reinstall' 600
$scenario = "$IdPrefix-reinstall"
$products = @(Get-MetricsHubProducts)
$aclProblem = Get-KeyStoreAclProblem
schtasks /Query /TN 'MetricsHub Upgrade' 2>&1 | Out-Null
$taskStillPresent = ($LASTEXITCODE -eq 0)
if ($olderAcl -ne 'the KeyStore is not SYSTEM and Administrators full control only: S-1-5-32-544 Allow FullControl') {
	Write-Result $scenario 'failed' "the KeyStore ACL of an older MSI (Administrators only) could not be set before the reinstall: $olderAcl"
} elseif ($result -ne 'INSTALL_OK') {
	Write-Result $scenario 'failed' "expected 'INSTALL_OK', got '$result'"
} elseif ((Get-Service -Name $serviceName).Status -ne 'Running') {
	Write-Result $scenario 'failed' 'the service is not running after the reinstall'
} elseif ($products.Count -ne 1) {
	Write-Result $scenario 'failed' "expected a single registry product, found $($products.Count)"
} elseif ($products[0].DisplayVersion -ne $expectedVersion) {
	Write-Result $scenario 'failed' "registry DisplayVersion is '$($products[0].DisplayVersion)', expected '$expectedVersion'"
} elseif ($taskStillPresent) {
	Write-Result $scenario 'failed' 'the runner did not delete its one-shot scheduled task'
} elseif ($aclProblem) {
	Write-Result $scenario 'failed' $aclProblem
} else {
	Write-Result $scenario 'passed' "runner reinstalled $expectedVersion, single registry product, service running"
}

if ($script:failures -gt 0) {
	exit 1
}
exit 0
