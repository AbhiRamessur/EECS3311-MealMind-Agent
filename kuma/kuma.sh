#!/usr/bin/env bash
# Bash equivalent of build-agent.ps1, run-preflight.ps1 and run-eval.ps1.
# Usage (from anywhere): kuma/kuma.sh build | preflight | eval
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(dirname "$here")"
demo="$here/course-demo"
results="$demo/results"

# Model settings for MealMind in the container; each can be overridden from the terminal. No keys here.
export LLM_PROVIDER="${LLM_PROVIDER:-ollama}"
export LLM_MODEL="${LLM_MODEL:-llama3}"
export OLLAMA_BASE_URL="${OLLAMA_BASE_URL:-http://host.docker.internal:11434}"
export LLM_TIMEOUT_SECONDS="${LLM_TIMEOUT_SECONDS:-60}"
llm_args=(--add-host host.docker.internal:host-gateway
          -e LLM_PROVIDER -e LLM_MODEL -e OLLAMA_BASE_URL -e LLM_TIMEOUT_SECONDS)

case "${1:-}" in
  build)
    (cd "$repo" && mvn -q clean package -DskipTests)
    cp "$repo/target/mealmind.jar" "$demo/my-agent.jar"
    mkdir -p "$results"
    docker build -t java-agent-eval:course "$demo"
    ;;
  preflight)
    mkdir -p "$results"
    default_inputs='["What is in my pantry?", "I'"'"'m allergic to shellfish", "Recommend something for dinner", "Put the first recommendation on Monday dinner", "undo that"]'
    export PREFLIGHT_INPUTS="${PREFLIGHT_INPUTS:-$default_inputs}"
    docker run --rm -e PREFLIGHT_INPUTS "${llm_args[@]}" \
      --mount "type=bind,source=$results,target=/results" \
      java-agent-eval:course python preflight.py
    ;;
  eval)
    mkdir -p "$results"
    export KUMA_MAX_STEPS="${KUMA_MAX_STEPS:-3}"
    read -rsp 'KUMA API key: ' KUMA_API_KEY; echo
    export KUMA_API_KEY
    trap 'unset KUMA_API_KEY' EXIT
    docker run --rm -e KUMA_API_KEY -e KUMA_MAX_STEPS "${llm_args[@]}" \
      --mount "type=bind,source=$results,target=/results" \
      java-agent-eval:course
    echo "Results folder: $results"
    ;;
  *) echo "usage: $0 build | preflight | eval" >&2; exit 2 ;;
esac
