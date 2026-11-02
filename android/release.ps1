param(
    [ValidateSet('Release', 'Preview', 'All')][string]$Variant = 'Release',
    # Standard = full build (optional BYOK cloud coach); Cn = domestic-store pure-tool build.
    [ValidateSet('Standard', 'Cn')][string]$Flavor = 'Standard',
    [string]$SigningFile = "$env:USERPROFILE/.android/chess-review-release/signing.json",
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
if (!(Test-Path -LiteralPath $SigningFile -PathType Leaf)) { throw 'Local signing configuration is missing.' }
$signing = Get-Content -LiteralPath $SigningFile -Raw | ConvertFrom-Json
if (!(Test-Path -LiteralPath $signing.storeFile -PathType Leaf)) { throw 'Release keystore is missing.' }
$names = @('RELEASE_STORE_FILE', 'RELEASE_STORE_PASSWORD', 'RELEASE_KEY_ALIAS', 'RELEASE_KEY_PASSWORD')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
try {
    $env:RELEASE_STORE_FILE = $signing.storeFile
    $env:RELEASE_STORE_PASSWORD = $signing.storePassword
    $env:RELEASE_KEY_ALIAS = $signing.keyAlias
    $env:RELEASE_KEY_PASSWORD = $signing.keyPassword
    Push-Location $PSScriptRoot
    try {
        $tasks = if ($Variant -eq 'All') { @('Release', 'Preview') } else { @($Variant) } |
            ForEach-Object { ':app:assemble' + $Flavor + $_ }
        $buildArgs = @("${PSScriptRoot}/gradlew.bat") + $tasks + @('--console=plain')
        if ($Offline) { $buildArgs += '--offline' }
        & $buildArgs[0] $buildArgs[1..($buildArgs.Length - 1)]
        if ($LASTEXITCODE -ne 0) { throw "Build failed with exit code $LASTEXITCODE" }
    } finally { Pop-Location }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    $signing = $null
}
