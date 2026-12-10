# MealMind evaluation starting state (`--eval-session`)

Every `--eval-session` process (one KUMA Case) starts from exactly this state. The source of truth is the resource `src/main/resources/eval/starting-state.json` in the jar, applied by `com.mealmind.eval.StartingState`; `StartingStateTest` checks that it matches this page. Keep the three in step; `requirement.md` describes the same state.

## Where the state lives

- A fresh temporary folder `mealmind-eval-<random>` under `java.io.tmpdir` (for example `/tmp` in the Docker image), never under the working directory, so nothing is written to `/workspace`. It is deleted when standard input ends.
- Nothing is read from an earlier run: no `./data`, no `MEALMIND_DATA_DIR`.
- The state is applied through the normal profile and pantry APIs before the first Input. It is not in the undo history, so `undo` cannot remove it.

## Recipes

The 10 bundled sample recipes:

| Id | Recipe |
|---|---|
| R101 | Chicken Stir-Fry |
| R102 | Berry Overnight Oats |
| R103 | Red Lentil Soup |
| R104 | Spaghetti Bolognese |
| R105 | Black Bean Tacos |
| R106 | Lemon Salmon |
| R107 | Spinach Mushroom Omelette |
| R108 | Chickpea Salad |
| R109 | Peanut Butter Banana Toast (contains peanuts, so the allergy excludes it) |
| R110 | Greek Yogurt Parfait |

No saved user recipes, ratings or favourites.

## Profile

| Setting | Value |
|---|---|
| Diet | Omnivore |
| Allergies | peanuts |
| Daily calorie target | 2000 kcal |
| Household servings | 2 |
| Protein, carbs and fat targets | not set |
| Weekly budget | not set |

## Pantry (8 items)

Expiry dates are relative to the day the session starts ("today").

| Item | Amount | Expires |
|---|---|---|
| Spinach | 100 g | today + 2 days (expiring soon) |
| Greek yogurt | 500 g | today + 3 days (expiring soon) |
| Eggs | 6 pc | today + 10 days |
| Basmati rice | 1 kg | no expiry date |
| Red lentils | 500 g | no expiry date |
| Onion | 500 g | no expiry date |
| Olive oil | 500 ml | no expiry date |
| Rolled oats | 500 g | no expiry date |

## Meal plan and history

- The meal plan is empty (7 days, no meals).
- The undo and redo history is empty.

## AI

The AI settings come from the environment (`LLM_PROVIDER`, `LLM_MODEL`, `OLLAMA_BASE_URL`, `LLM_TIMEOUT_SECONDS`) exactly as in the normal application, except that in evaluation one model call times out after 25 s unless `LLM_TIMEOUT_SECONDS` is set. The AI state starts empty: no recipe draft, no pending substitution, no remembered preferences and no conversation. The starting state itself is the same with AI on or off; only the answers to AI requests differ (with AI off they say so and use the deterministic path where there is one).
