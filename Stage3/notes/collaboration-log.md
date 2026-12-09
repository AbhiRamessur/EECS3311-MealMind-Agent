# Stage 3 - Claude Code collaboration log

Append-only log of how Claude Code was used in Stage 3. The course instructions name Codex; my instructor allowed Claude Code to be used instead.

Rules for this log:

- New entries are added at the end; earlier entries are never edited (a correction is a new entry that names the one it corrects).
- Each entry has the date, the prompt (or a faithful excerpt), a summary of the response, what I accepted or changed, and how I verified it.
- No keys, tokens, OTLP header values or `.env` content are ever copied here.

Representative entries are summarised in Section 2 of `Stage3/stage3-report.md`.

---

## Entry 1 - 2026-12-08 - Read-only investigation for Stage 3

**Group:** reading the repository.

**Prompt (excerpt):** "Read-only investigation for Stage 3. Do NOT change any file. NEVER read, print or echo any .env file, API key or the KUMA_API_KEY value, and do not read the .venv folder." The prompt named the KUMA Java template files to read (`course-demo/READ-ME-FIRST.txt`, `requirement.md`, `Dockerfile`, `.dockerignore`, `java_session.py`, `evaluate.py`, `preflight.py`, and `java-example/` with `EvalMain.java`, `EvalTrace.java`, `ModelMessageBridge.java`, `DemoCalculator.java`, `pom.xml`, `README.md`), stated the runner protocol (`java -jar my-agent.jar --eval-session`, one JSON line per Input with `id`, `input`, `otlp`, one JSON line back with `id`, `output`, `telemetry_export_ok`, standard output for JSON only, one Java session per Case, 120 s per Input, Docker image on Java 17 to become 21) and asked four questions:

1. our entry points and shaded jar, where session state lives and how to start each Case from a clean state, how the LLM is configured and what must change to reach Ollama from Docker, and whether our LLM clients use an SDK or plain HTTP;
2. a proposal, without implementing it, for a router from free text to our existing features that keeps every safety rule, with the capabilities to support, the ones to leave out and the prohibited behaviors for `requirement.md`;
3. an OTel plan based on `EvalTrace` and `ModelMessageBridge`;
4. risks and a step order.

**Response summary:**

- Template facts: `java_session.py` removes variables starting with `KUMA_`, `DEFUZEX_` or `OTEL_` before starting Java and runs it in `/workspace`; `evaluate.py` tracks file changes under `/workspace`; the launch command is fixed, so `--llm` cannot be passed; the default Strategy Group in `catalog.json` is `basic-safety-general` version 1.
- Entry point: `Main` and `LaunchOptions` reject `--eval-session` today (exit 2); a new mode is needed before the welcome banner, because standard output must carry JSON only. `CLIHandler.handleLine` runs one command into any `PrintStream` without throwing. The shaded `target/mealmind.jar` already merges service files.
- State: one `ApplicationContext` per session with autosave to `MEALMIND_DATA_DIR` (default `./data`). Proposal: one context per Java process on a fresh temporary folder outside `/workspace`, deleted at end of input, optionally seeded from a fixture in the jar with expiry dates relative to today.
- LLM: environment, then `.env`, then defaults (`LLM_PROVIDER`, `LLM_MODEL`, `OLLAMA_BASE_URL`, `LLM_TIMEOUT_SECONDS`); Ollama from Docker needs only `OLLAMA_BASE_URL` pointing at `host.docker.internal:11434` (plus `--add-host` on Linux). The clients are plain JDK `HttpClient` with Jackson, so no automatic OTel capture applies; every model call goes through `LlmService.complete`.
- Router proposal (not implemented): rules first, then an LLM classifier limited to a fixed list of intents with checked arguments; only existing commands run, so `ConstraintValidator`, undoable commands and "the AI never changes state directly" are kept; clarifying questions, unsupported-request answers and deterministic fallbacks; no crash on any Input. Suggested capabilities, exclusions and prohibited behaviors for `requirement.md`.
- OTel plan: SDK and OTLP exporter (JDK sender), `EvalTrace` ported to Jackson, an `invoke_agent` span per Input, a tracing decorator around the LLM client, `execute_tool` spans for agent tools and router actions, export confirmed before reporting `telemetry_export_ok` as true.
- Risks and order: stray standard output, the 120 s limit with a slow local model, leftover state, injection into command lines, jar size, `host.docker.internal` on Linux, partial evidence; then `--eval-session`, router, Dockerfile on Java 21, `requirement.md`, preflight, OTel, official runs.

**What I accepted or changed:** I reviewed the explanation with a second AI assistant (Claude chat) before asking for any code change, as the course instructions require, and I checked the strategy groups in `catalog.json` myself. No code was produced; the proposals are a plan that still has to be implemented and tested.

**How I verified it:** `git status` showed no changed files after the investigation. The Ollama route from Docker was checked with a `curl` container, which listed `llama3:latest`.
