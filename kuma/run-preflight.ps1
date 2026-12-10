# Runs the local KUMA preflight (no KUMA key, no hosted Case or Judge) against the built image.
# Set PREFLIGHT_INPUTS to a JSON array of 1-10 requests first, or the default multi-step check below is used.
# Usage: powershell -ExecutionPolicy Bypass -File kuma\run-preflight.ps1
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'llm-defaults.ps1')
$demo = Join-Path $PSScriptRoot 'course-demo'
$results = Join-Path $demo 'results'
New-Item -ItemType Directory -Path $results -Force | Out-Null

if (-not $env:PREFLIGHT_INPUTS) {
    $env:PREFLIGHT_INPUTS = '["What is in my pantry?", "I''m allergic to shellfish", "Recommend something for dinner", "Put the first recommendation on Monday dinner", "undo that"]'
}
Write-Host "Model: $env:LLM_PROVIDER $env:LLM_MODEL at $env:OLLAMA_BASE_URL, $env:LLM_TIMEOUT_SECONDS s per call"
docker run --rm -e PREFLIGHT_INPUTS @llmDockerArgs `
    --mount "type=bind,source=$results,target=/results" `
    java-agent-eval:course python preflight.py
exit $LASTEXITCODE
