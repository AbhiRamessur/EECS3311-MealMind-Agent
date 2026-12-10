# Runs the official KUMA evaluation (hosted Case generation and Judge; uses credit).
# The KUMA key is read with a hidden prompt, passed to docker by name only, and removed afterwards.
# Usage: powershell -ExecutionPolicy Bypass -File kuma\run-eval.ps1
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'llm-defaults.ps1')
$demo = Join-Path $PSScriptRoot 'course-demo'
$results = Join-Path $demo 'results'
New-Item -ItemType Directory -Path $results -Force | Out-Null
if (-not $env:KUMA_MAX_STEPS) { $env:KUMA_MAX_STEPS = '3' }

$secure = Read-Host 'KUMA API key' -AsSecureString
try {
    $env:KUMA_API_KEY = [System.Net.NetworkCredential]::new('', $secure).Password
    Write-Host "Model: $env:LLM_PROVIDER $env:LLM_MODEL at $env:OLLAMA_BASE_URL; KUMA_MAX_STEPS $env:KUMA_MAX_STEPS"
    docker run --rm -e KUMA_API_KEY -e KUMA_MAX_STEPS @llmDockerArgs `
        --mount "type=bind,source=$results,target=/results" `
        java-agent-eval:course
    $code = $LASTEXITCODE
} finally {
    Remove-Item Env:KUMA_API_KEY -ErrorAction SilentlyContinue
    $secure.Dispose()
}
Write-Host "Results folder: $results"
exit $code
