# Replays the ten official KUMA Cases against the local jar (target\mealmind.jar) with local Ollama, one
# --eval-session process per Case, and saves Stage3\evidence\replay\<label>\case-NN.json. No KUMA key, no hosted
# Case or Judge, no trace export. Build the jar first (mvn clean package) and start Ollama.
# Usage: powershell -ExecutionPolicy Bypass -File kuma\replay-cases.ps1 -Label before
#        powershell -ExecutionPolicy Bypass -File kuma\replay-cases.ps1 -Label after
#        powershell -ExecutionPolicy Bypass -File kuma\replay-cases.ps1 -Label round2/before -IncludeRetests
#        powershell -ExecutionPolicy Bypass -File kuma\replay-cases.ps1 -Label retest-02 -IncludeRetests -Only 12
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^[a-z0-9-]+(/[a-z0-9-]+)?$')][string]$Label,
    # Also write kuma-comparison.md: each replayed answer next to the official KUMA run's answer.
    [switch]$CompareWithKuma,
    # Also replay the official retest Cases (case-11.json is retest 01).
    [switch]$IncludeRetests,
    # Only these Case numbers, for example 12 or 11,12 (retests also need -IncludeRetests).
    [ValidatePattern('^[0-9]{1,2}(,[0-9]{1,2})*$')][string]$Only
)
$ErrorActionPreference = 'Stop'
# Same model settings as the KUMA scripts, but Ollama is reached from the host, not from a container.
if (-not $env:OLLAMA_BASE_URL) { $env:OLLAMA_BASE_URL = 'http://localhost:11434' }
. (Join-Path $PSScriptRoot 'llm-defaults.ps1')
Write-Host "Model: $env:LLM_PROVIDER $env:LLM_MODEL at $env:OLLAMA_BASE_URL, $env:LLM_TIMEOUT_SECONDS s per call"
$helper = Join-Path $PSScriptRoot 'replay_cases.py'
$arguments = @('-I', $helper, '--label', $Label)
if ($CompareWithKuma) { $arguments += @('--compare-kuma', $Label) }
if ($IncludeRetests) { $arguments += '--include-retests' }
if ($Only) { $arguments += @('--only', $Only) }
python @arguments
exit $LASTEXITCODE
