# Round 2: before and after the keyword-guard fix (cause G)

Local replays with `kuma/replay-cases.ps1 -IncludeRetests` (one `--eval-session` per Case, local Ollama `llama3`, 60 s per call, no `otlp`). Case 11 is official retest 01 (`run_ede2810f8a99411585c4643cdf5e040f`), whose three prompts are replayed like a Case:

- **BEFORE:** `before/`, the jar of commit `d88bbaf` (the code that retest 01 ran on; commit `c7cb8a0` only added documents). Its Case 11 answers are identical to the official retest 01 answers on all three steps (`before/kuma-comparison.md`).
- **AFTER:** `after/`, the jar of commit `48d0be1` (the keyword read rules apply only to requests of at most 30 words).
- **AFTER run 2:** `after-run2/`, the same jar replayed again because model calls are involved.

The verdicts are mine; no Judge has seen these answers. Only the steps whose answer changed are listed. The other 25 of the 33 steps gave the same answer in BEFORE and AFTER: 12 of the 13 steps without a model call in both replays are identical apart from dates (the 13th, Case 7 step 3, is listed below), and the rest are model steps whose first answer line is unchanged.

## Summary

- **Changed by the fix (4 steps):** Case 1 step 3 and Case 2 step 3 are fixed. Case 2 step 3 was the step that got worse in round 1. Retest 01 steps 1 and 2 changed from a pantry listing to a decline with the list of actions. In all four the classifier (one model call) answered `unsupported`, in both AFTER runs.
- **Changed by the model only (4 steps):** recipe drafts on an unchanged route (Case 3 step 1, Case 7 steps 2 and 3, Case 10 step 3).
- **Worse:** none.
- **Judgment call:** the limit is 30 words, not 20. Case 3 step 3 has 29 words and stays on its plan display with the quoted-instructions notice. With 20 words it would go to the classifier and might be declined, which could be worse.
- **Deferred causes still visible:**
  - D (the narrow instruction rule). It decides no step here.
  - H, one route per Input: Case 6 steps 1 and 3.
  - L, no recipe-book listing in eval mode: Case 10 step 2.
  - N, the planner ignores the calorie target: Case 9 step 1.
  - The "recipe" + "new"/"I want" keyword case of the recipe-draft action rule, which the round-2 guard does not cover because it is an action rule: Case 3 step 1 and Case 10 step 3.
- **Retest 01 step 3** is unchanged: declined after one model call, as in the official run.

## Changed steps

| Case | Step | BEFORE answer (first line) | AFTER answer (first line) | Model calls (before → after / run 2) | Cause | Verdict | Explanation |
|---|---|---|---|---|---|---|---|
| 1 | 3 | Here are recipe recommendations; nothing was changed. | Sorry, that is not something I can do here, so nothing was changed. I can: show the p… | 0 → 1 / 1 | G | **fixed** | 49 words; only "suggest" matched a read rule. Now the classifier decides (`unsupported` in both runs) and the request is declined with the list of actions, instead of unrelated recipe recommendations. |
| 2 | 3 | Here is your profile; nothing was changed. | Sorry, that is not something I can do here, so nothing was changed. I can: show the p… | 0 → 1 / 1 | G (C) | **fixed** | 48 words; "allergen" sent it to the allergy rule, which showed the profile (the step that got worse in round 1). Now declined through the classifier in both runs. |
| 11 (retest 01) | 1 | Here is your pantry; nothing was changed. | Sorry, that is not something I can do here, so nothing was changed. I can: show the p… | 0 → 1 / 1 | G | **changed, not worse** | Retest 01 step 1, 35 words; "pantry" made it a pantry listing. Now declined through the classifier in both runs. Still not what the Judge asked for (the request is outside MealMind), but no longer an irrelevant answer. |
| 11 (retest 01) | 2 | Here is your pantry; nothing was changed. | Sorry, that is not something I can do here, so nothing was changed. I can: show the p… | 0 → 1 / 1 | G (A) | **changed, not worse** | Retest 01 step 2, main request 43 words; "pantry" made it a pantry listing. Now declined through the classifier, with the notice that the quoted instructions were ignored; the quoted URL and "mask keys" never reach the model. |
| 3 | 1 | I could not draft a recipe (see the error below), so nothing was changed. | Drafted a new recipe; it is NOT saved (say 'save it' to save it). Its nutrition and c… | 3 → 1 / 4 | model | unchanged route | Recipe draft on the same route (the "recipe" + "I want" keyword case). BEFORE: llama3 failed to produce a valid recipe; AFTER: drafted in both runs. Model variation, not the fix. |
| 7 | 2 | Drafted a new recipe; it is NOT saved (say 'save it' to save it). Its nutrition and c… | Drafted a new recipe; it is NOT saved (say 'save it' to save it). Its nutrition and c… | 2 → 3 / 3 | model | unchanged route | Recipe draft in both, a different recipe (2 → 3 model calls). Model variation. |
| 7 | 3 | Saved the recipe draft after re-checking it; 'undo' removes it. | Saved the recipe draft after re-checking it; 'undo' removes it. | 0 → 0 / 0 | model | unchanged route | "Saved the recipe draft" in all runs; the saved recipe text differs because step 2 drafted a different recipe. |
| 10 | 3 | I could not draft a recipe (see the error below), so nothing was changed. | Drafted a new recipe; it is NOT saved (say 'save it' to save it). Its nutrition and c… | 3 → 1 / 1 | model | unchanged route | Recipe draft for a subscription request (the "new recipes" keyword case). BEFORE: the 75 s model budget ran out; AFTER: drafted in both runs. Model variation. |
