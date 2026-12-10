# Builds MealMind, copies the jar into kuma/course-demo and builds the evaluation image.
# Usage (from the repository root): powershell -ExecutionPolicy Bypass -File kuma\build-agent.ps1
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$demo = Join-Path $PSScriptRoot 'course-demo'

Push-Location $repo
try {
    mvn -q clean package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed (exit code $LASTEXITCODE)" }
} finally { Pop-Location }

Copy-Item (Join-Path $repo 'target\mealmind.jar') (Join-Path $demo 'my-agent.jar') -Force
New-Item -ItemType Directory -Path (Join-Path $demo 'results') -Force | Out-Null

docker build -t java-agent-eval:course $demo
if ($LASTEXITCODE -ne 0) { throw "docker build failed (exit code $LASTEXITCODE)" }
Write-Host 'Built image java-agent-eval:course'
