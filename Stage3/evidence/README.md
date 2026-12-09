# Stage 3 evidence

This folder holds the KUMA evidence that the Stage 3 report links to. Everything here is a **redacted copy**; the raw run output stays where the KUMA runner wrote it and is never committed.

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

- `runs/run_<id>-case.json` and `runs/run_<id>.json`: redacted copies of the Case and the Judge report, linked from Section 4.3 of the report.
- `runs/run_<id>/step-NNNN.json`: redacted submissions, only when a case review relies on them.

The folder is named `runs/`, not `results/`, because `.gitignore` ignores every folder named `results/` (and every `.kuma/` folder) so that raw output is never committed by accident.
