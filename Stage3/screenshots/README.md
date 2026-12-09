# Stage 3 screenshots

Screenshots for Sections 1.6 and 4.4 of `Stage3/stage3-report.md`. Save each file here under exactly the name below (PNG). `tools/build-report.py` embeds a screenshot in the .docx and .pdf as soon as its file exists, at the full page width, and lists the ones that are still pending.

## File names

Setup (Section 1.6):

| File | What it shows |
|---|---|
| `check-kuma-pass.png` | `check_kuma.py`: "Local check: PASS" and "Score: 100/100" |
| `docker-build.png` | `docker build -t java-agent-eval:course .` finishing successfully |
| `preflight-pass.png` | preflight of MealMind: "Preflight: execution PASS", with the Ollama settings visible and no secrets |
| `eval-session-transcript.png` | a piped `--eval-session` run: JSON lines in, one JSON line out per Input |

Each Case, NN = 01 to 10 (Section 4.4):

| File | What it shows |
|---|---|
| `case-NN-run.png` | the terminal at the end of the run: "Run state: report_ready" and the "Report:" path |
| `case-NN-report.png` | the status, issues and evidence gaps of `results/run_<id>.json`, or the terminal summary |

Optional:

| File | What it shows |
|---|---|
| `kuma-dashboard.png` | the KUMA dashboard on defuzex.ai, with the API key hidden |

## Redaction checklist

Check every screenshot against this list before committing it, and again before pushing:

- [ ] No key of any kind: no AI provider key and no KUMA key. Enter the KUMA key only with the secure prompt (`Read-Host -AsSecureString`).
- [ ] No OTLP headers or tokens (the per-Input `otlp` settings carry an Authorization header).
- [ ] No `.env` content, and no command that prints the environment.
- [ ] No account avatar, account name or e-mail address (for example on the defuzex.ai page).
- [ ] Nothing else private: crop or blur it before committing; do not rely on a later commit to remove it, because the history keeps it.
- [ ] The text that matters (Run state, Report path, status, issue counts) is readable at page width.

The same rules apply to the redacted evidence copies in `Stage3/evidence/runs/` (see `Stage3/evidence/README.md`).
