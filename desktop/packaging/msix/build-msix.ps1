[CmdletBinding()]
param(
    [string]$IdentityName = "byGo.TrustDrop",
    [string]$Publisher = "CN=926E93BC-6B99-468F-B58A-3D63A16B86A1",
    [string]$PublisherDisplayName = "byGo",
    [string]$Version = "1.0.0.0",
    [switch]$SkipGradleBuild,
    [switch]$SignForLocalTest,
    [string]$CertPfxPath = "",
    [string]$CertPassword = ""
)

$ErrorActionPreference = "Stop"

# Validate 4-part MSIX version (Microsoft Store requires revision = 0)
if ($Version -notmatch '^\d+\.\d+\.\d+\.\d+$') {
    throw "Invalid MSIX Version '$Version'. Expected 4-part numeric format, e.g. '1.0.0.0'."
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..")).Path
$AppDistDir = Join-Path $RepoRoot "desktop\build\compose\binaries\main\app\TrustDrop"
$StageDir = Join-Path $RepoRoot "desktop\build\msix-stage"
$OutDir = Join-Path $RepoRoot "desktop\build\msix"
$AssetsSrc = Join-Path $PSScriptRoot "Assets"
$ManifestTemplate = Join-Path $PSScriptRoot "AppxManifest.xml.template"
$PriConfig = Join-Path $PSScriptRoot "priconfig.xml"

# Ensure Partner Center warning when using placeholder publisher
$IsPlaceholderPublisher = ($Publisher -eq "CN=00000000-0000-0000-0000-000000000000")
if ($IsPlaceholderPublisher) {
    Write-Warning "Using placeholder Publisher '$Publisher'. For Microsoft Store upload, pass exact -IdentityName, -Publisher, and -PublisherDisplayName from Partner Center -> Product identity."
}

# Locate Windows 10/11 SDK x64 tools
$SdkRoot = "${env:ProgramFiles(x86)}\Windows Kits\10\bin"
$SdkToolDir = Get-ChildItem -Path $SdkRoot -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' -and (Test-Path (Join-Path $_.FullName "x64\makeappx.exe")) } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1 |
    ForEach-Object { Join-Path $_.FullName "x64" }

if (-not $SdkToolDir) {
    throw "Could not find Windows SDK x64 tools (makeappx.exe) under '$SdkRoot'. Install the Windows 10/11 SDK."
}

$MakeAppx = Join-Path $SdkToolDir "makeappx.exe"
$MakePri = Join-Path $SdkToolDir "makepri.exe"
$SignTool = Join-Path $SdkToolDir "signtool.exe"
Write-Host "Using Windows SDK tools: $SdkToolDir"

# 1. Build Compose Multiplatform Windows distributable
if (-not $SkipGradleBuild) {
    if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
        $jdkCandidate = Get-ChildItem -Path "$env:USERPROFILE\.gradle\jdks", "$env:USERPROFILE\.jdks", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Java" -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match "17" -and (Test-Path (Join-Path $_.FullName "bin\java.exe")) } |
            Select-Object -First 1
        if ($jdkCandidate) {
            $env:JAVA_HOME = $jdkCandidate.FullName
            $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
            Write-Host "Auto-detected JDK 17: $env:JAVA_HOME"
        }
    }

    Push-Location $RepoRoot
    try {
        & .\gradlew.bat :desktop:createDistributable --no-daemon
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle :desktop:createDistributable failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
}

# 2. Verify distributable contents
if (-not (Test-Path (Join-Path $AppDistDir "TrustDrop.exe"))) {
    throw "TrustDrop.exe missing at '$AppDistDir'. Run without -SkipGradleBuild."
}
$WebRtcNative = Get-ChildItem -Path $AppDistDir -Recurse -Filter "*webrtc-java*windows*.jar" -ErrorAction SilentlyContinue
if (-not $WebRtcNative) {
    throw "Windows native webrtc-java classifier JAR missing from '$AppDistDir'."
}

# 3. Verify Assets exist
if (-not (Test-Path $AssetsSrc) -or (Get-ChildItem $AssetsSrc -Filter "*.png").Count -eq 0) {
    throw "MSIX Assets missing in '$AssetsSrc'. Run 'python desktop\packaging\msix\generate-assets.py' first."
}

# 4. Stage MSIX layout
if (Test-Path $StageDir) { Remove-Item -Recurse -Force $StageDir }
if (-not (Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }
New-Item -ItemType Directory -Path $StageDir | Out-Null

Write-Host "Staging app files into $StageDir ..."
Copy-Item -Path (Join-Path $AppDistDir "*") -Destination $StageDir -Recurse -Force
Copy-Item -Path $AssetsSrc -Destination (Join-Path $StageDir "Assets") -Recurse -Force

# 5. Render AppxManifest.xml (XML-escape attribute values)
function Escape-Xml([string]$Value) {
    return [System.Security.SecurityElement]::Escape($Value)
}

$ManifestXml = Get-Content -Path $ManifestTemplate -Raw -Encoding UTF8
$ManifestXml = $ManifestXml.Replace("__IDENTITY_NAME__", (Escape-Xml $IdentityName))
$ManifestXml = $ManifestXml.Replace("__PUBLISHER__", (Escape-Xml $Publisher))
$ManifestXml = $ManifestXml.Replace("__PUBLISHER_DISPLAY_NAME__", (Escape-Xml $PublisherDisplayName))
$ManifestXml = $ManifestXml.Replace("__VERSION__", (Escape-Xml $Version))
$ManifestOut = Join-Path $StageDir "AppxManifest.xml"
[System.IO.File]::WriteAllText($ManifestOut, $ManifestXml, (New-Object System.Text.UTF8Encoding($false)))

# 6. Build resources.pri for MRT scaled & unplated taskbar icons
#    Index from an Assets-only temp root so URIs are Files/Assets/<name>.png (NOT Files/<name>.png
#    and without accidentally indexing JARs under app\).
$PriRoot = Join-Path $RepoRoot "desktop\build\msix-pri-root"
if (Test-Path $PriRoot) { Remove-Item -Recurse -Force $PriRoot }
New-Item -ItemType Directory -Path $PriRoot | Out-Null
Copy-Item -Path $AssetsSrc -Destination (Join-Path $PriRoot "Assets") -Recurse -Force

$PriOut = Join-Path $StageDir "resources.pri"
Write-Host "Generating resources.pri ..."
& $MakePri new /pr "$PriRoot" /cf "$PriConfig" /mn "$ManifestOut" /of "$PriOut" /o
if ($LASTEXITCODE -ne 0) {
    throw "makepri.exe failed with exit code $LASTEXITCODE"
}
Remove-Item -Recurse -Force $PriRoot

# 7. Pack MSIX (unsigned — upload this directly to Microsoft Partner Center; Microsoft signs it automatically)
$MsixOut = Join-Path $OutDir "TrustDrop-$Version-x64.msix"
if (Test-Path $MsixOut) { Remove-Item -Force $MsixOut }
Write-Host "Packaging $MsixOut ..."
& $MakeAppx pack /o /d "$StageDir" /p "$MsixOut"
if ($LASTEXITCODE -ne 0) {
    throw "makeappx.exe failed with exit code $LASTEXITCODE"
}

# 8. Optional signing (for local sideload testing or custom distribution)
if ($CertPfxPath -and (Test-Path $CertPfxPath)) {
    $SignedOut = Join-Path $OutDir "TrustDrop-$Version-x64-signed.msix"
    Copy-Item -Path $MsixOut -Destination $SignedOut -Force
    $signArgs = @("sign", "/fd", "SHA256", "/f", $CertPfxPath)
    if ($CertPassword) { $signArgs += @("/p", $CertPassword) }
    $signArgs += @("/tr", "http://timestamp.digicert.com", "/td", "SHA256", $SignedOut)
    & $SignTool @signArgs
    if ($LASTEXITCODE -ne 0) { throw "signtool.exe failed with exit code $LASTEXITCODE" }
    Write-Host "Signed MSIX written to: $SignedOut"
} elseif ($SignForLocalTest) {
    $SideloadOut = Join-Path $OutDir "TrustDrop-$Version-x64-sideload.msix"
    $CerOut = Join-Path $OutDir "TrustDrop-LocalTest.cer"
    Copy-Item -Path $MsixOut -Destination $SideloadOut -Force

    $cert = Get-ChildItem Cert:\CurrentUser\My |
        Where-Object { $_.Subject -eq $Publisher -and $_.HasPrivateKey -and $_.NotAfter -gt (Get-Date).AddDays(7) } |
        Select-Object -First 1

    if (-not $cert) {
        Write-Host "Creating self-signed test certificate for $Publisher ..."
        $cert = New-SelfSignedCertificate `
            -Type Custom `
            -Subject $Publisher `
            -KeyUsage DigitalSignature `
            -FriendlyName "TrustDrop Local MSIX Test" `
            -CertStoreLocation "Cert:\CurrentUser\My" `
            -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")
    }

    Export-Certificate -Cert $cert -FilePath $CerOut -Force | Out-Null
    & $SignTool sign /fd SHA256 /sha1 $cert.Thumbprint $SideloadOut
    if ($LASTEXITCODE -ne 0) { throw "signtool.exe failed with exit code $LASTEXITCODE" }

    Write-Host "Local test sideload MSIX: $SideloadOut"
    Write-Host "Trust the cert once (Admin PowerShell) before installing locally:"
    Write-Host "  Import-Certificate -FilePath `"$CerOut`" -CertStoreLocation Cert:\LocalMachine\TrustedPeople"
}

$SizeMB = [Math]::Round((Get-Item $MsixOut).Length / 1MB, 1)
Write-Host ""
Write-Host "SUCCESS: Store-ready MSIX created at:"
Write-Host "  $MsixOut ($SizeMB MB)"
