# Shared by the KUMA scripts: the model settings MealMind uses inside the container.
# Each value can be overridden by setting the variable in the terminal first. No keys here.
$defaults = [ordered]@{
    LLM_PROVIDER        = 'ollama'
    LLM_MODEL           = 'llama3'
    OLLAMA_BASE_URL     = 'http://host.docker.internal:11434'
    LLM_TIMEOUT_SECONDS = '60'
}
foreach ($name in $defaults.Keys) {
    if (-not [Environment]::GetEnvironmentVariable($name, 'Process')) {
        [Environment]::SetEnvironmentVariable($name, $defaults[$name], 'Process')
    }
}
# Arguments for docker run: pass each variable by name only, so values never appear in the command line.
$llmDockerArgs = @('--add-host', 'host.docker.internal:host-gateway')
foreach ($name in $defaults.Keys) { $llmDockerArgs += @('-e', $name) }
