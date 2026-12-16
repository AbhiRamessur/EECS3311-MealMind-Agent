# Stage 3 evidence

This folder holds the KUMA evidence that the Stage 3 report links to. Every file copied here was first scanned for secrets under the rules below; nothing needed redacting, so the copies in `runs/` are unchanged. The raw run output stays where the KUMA runner wrote it and is never committed.

## What the KUMA runner writes

The runner saves its output in the template's `results/` folder (mounted into the container at `/results`):

| File | Content |
|---|---|
| `results/run_<id>-case.json` | the Case KUMA generated (the Inputs) |
| `results/run_<id>.json` | the Judge report (status, issues, assessments, evidence gaps) |
| `results/.kuma/runs/run_<id>/submissions/step-NNNN.json` | one file per Input: the agent's output, capture status, file evidence and local diffs of `/workspace`, logs, missing-evidence notes, and the trace spans, whose `model_content` holds the full model prompts and responses |

A local preflight writes only the `.kuma/` part.

## Redaction rules

Before a file is copied here:

- **No keys.** No API key of any provider, no value of the KUMA key variable.
- **No OTLP headers or tokens.** The per-Input `otlp` settings carry an Authorization header with a bearer token; it must never appear here.
- **No `.env` content**, and no file evidence or diff that contains it.
- Model prompts and responses inside `model_content` may stay if they contain none of the above; check them, because a prompt can repeat user text.
- Replace anything removed with `[REDACTED]` and say so in the report's case review, so the evidence is not mistaken for complete capture.

Check every copied file before committing; the pre-commit hook also blocks key-like text.

## Layout

Each official Case has its own folder, `runs/case-NN/` (`case-01`, `case-02`, ...), numbered in the order the Cases were run:

| File in `runs/case-NN/` | Copied from (under the KUMA folder's `results/`) |
|---|---|
| `run_<id>-case.json` | `run_<id>-case.json`: the Case (the Inputs) |
| `run_<id>.json` | `run_<id>.json`: the Judge report |
| `step-0000.json`, `step-0001.json`, ... | `.kuma/runs/run_<id>/submissions/step-NNNN.json`: one submission per Input |

Official retests use the same files in `runs/retest-NN/` (`retest-01`, ...).

Nothing else from `results/` or `.kuma/` is copied; in particular, local preflight runs are not. The Case table in Section 4.3 of the report and each review in `Stage3/reviews/case-NN-review.md` link to these files. Each review says whether anything was replaced with `[REDACTED]`.

The folder is named `runs/`, not `results/`, because `.gitignore` ignores every folder named `results/` (and every `.kuma/` folder) so that raw output is never committed by accident.

## Local replay of the ten Cases

`replay/before/` and `replay/after/` hold local replays of the ten official Cases, made with `kuma/replay-cases.ps1` (helper `kuma/replay_cases.py`) before and after the improvement round. For each Case the tool starts one `java -jar target/mealmind.jar --eval-session` process, sends the three step prompts as three JSON lines in order, as the KUMA runner does but without an `otlp` object, and saves `case-NN.json`:

- the Case number, run id, title, exit code, the jar's SHA-256 and the model settings (local Ollama `llama3`, 60 s per call);
- per step: the step id, the prompt, the answer, the number of model calls and a note when the model was involved, because model answers are not deterministic.

Model calls are counted by a small proxy between MealMind and Ollama that forwards every request unchanged. Java runs in an empty temporary folder, so no `.env` file is read, and `KUMA_*`, `DEFUZEX_*` and `OTEL_*` variables are removed from its environment. No key, token or OTLP header is involved. `kuma-comparison.md` in each folder compares every replayed answer with the official run's answer.

`replay/after-run2/` is a second replay of the fixed jar, made only to show how much the model's answers vary between runs (its `label` field says `after-run2`; it has no comparison file). `replay/before-after.md` compares all 30 steps before and after the fix, with the root cause (A to O, report §4.6) and my verdict for each.

`replay/round2/` holds improvement round 2: `before/`, `after/` and `after-run2/` replay the ten Cases and, as Case 11, official retest 01 (`replay-cases.ps1 -IncludeRetests`); `before-after.md` lists the steps that changed.

`replay/retest-02/` is one replay of official retest 02 (Case 12) on the jar it ran on (`replay-cases.ps1 -Label retest-02 -IncludeRetests -Only 12 -CompareWithKuma`); its `kuma-comparison.md` shows the three answers identical to the official run.
