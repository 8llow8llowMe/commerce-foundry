# Compatibility command for the Codex Cloud picker in a Windows pseudoconsole.
# This wrapper inherits the caller's environment and creates no console window.
param([ValidateRange(1,60)][int]$WaitSeconds = 12)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path "$PSScriptRoot\..\..\..\..").Path
Push-Location -LiteralPath $repo
try {
    & python -B -X utf8 scripts/codex_cloud_console.py list --timeout $WaitSeconds
    exit $LASTEXITCODE
} finally { Pop-Location }
