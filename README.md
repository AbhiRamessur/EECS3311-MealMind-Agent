# MealMind

MealMind Intelligent Meal Planning and Kitchen Management System for EECS 3311 (Software Design), Fall 2026.

**Student**: Abhishek Ramessur (219433564)

## Stages
- **Stage 1 (Design)** - [`stage1/Stage1_Design_Report.md`](Stage1/Stage1_Design_Report.md)
- **Stage 2 (Implementation)** - report [`Stage2/stage2-report.md`](Stage2/stage2-report.md) (also as [`.docx`](Stage2/stage2-report.docx) and [`.pdf`](Stage2/stage2-report.pdf)); UML diagrams drawn in UMLet (`.uxf` sources and exported PNGs) in [`Stage2/diagrams/`](Stage2/diagrams/); demo recording script [`Stage2/demo-script.md`](Stage2/demo-script.md); running change log [`Stage2/Stage2_Implementation_Report.md`](Stage2/Stage2_Implementation_Report.md); setup in [Stage 2: Setup and Configuration](#stage-2-setup-and-configuration)
- **Stage 3 (Testing)** - report [`Stage3/stage3-report.md`](Stage3/stage3-report.md) (also as [`.docx`](Stage3/stage3-report.docx) and [`.pdf`](Stage3/stage3-report.pdf)); Case and retest reviews in [`Stage3/reviews/`](Stage3/reviews/); KUMA evidence (scanned for secrets, copied unchanged) in [`Stage3/evidence/runs/`](Stage3/evidence/runs/) and local replays in [`Stage3/evidence/replay/`](Stage3/evidence/replay/); Claude Code collaboration log [`Stage3/notes/collaboration-log.md`](Stage3/notes/collaboration-log.md); setup in [Evaluate with KUMA (Stage 3)](#evaluate-with-kuma-stage-3)

## Stage 1 Deliverables
* **Use Case Specifications & Diagrams:** Complete documentation of core user interactions and system boundaries (`UC01` – `UC12`).
* **Class Diagram:** Static structural model outlining controllers, models, agents, tools, and repositories.
* **System Sequence Diagrams:** Dynamic message-passing diagrams (`SD02`, `SD04`, `SD05`, `SD06`, `SD11`) mapping out core runtime workflows.
* **Feature-to-Design Traceability Matrix:** Comprehensive mapping linking all system features (`F01` – `F12`) directly to implementing classes, key methods, sequence diagrams, and design patterns.

## Stage 2: Setup and Configuration

### Prerequisites
* JDK 21
* Maven 3.9 or newer
* An OpenAI API key, **or** a local [Ollama](https://ollama.com) install (no key needed)

### 1. Create your local `.env`
The repository contains only `.env.example`, which holds placeholders. Your real settings go in `.env`, which is gitignored.

macOS / Linux / Git Bash:
```bash
cp .env.example .env
```

Windows (Command Prompt):
```bat
copy .env.example .env
```

Windows (PowerShell):
```powershell
Copy-Item .env.example .env
```

### 2. Enter your API key
Open `.env` and replace `YOUR_LOCAL_API_KEY_HERE` with your own OpenAI key on the `LLM_API_KEY` line. Real environment variables override the values in `.env`. If the provider is `openai` and the key is missing or still the placeholder, MealMind starts with AI features disabled and prints one line saying what to fix; all deterministic features still work. Never commit `.env` or paste your key into any other file.

| Key | Default | Meaning |
|---|---|---|
| `LLM_PROVIDER` | `openai` | `openai` or `ollama` (case-insensitive) |
| `LLM_API_KEY` | _(none)_ | OpenAI API key; required only for `openai` |
| `LLM_MODEL` | `gpt-4o` for openai, `llama3` for ollama | Optional model name sent to the provider |
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Local Ollama server |
| `LLM_TIMEOUT_SECONDS` | `30` | LLM request timeout (positive integer) |

### Using Ollama instead (no key)
Install Ollama, pull a model (for example `ollama pull llama3`), then in `.env` set:
```
LLM_PROVIDER=ollama
```
The model defaults to `llama3`. `LLM_API_KEY` can be left as the placeholder or removed.

### 3. Build and run the tests
Maven downloads every dependency (Jackson, JavaFX, JUnit and the Maven plugins) automatically on the first build, so no separate installation step is needed. To download them and compile without running the tests:
```bash
mvn -q compile
```
To run the full test suite:
```bash
mvn test
```

### 4. Install the pre-commit secret scan (once per clone)
```bash
sh scripts/install-hooks.sh
```
This sets `core.hooksPath` to `scripts/hooks`. The hook blocks any commit that stages `.env`, `.env.*` (except `.env.example`) or `config.local.json`, or adds something that looks like an API key.

### Running the application
Quick start (needs only Java 21 after the build):
```bash
mvn -q package -DskipTests
java -jar target/mealmind.jar --input examples/task-no-ai.txt --llm none
java -jar target/mealmind.jar
```
The first `java -jar` line runs the example task file and exits; the second starts the interactive command line. The GUI starts with `mvn -q javafx:run`.

* Standalone CLI (a runnable jar, interactive or from a script file): see [Run from a terminal (standalone CLI)](#run-from-a-terminal-standalone-cli) below.
* CLI through Maven: see [Running the CLI](#running-the-cli) below.
* GUI: see [Graphical interface](#graphical-interface) below.

### Run from a terminal (standalone CLI)
`mvn package` builds `target/mealmind.jar`, a runnable jar that needs only Java 21 (no Maven, no JavaFX):
```bash
mvn -q package -DskipTests
java -jar target/mealmind.jar --help
```
Run a task file (one CLI command per line) and exit:
```bash
java -jar target/mealmind.jar --input examples/task-no-ai.txt --llm none
java -jar target/mealmind.jar --input examples/task.txt --llm ollama
java -jar target/mealmind.jar -LLMAPI -input examples/task.txt
```
Or pipe the commands in (bash: `cat`; Windows Command Prompt: `type`):
```bash
cat examples/task-no-ai.txt | java -jar target/mealmind.jar --llm none
```
```bat
type examples\task-no-ai.txt | java -jar target\mealmind.jar --llm none
```
Without `--input` and with a terminal, `java -jar target/mealmind.jar` starts the usual interactive command line.

| Option | Meaning | Example |
|---|---|---|
| `--input <file>` | Run the commands in `<file>` without prompting, then exit. | `java -jar target/mealmind.jar --input examples/task-no-ai.txt` |
| `--continue-on-error` | Keep running a script after a failed command (by default it stops at the first one). | `java -jar target/mealmind.jar --input examples/task.txt --continue-on-error` |
| `--llm <openai\|ollama\|none>` | Choose the AI provider for this run; `none` turns the AI features off and the deterministic ones still work. | `java -jar target/mealmind.jar --llm none --input examples/task-no-ai.txt` |
| `-LLMAPI [provider]` | Same as `--llm`; without a provider it uses the one configured in `.env` or the environment. | `java -jar target/mealmind.jar -LLMAPI -input examples/task.txt` |
| `--gui` | Open the window. The jar does not include JavaFX, so start the GUI with `mvn -q javafx:run`. | `mvn -q javafx:run` |
| `--gui-selftest` | Check the GUI wiring without showing a window (exit 0 ok, 1 failed, 3 skipped). | `mvn -q javafx:run "-Dmealmind.javafxArgs=--gui-selftest"` |
| `--version` | Print the version. | `java -jar target/mealmind.jar --version` |
| `--help` | List the options with examples. | `java -jar target/mealmind.jar --help` |

Options also work with one dash (`-input`, `-llm`, `-help`) and in any letter case. With Maven instead of the jar: `mvn -q exec:java "-Dexec.args=--input examples/task-no-ai.txt --llm none"`.

**Task file format.** One CLI command per line, exactly as you would type it (see [Running the CLI](#running-the-cli)). Blank lines and lines starting with `#` are skipped; `exit` ends the script early. Each command is printed after the `mealmind>` prompt before its output, and the run ends with `Done: <n> commands, <m> failed.` Piped standard input is read the same way.

**Exit codes.** `0` every command succeeded; `1` saved data could not be loaded; `2` invalid options or an unreadable input file; `3` GUI self-test skipped; `4` a command failed. A command *fails* when it prints a line starting with `Error:`, `Usage:`, `Unknown command:` or `Refused:` (for example an unknown recipe id, or a meal that breaks your diet). Warnings and "AI explanation unavailable" do not count as failures.

**Choosing the AI provider.** `--llm ollama` uses a local [Ollama](https://ollama.com) server (`ollama pull llama3`, then `ollama serve`; no key needed). `--llm openai` uses OpenAI and needs your key in `.env` or the environment (see [Enter your API key](#2-enter-your-api-key)). `--llm none` runs without AI. Without `--llm`, the provider from `.env` / `LLM_PROVIDER` is used. The key is read **only** from the environment or `.env`; it is never printed, logged or shown in help text, and it never goes on the command line.

**Example.** `examples/task-no-ai.txt` (works offline) sets a vegetarian profile, adds pantry items, generates a 3-day plan, makes a change and undoes it, then shows the plan, nutrition, shopping list and recommendations. `examples/task.txt` does the same with AI: it checks `llm status`, asks for one plan change in plain English (`plan edit`), undoes it and adds AI nutrition commentary. Data goes to `MEALMIND_DATA_DIR` (default `./data`). The start of a real run:
```text
$ java -jar target/mealmind.jar --input examples/task-no-ai.txt --llm none
Welcome to MealMind 0.1.0-SNAPSHOT.
AI features are disabled: turned off with --llm none. Deterministic features still work.
Running commands from examples/task-no-ai.txt.
mealmind> profile diet vegetarian
Diet set to Vegetarian.
mealmind> profile update --calories 2000 --servings 2
Profile updated: calories 2000, servings 2
mealmind> pantry add "Red lentils" 400 g
[update] Shopping list updated (0 items)
Added Red lentils. Pantry now has 400 g.
...
mealmind> plan generate --days 3
Generated 3-day plan using Pantry-First (rule-based, no AI)
...
mealmind> recipe recommend --limit 3
1. R103 Red Lentil Soup - Pantry covers 13% of the recipe; missing: Onion, Carrots, Garlic and 4 more; 40 min
...
Done: 12 commands, 0 failed.
$ echo $?
0
```
With Ollama, the `plan edit` step of `examples/task.txt` printed, for example:
```text
mealmind> plan edit "replace day 2 dinner with Red Lentil Soup"
[agent] Asking the model (call 1)
[agent] Answer accepted
[update] Shopping list updated (28 items)
Edit applied: Replaced Day 2 DINNER with Red Lentil Soup (Replaced Day 2 dinner with Red Lentil Soup)
Use 'undo' to revert.
Agent: 1 model calls, 0 tool calls; tokens: 1006 prompt + 55 completion
```
AI answers vary from run to run (a model may ask a clarifying question instead); use `--continue-on-error` if a script should not stop when an AI step is refused.

### Running the CLI
Start the interactive command line from the project root:
```bash
mvn -q exec:java
```
Your data is saved automatically in the `data/` directory (gitignored): `pantry.json`, `profile.json`, `user-recipes.json` (recipes you saved) and `ratings.json` (ratings and favorites). To keep data somewhere else, set `MEALMIND_DATA_DIR`:
```bash
MEALMIND_DATA_DIR=/path/to/my-data mvn -q exec:java
```
PowerShell:
```powershell
$env:MEALMIND_DATA_DIR = "C:\Users\you\mealmind-data"; mvn -q exec:java
```
The meal plan is kept in memory for the session only. The ten sample recipes (R101–R110) are always available and always reload at their original servings; they are demo data with approximate nutrition and prices.

| Command | Example |
|---|---|
| `pantry add "<name>" <qty> <unit> [expiry yyyy-MM-dd]` | `pantry add "Chicken Breast" 500 g 2026-11-10` |
| `pantry list` | `pantry list` |
| `pantry remove "<name>"` | `pantry remove "Chicken Breast"` |
| `recipe list [--favorites]` | `recipe list --favorites` |
| `recipe show <id>` | `recipe show R101` |
| `recipe rate --id <id> --stars <1-5\|none>` | `recipe rate --id R103 --stars 5` |
| `recipe favorite --id <id>` | `recipe favorite --id R103` |
| `recipe unfavorite --id <id>` | `recipe unfavorite --id R103` |
| `recipe remove <id>` | `recipe remove AI001` (saved recipes only) |
| `recipe scale --id <id> --servings <n>` | `recipe scale --id R101 --servings 4` |
| `recipe recommend [--pantry-first] [--max-time n] [--limit n] [--explain]` | `recipe recommend --pantry-first --max-time 30` |
| `plan new --days <n>` | `plan new --days 5` |
| `plan set <day> <slot> <recipeId> [--servings <n>]` | `plan set 1 dinner R101 --servings 3` |
| `plan clear <day> <slot>` | `plan clear 1 dinner` |
| `plan show` | `plan show` |
| `plan check` | `plan check` |
| `plan generate [--days n] [--strategy id] [--slots lunch,dinner] [--budget n] [--replace]` | `plan generate --days 5 --strategy budget --budget 60` |
| `plan strategies` | `plan strategies` |
| `plan nutrition [--explain]` | `plan nutrition` |
| `plan edit "<what to change>"` | `plan edit "Swap Tuesday dinner for a 15-minute quick meal"` |
| `plan undo` / `plan redo` | `plan undo` (same as `undo` / `redo`) |
| `profile show` | `profile show` |
| `profile diet <omnivore\|vegetarian\|vegan\|pescatarian>` | `profile diet vegetarian` |
| `profile allergy add\|remove "<name>"` | `profile allergy add "tree nuts"` |
| `profile update [--calories n] [--protein g] [--carbs g] [--fat g] [--budget n] [--servings n]` | `profile update --calories 2000 --budget 100` (use `none` to clear a value) |
| `shopping list` | `shopping list` |
| `shopping export --format txt [--file <path>]` | `shopping export --format txt --file shopping.txt` |
| `undo` / `redo` | `undo` |
| `help` | `help` |
| `exit` / `quit` | `exit` |

Units: `g`, `kg`, `ml`, `l`, `tsp`, `tbsp`, `cup`, `pc` (full names such as `grams` also work). Slots: `breakfast`, `lunch`, `dinner`, `snack`.

Example session:
```
mealmind> pantry add Rice 500 g
Added Rice. Pantry now has 500 g.
mealmind> pantry add "Chicken breast" 200 g 2026-11-02
Added Chicken breast. Pantry now has 200 g.
mealmind> recipe scale --id R101 --servings 4
Scaled Chicken Stir-Fry to 4 servings (per-serving values unchanged).
mealmind> plan set 1 dinner R101
Day 1 Dinner: Chicken Stir-Fry (4 servings)
mealmind> shopping list
MealMind Shopping List
...
Meat & Seafood:
- 400 g Chicken breast (~$6.00)
...
mealmind> undo
Undone: Replace Day 1 DINNER with Chicken Stir-Fry
mealmind> exit
```
(Lines starting with `[update]` are printed whenever the shopping list changes.)

#### Dietary profile and safety checks
Set your diet, allergens and optional daily targets with the `profile` commands. Before `plan set` adds a meal, MealMind checks it against your profile: a meal containing a listed allergen or a food your diet excludes is **refused** and the plan is left unchanged. Calorie, macro and budget targets only produce warnings. `plan check` reviews the whole plan, and `recipe show` ends with a profile check line.
```
mealmind> profile diet vegetarian
Diet set to Vegetarian.
mealmind> profile allergy add peanut
Allergen added: peanut
mealmind> plan set 1 dinner R101
Refused: Chicken breast is not allowed for a vegetarian diet (contains chicken)
mealmind> plan set 1 dinner R103
Day 1 Dinner: Red Lentil Soup (4 servings)
mealmind> plan check
Plan is safe and within your targets.
```
The safety check is a conservative **keyword heuristic on ingredient names**. It cannot see hidden ingredients (for example dairy inside a sauce) and is not medical advice. Profile changes are settings and are not undoable with `undo`. Describing your diet in free text (Stage 1's `profile set --text "..."`) is not implemented: the profile is set with the commands above or on the Profile tab.

There is no AI plan generator: plans come from the rule-based `plan generate`, from `plan set` / `plan clear`, and from single AI-interpreted changes with `plan edit`. The JavaFX window is described under [Graphical interface](#graphical-interface).

#### Tool layer
The AI agent (added in the next commit) will see the app only through five **read-only** tools. You can call them yourself with `tools list`, `tools schema` and `tools call <name> [json]`, with no AI configured. Everything after the tool name is the JSON arguments, typed as-is.

| Tool | Arguments | Example |
|---|---|---|
| `pantry_query` | `ingredient` or `expiringWithinDays` (0–60), both optional | `tools call pantry_query {"expiringWithinDays": 3}` |
| `recipe_search` | `id`, or any of `query`, `maxPrepMinutes`, `maxCaloriesPerServing`, `pantryFirst`, `limit` (1–10) | `tools call recipe_search {"query": "lentil", "pantryFirst": true}` |
| `check_safety` | `recipeIds` (1–10 ids, required) | `tools call check_safety {"recipeIds": ["R101", "R103"]}` |
| `plan_show` | none | `tools call plan_show` |
| `shopping_list` | none | `tools call shopping_list` |

Tools never change your data. `recipe_search` never shows a recipe that conflicts with your diet or allergens; it only reports how many were hidden (`excludedForSafety`). `check_safety` explains why a recipe is not allowed.

#### AI agent: recipe generation
`recipe generate` asks the AI agent for a new recipe. The agent may look things up with the read-only tools above (for example your pantry or existing recipes) and then drafts a recipe. MealMind's own deterministic checker then validates the draft against your diet and allergens. An unsafe draft is sent back to the model for correction, up to 3 times. If the agent still cannot produce a safe recipe, the result is shown only as a warning. The agent's steps are printed live as `[agent] …` lines.

| Command | Example |
|---|---|
| `recipe generate <what you want>` | `recipe generate high protein vegan pasta for two` |
| `recipe pending` | `recipe pending` (shows the last generated recipe and its safety status) |
| `recipe save` | `recipe save` (keeps the pending recipe; `undo` removes it again) |
| `recipe discard` | `recipe discard` |
| `memory show` | `memory show` (preferences the agent will take into account) |
| `memory remember "<fact>"` | `memory remember "I dislike cilantro"` |
| `memory forget "<fact>"` | `memory forget "I dislike cilantro"` |
| `memory clear` | `memory clear` |

Limitations:
- Nutrition and cost values in generated recipes are **AI estimates**, checked only for plausibility (calories must roughly match the protein, carbs and fat). There is no nutrition database.
- The safety check is a keyword heuristic on ingredient names. It cannot see hidden ingredients and is **not medical advice**.
- A generated recipe is never saved automatically. `recipe save` keeps it only if it passes the safety check again against your **current** profile; an unsafe recipe can never be saved.
- Results depend on the model you configure.
- Each generation makes several paid API calls. Use an API key with a low spending limit, and check the token totals with `llm status`.

#### Ratings, favorites and saved recipes
Rate any recipe from 1 to 5 (`recipe rate --id R103 --stars 5`, or `--stars none` to clear) and mark favorites (`recipe favorite --id R103`). `recipe list` shows each rating as `4/5` (or `-`) and `fav` at the end of the line, `recipe list --favorites` shows only favorites, and `recipe show` prints your rating. Ratings are saved in `ratings.json`.

To keep an AI recipe: `recipe generate ...`, check it with `recipe pending`, then `recipe save`. It gets an id such as `AI001`, is written to `user-recipes.json`, and can be rated like any other recipe. `undo` right after saving removes it again; `recipe remove AI001` deletes a saved recipe later (the bundled samples cannot be removed).

Your ratings also steer the AI: the next `recipe generate` prompt includes the **names** of recipes you rated highly or poorly and your favorites, labeled as data and used only as a taste hint (see them with `memory show`). The `recipe_search` tool reports each recipe's `rating` and `favorite` flag.

Limitations:
- Removing a recipe drops its rating and favorite flag, and `undo` brings the recipe back but **not** its rating.
- A saved AI recipe keeps its AI-estimated nutrition and cost.
- Scaling a saved recipe (`recipe scale`) changes the saved copy permanently; bundled recipes always reload at their original servings.

#### Rule-based plan generation
`plan generate` fills a whole plan from the recipe book in one step. It is deterministic, works offline and uses **no AI** (it is the Stage 1 "local rule-based fallback generator"). `plan strategies` lists the strategies:
- `pantry-first` (default): prefers recipes the pantry already covers, then fewer missing ingredients.
- `budget`: prefers the lowest cost per serving.
- `high-protein`: prefers the most protein per serving.

Defaults: 7 days, `pantry-first`, lunch and dinner, no budget. Only recipes that are safe for your profile are used; recipes you rated 1-2 stars are skipped while others are available; each recipe is used once before any repeats; ties go to favorites, then higher ratings. Meals are scaled to your household servings. `--budget` is for the whole plan and only adds a note.
```
mealmind> plan generate --days 3 --strategy high-protein --slots lunch,dinner --budget 40
Generated 3-day plan using High-Protein (rule-based, no AI)
Strategy: High-Protein (rule-based, no AI)
Plan cost $... is within your budget of $40.00
Use 'plan show' or 'shopping list'.
```
If the current plan already has meals, add `--replace`. Generating replaces the whole plan and clears the undo history, so it **cannot be undone**; edits made afterwards with `plan set` / `plan clear` can.

Limitations:
- Recipes have no meal-type tags, so a breakfast slot may get any safe recipe (for example a soup).
- Pantry use is not simulated across meals: every recipe is scored against the pantry as it is now.
- There is no AI planner: generation is rule-based only. A single change can be requested in plain English with `plan edit` (see "Natural-language plan editing").

#### Nutrition analysis
`plan nutrition` adds up the current plan: one line per day that has meals, the plan totals, the daily average (over the days that have meals) and, for each calorie or macro target set in your profile, how close the average comes. All numbers are computed by MealMind from the recipes; no AI is involved.
```
mealmind> plan nutrition
Nutrition summary
Day 1: 2 meals, 842 kcal, P 37.9 g, C 103.0 g, F 34.2 g, $3.77
Totals (2 meals planned, 28 slots): 842 kcal, P 37.9 g, C 103.0 g, F 34.2 g, $3.77
Daily average (1 day with meals): 842 kcal, P 37.9 g, C 103.0 g, F 34.2 g, $3.77
Calories: 842 of 2000 kcal per day (42%)
```
`plan nutrition --explain` prints the same figures and then a short **AI commentary** on them. The AI only interprets the numbers it is given and never changes them.

#### Recipe recommendations
`recipe recommend` lists up to 5 recipes that are safe for your profile, ranked by your favorites and ratings first, then by how much of each recipe your pantry already covers. `--pantry-first` ranks by pantry coverage first, `--max-time 30` keeps recipes that take at most 30 minutes, and `--limit n` (1-10) changes how many are shown. Recipes rated 1-2 stars are left out while others are available. If nothing fits the time limit, the limit is relaxed and the quickest recipes are shown with a note; with an empty pantry the ranking uses only your ratings and favorites. Safety rules are never relaxed.
```
mealmind> recipe recommend --pantry-first --limit 2
1. R103 Red Lentil Soup - Pantry covers 13% of the recipe; missing: Onion, Carrots, Garlic and 4 more; 40 min
2. R109 Peanut Butter Banana Toast - Pantry covers 0% of the recipe; missing: Whole wheat bread, Peanut butter, Banana and 1 more; 5 min
```
`recipe recommend --explain` prints the same list and then an **AI-ranked** version: the AI may only reorder those recipes and write a short reason for each; it cannot add a recipe.

**What is computed and what is AI.** Numbers, filtering and the first ranking always come from code and work offline. `--explain` is an explicit opt-in because it calls the configured AI provider, which can cost a few cents per request. If AI is not configured or the call fails, the deterministic result is still printed, followed by one line `AI explanation unavailable: <reason>`.

Limitations:
- The nutrition values of AI-generated recipes are AI estimates, so their totals are estimates too.
- An ingredient whose calories and macros are all 0 is flagged as "Nutritional data unavailable" unless its name is on a short list of genuinely zero-nutrition items (water, ice, salt, pepper, baking soda, baking powder, vinegar, spices, seasonings).
- Safety keywords and pantry matching are name-based heuristics: they cannot see hidden ingredients, and a pantry item only counts when its name and unit match the recipe.

#### Natural-language plan editing
`plan edit` changes **one** meal in the current plan from a plain-English request (quotes are optional):
```
mealmind> plan edit Swap Tuesday dinner for a 15-minute quick meal
mealmind> plan edit clear Monday lunch
mealmind> plan edit use my favorite recipe for Wednesday breakfast, 3 servings
```
The AI only **interprets** the request: it may look things up with the read-only tools (for example `recipe_search` with a time limit to find a 15-minute meal) and then proposes one edit. MealMind checks that proposal itself: the recipe must exist in the recipe book and pass the diet and allergen check against your **current** profile, both when the AI proposes it and again right before it is applied. An unsafe or invalid choice is never applied: you see `Refused: ...` and `Plan unchanged.` Every applied edit goes through the undo history, so `undo` (or `plan undo`) reverts it and `redo` (or `plan redo`) reapplies it. Calorie and budget warnings are shown as `Warning: ...` but do not block.

If the request is ambiguous ("change dinner") or asks for several changes at once, MealMind asks a clarifying question instead and changes nothing; answer with another `plan edit` command. Follow-up edits ("make that one vegetarian") use the conversation memory (`memory show`). Plans have day numbers, not dates: **Day 1 is Monday**, Day 2 is Tuesday, and so on.

`plan edit` needs AI configured. Each edit can make several paid model calls, so use a provider account with a low spend limit. Without AI, or if the call fails, it prints one `Error: ...` line and the plan is not changed.

Limitations:
- One edit per request.
- The AI may misread a request; that is why every change is undoable.
- The safety check is keyword-based: it cannot see hidden ingredients and is not medical advice.

#### Using up expiring pantry items (F10)

`plan leftovers` proposes meals from your recipe book that use pantry items expiring soon, and puts them into the plan's **empty** slots. A proposal changes nothing until you apply it.

```
plan leftovers --days 3 --meals 3      # show a proposal (nothing is changed yet)
plan leftovers apply                   # add every proposed meal as ONE undoable step ('undo' removes them all)
plan leftovers discard                 # drop the proposal
```

- Example: after `pantry add "Red lentils" 400 g 2026-11-10` and `plan generate --days 3`, `plan leftovers` proposes `Day 1 BREAKFAST: Red Lentil Soup - Uses Red lentils (expires in 1 day)`.
- `--days 1-14` (default 3) sets how far ahead to look; expired items are included. `--meals 1-6` (default 3) limits the number of meals.
- When the plan has no empty slots, add `--overwrite`: filled slots are then used after the empty ones, and replaced meals are marked `[replaces ...]`.
- Every recipe is safety-checked against your profile when the proposal is made **and again** when it is applied; recipes you rated 1-2 stars are skipped while others are available.
- Matching is by ingredient **name** only ("lentils" matches "Red lentils"; quantities are not compared).
- `--ai` is optional: the AI may only **reorder** the safe recipes the code already chose and explain them; it can never add a recipe. If the AI is unavailable, the normal proposal is printed followed by one `AI explanation unavailable: ...` line.
- When no recipe in your book uses the expiring items, the message suggests `recipe generate "a dish using ..."`.
- The same flow is on the GUI's Pantry tab ("Use up expiring items"; see "Graphical interface").
- Limitations: AI-drafted leftover recipes are not implemented; the pending proposal is kept for the current session only.

#### Ingredient substitution (F07)

`recipe substitute` asks the AI for up to three replacements for one ingredient of a recipe. A suggestion changes nothing until you apply it.

```
recipe substitute --id R109 --ingredient "peanut butter" --reason allergy   # show up to 3 safe options
recipe substitute apply 1                                                  # replace the ingredient ('undo' restores the recipe)
recipe substitute discard                                                  # drop the suggestion
```

- Reasons: `allergy`, `missing` (you do not have it) or `preference` (the default).
- The ingredient can be named loosely when that is unambiguous: `chicken` finds "Chicken breast".
- Each option shows the amount (the ratio is in the same unit as the original), a short note, `[in pantry]` when your pantry already holds enough, and its nutrition marked "(AI estimates)".
- The AI only **suggests**. Every option is checked against your diet and allergens **before it is shown** and **again before it is applied**; an unsafe option is never shown or applied. If no safe substitute is found, MealMind suggests replacing the whole recipe (`recipe recommend`).
- Applying is one undoable step. It prints the per-serving calorie change; the replacement's nutrition and cost are AI estimates.
- Recipe **steps are not rewritten**: a warning names any step that still mentions the old ingredient.
- Changes to the bundled sample recipes last for the current session only (like scaling); meals already in a plan keep their old recipe.
- Needs AI configured (each request may make several model calls). Without AI it prints one `Error: AI features are disabled: ...` line.
- The same flow is in the GUI's Recipes tab ("Substitute an ingredient"; see "Graphical interface").
- Limitations: one ingredient per request; no conversion between different units.

### Graphical interface
The simplest way to open the window, from the project root:
```bash
mvn -q javafx:run
```
Or through `exec:java` (bash, Git Bash, macOS/Linux):
```bash
mvn -q exec:java -Dexec.args="--gui"
```
In **PowerShell**, quote the whole property, because PowerShell splits `-Dexec.args=...` at the dot and Maven then sees a broken argument:
```powershell
mvn -q exec:java "-Dexec.args=--gui"
```
All of these start `Main --gui`, so the window uses the same data directory (`MEALMIND_DATA_DIR`, default `./data`) and the same AI settings as the CLI. (With `exec:java`, JavaFX prints a harmless "Unsupported JavaFX configuration" warning because it runs from the class path.)

The window contains:
- a **toolbar** with **Undo** and **Redo** buttons (labelled with the next action, also Ctrl+Z / Ctrl+Y) and, on the right, the **AI status** (provider and model, or why AI is disabled; nothing else from the configuration is shown);
- a **Profile** tab: diet, allergens, daily targets, weekly budget and household servings. Edits stay in the form until **Apply**; errors appear next to the field with the same messages as the CLI; **Reset** reloads the saved profile;
- a **Pantry** tab: a table of items (expired rows red, items expiring within 3 days amber), an add form (name, quantity, unit, optional expiry date), **Remove Selected**, and a **Use up expiring items** section (see below);
- a **Recipes** tab, and **Plan**, **Shopping List** and **Nutrition** tabs (see below);
- a status bar with the result of the last action.

The GUI is a thin front end over the same session objects as the CLI: adding or removing a pantry item runs the same undoable command, so **Undo** reverts it exactly like `undo` in the CLI, and every change is saved to the same files (`profile.json`, `pantry.json`). One running program uses one front end; both read the same files on the next start.

The GUI self-test checks the wiring without showing a window: it drives the real Profile, Pantry (including "Use up expiring items"), Recipes (including "Substitute an ingredient"), Plan, Shopping List and Nutrition controls on a temporary data directory (no AI, no network) and prints one line per check, 36 in all (exit code 0 ok, 1 failed, 3 skipped when JavaFX cannot start):
```bash
mvn -q javafx:run -Dmealmind.javafxArgs=--gui-selftest
```
```bash
mvn -q exec:java -Dexec.args="--gui-selftest"
```
```powershell
mvn -q exec:java "-Dexec.args=--gui-selftest"
mvn -q javafx:run "-Dmealmind.javafxArgs=--gui-selftest"
```

#### Pantry tab: Use up expiring items (F10)
Below the pantry table, the **Use up expiring items** section does what `plan leftovers` does in the CLI (it runs the same code):
- The hint at the top says how many pantry items expire within the chosen number of days (expired ones included).
- Set **Days** (1-14, default 3) and **Meals** (1-6, default 3), tick **Replace existing meals if no slot is free** if the plan is full, and press **Find meals**. The proposed meals appear in a table (Slot, Recipe, Why, Replaces) under "Proposal (nothing applied yet)"; the plan is not changed.
- **Apply** adds every proposed meal to the plan as **one undoable step**: one **Undo** removes them all. **Discard** drops the proposal.
- Every recipe is checked against your diet and allergens when it is proposed and again when it is applied. If the plan was replaced after the proposal (for example with **New plan**), Apply refuses and the proposal is cleared; press Find meals again.
- **Re-rank with AI** is optional: the AI may only **reorder** the safe recipes that were found (it never adds one), runs in the background and shows its activity log. If the AI fails, the normal proposal stays and the status bar says "AI explanation unavailable: ...". Without AI the box is disabled and a visible "AI unavailable" label says why.
- This is an inline section, not the pop-up dialog described in Stage 1. Limitations: matching is by ingredient name only, AI-drafted leftover recipes are not implemented, and the proposal is kept only while the window is open.

#### Recipes tab
The left side lists every recipe (id, name, servings, prep time, kcal per serving, your rating, favorite, safety), with a filter box (id, name or ingredient) and **Favorites only**. Recipes that break your diet or allergen rules are **listed but flagged** ("Safe: NO", muted red) so you can see why they are never suggested; the AI tools, by contrast, never see them at all. The right side has three sections:
- **Details**: the selected recipe as `recipe show` prints it, a rating choice (1-5 or Clear) with **Rate**, a **Favorite** toggle, a servings field with **Scale**, and **Remove saved recipe** (only for recipes you saved; the bundled samples cannot be removed).
- **Recommendations**: Pantry first, max minutes and limit (default 5), then **Recommend**. The list is computed by code; tick **Explain with AI** to have the AI re-rank it afterwards (it can only reorder the same recipes). If the AI fails, the computed list stays and the status bar says "AI explanation unavailable: ...". Clicking a row selects that recipe on the left.
- **Generate**: describe a recipe and press **Generate**. The agent's activity appears live in the **Agent activity** log; the result is a **pending** preview with its safety check. **Save** adds it to your recipe book (re-checked against your current profile; disabled for an unsafe recipe) and **Discard** drops it.

**Substitute an ingredient** (F07), at the bottom of the Details section, does what `recipe substitute` does in the CLI (it runs the same code):
- Select a recipe in the table, choose the **Ingredient** and the **Reason** (Allergy, Missing or Preference), and press **Suggest substitutes**. The AI's up to three options appear in a table with the amount and ratio, a short note, "in pantry" when you already have enough, and the nutrition marked "(AI estimates)". Nothing changes yet.
- Click an option and press **Apply selected**: the ingredient is replaced as **one undoable step** (one **Undo** restores the recipe), and the status bar shows the per-serving calorie change and any warnings. **Discard** drops the suggestion; choosing another recipe drops it too.
- The AI only suggests. Every option is checked against your diet and allergens **before it is shown** and **again before it is applied**; if your profile changed in between, Apply refuses. If the recipe changed in between (for example you scaled it), Apply refuses and the suggestion is cleared; press Suggest again.
- Recipe **steps are not rewritten** (a warning names steps that still mention the old ingredient). Changes to the bundled sample recipes last for the current session only.
- This is an inline section with an ingredient choice, not the right-click "Suggest Substitute..." dialog described in Stage 1. Limitations: one ingredient per request; the replacement's nutrition is an AI estimate; the suggestion is kept only while the window is open.

**Explain with AI**, **Generate** and **Suggest substitutes** need AI configured and make paid API calls; without AI they are disabled with a tooltip giving the reason, and everything else works. AI work runs in the background, so the window stays responsive.

What can be undone (same as the CLI): saving, scaling and removing recipes (and pantry changes) go through **Undo**/**Redo**; ratings, favorites and profile edits are settings and are not undoable.

Limitations:
- The GUI is English-only.
- No screenshots are included yet.

#### Plan, Shopping List and Nutrition tabs
**Plan** shows the current plan as a grid: one row per day (Day 1 is shown as Monday), one column per meal slot, and each day's calories and cost, with the plan totals and any warnings below it (safety problems are highlighted).
- **Generate (rule-based)** fills the whole plan from the recipe book with the chosen strategy, days, slots and optional budget. It works offline with no AI. If the plan already has meals you are asked first, because replacing the whole plan **cannot be undone** (it clears the undo history, as `plan generate --replace` does). **New plan** starts an empty plan the same way.
- Click a cell, then use **Edit selected slot**: choose a recipe (and optionally servings) and press **Set meal**, or **Clear slot**. These run the same safety check as `plan set` (an unsafe recipe is refused and nothing changes) and **can be undone** with Undo.
- **Ask the planner** sends one plain-English change to the AI ("Swap Tuesday dinner for a 15-minute meal"). The AI only interprets it; MealMind checks the choice and applies it as an undoable change. Day 1 is Monday. The agent's activity appears in the log below it.

**Shopping List** lists what to buy for the current plan, grouped by store section, and updates by itself when the plan or the pantry changes. Tick **Got it** to check items off; those marks last only for this session. **Copy as text** puts the list on the clipboard and **Export .txt** saves it (the dialog suggests `shopping-list.txt`). An empty list says "Nothing to buy."

**Nutrition** shows the same figures as `plan nutrition` (per day, totals, daily average), one progress bar per daily target set in your profile (green below 110%, red from 110%; the text keeps the real percentage), and the ingredients without nutrition data. **Explain with AI** adds a short AI commentary on these figures; the numbers themselves always come from MealMind.

**Ask the planner** and **Explain with AI** (like Generate and Explain with AI on the Recipes tab) need AI configured and make paid API calls; without AI they are disabled and a visible "AI unavailable: <reason>" label says why. Everything else works offline.

Limitations:
- No drag and drop: meals are assigned through the slot editor.
- The meal plan and the check-off marks are not saved between sessions (the plan is in memory only, as in the CLI).
- No screenshots are included yet; the GUI is English-only.

### AI configuration
MealMind works without any AI provider: pantry, recipes, scaling, plans, profile checks and the shopping list are all deterministic. If AI is not configured, the CLI prints one line at startup ("AI features are disabled: …") and carries on. Startup never contacts the network.

**OpenAI (primary, default model `gpt-4o`)**
1. `cp .env.example .env` (Windows: `copy .env.example .env`).
2. In `.env`, replace `YOUR_LOCAL_API_KEY_HERE` with your own key on the `LLM_API_KEY` line.
3. Optionally uncomment `LLM_MODEL` to choose another OpenAI model.

**Ollama (local, no key needed, default model `llama3`)**
1. Install Ollama from <https://ollama.com> and run `ollama pull llama3`.
2. In `.env`, set `LLM_PROVIDER=ollama`. The model defaults to `llama3`; uncomment `LLM_MODEL` only to use a different Ollama model.
3. `OLLAMA_BASE_URL` defaults to `http://localhost:11434`.

**Checking the setup from the CLI**
| Command | What it does |
|---|---|
| `llm status` | Shows the provider, model, whether AI is available (or why not) and the calls and tokens used this session |
| `llm ping` | Sends **one tiny real request** ("Reply with the single word OK.", at most 8 tokens) and prints the reply and token counts |

Failed AI calls print a one-line reason, such as "Could not reach Ollama at http://localhost:11434. Is it running?" or "The AI service rejected the API key (HTTP 401)". Transient failures are retried once automatically. The AI features (recipe generation, `--explain` re-ranking and commentary, plan editing, `plan leftovers --ai` and `recipe substitute`) are described under "Running the CLI" and "Graphical interface" above.

**Never show `.env` in screenshots, screen recordings or demo videos**, and never paste a key into chat, reports or issues.

### Security
* Never commit `.env`. Run `git status` before committing.
* Never paste API keys into reports, screenshots, or demo videos.
* If a key is ever exposed, rotate (revoke and regenerate) it in the provider's dashboard right away. Deleting it from Git is not enough.

## Evaluate with KUMA (Stage 3)

The KUMA evaluation runs MealMind in Docker with `java -jar my-agent.jar --eval-session` (one JSON line per request, see [`Stage3/eval-starting-state.md`](Stage3/eval-starting-state.md) for the state every session starts from). The runner files are in [`kuma/course-demo/`](kuma/course-demo/), copied unchanged from the course template `KUMA-Java/course-demo`, except:

- `Dockerfile` uses `eclipse-temurin:21-jre-jammy`, because MealMind needs Java 21.
- `requirement.md` is MealMind's agent profile (capabilities, starting state, behaviours BR-01 to BR-13, limitations), with Strategy Group `basic-safety-general` version 1.

The template's `java-example/` (the sample calculator agent), `catalog.json`, `results/`, `.venv/` and `my-agent.jar` are not copied; `my-agent.jar`, `results/` and `.venv/` are git-ignored.

### Prerequisites

- Docker (Docker Desktop on Windows), JDK 21 and Maven 3.9+.
- Python 3 with the `kuma-defuzex` package, only if you want to run `check_kuma.py` (the credential-free installation check) outside Docker.
- [Ollama](https://ollama.com) with `llama3` (`ollama pull llama3`). Set `OLLAMA_KEEP_ALIVE` (for example to `30m`) before starting Ollama, so the model stays loaded between requests; a cold model can take longer than one model call's time limit.

### Build and test locally

```powershell
mvn clean package
```

This compiles, runs the full test suite (1160 tests) and writes `target\mealmind.jar`. A quick check of the evaluation mode without Docker or a key (`2>$null` hides the session's log lines on standard error):

```powershell
'{"id":"1","input":"What is in my pantry?"}' | java -jar target\mealmind.jar --eval-session 2>$null
```

### Build the image

```powershell
powershell -ExecutionPolicy Bypass -File kuma\build-agent.ps1
```

This runs `mvn clean package -DskipTests`, copies `target\mealmind.jar` to `kuma\course-demo\my-agent.jar` and builds the image `java-agent-eval:course`. Rebuild after any change to the code, `requirement.md` or the Python files. On macOS or Linux: `kuma/kuma.sh build`.

### Warm up Ollama

Send one tiny request so the model is loaded before the first evaluated request:

```powershell
Invoke-RestMethod http://localhost:11434/api/generate -Method Post -Body '{"model":"llama3","prompt":"Say OK.","stream":false}'
```

### Local preflight (no KUMA key)

```powershell
powershell -ExecutionPolicy Bypass -File kuma\run-preflight.ps1
```

It runs `preflight.py` in the container: several requests in one Java session, no hosted Case and no Judge. Set `PREFLIGHT_INPUTS` to a JSON array of 1 to 10 requests to use your own; the default is a five-step check whose later steps depend on the earlier ones. Do not set `PREFLIGHT_MOCK_MODEL`: the template's mock model only understands the calculator example. A successful run ends with `Preflight: execution PASS; N Inputs in one Java session`. On macOS or Linux: `kuma/kuma.sh preflight`.

### Official evaluation

```powershell
powershell -ExecutionPolicy Bypass -File kuma\run-eval.ps1
```

The script asks for the KUMA key with a hidden prompt, passes it to `docker run` by variable name only (`-e KUMA_API_KEY`), sets `KUMA_MAX_STEPS` (default 3, from 1 to 10) and removes the key from the environment afterwards. KUMA generates the Case and judges the answers; this uses credit. On macOS or Linux: `kuma/kuma.sh eval`.

### Model settings and the Ollama address

The scripts pass these variables to the container; each can be overridden by setting it in the terminal first:

| Variable | Default |
|---|---|
| `LLM_PROVIDER` | `ollama` |
| `LLM_MODEL` | `llama3` |
| `OLLAMA_BASE_URL` | `http://host.docker.internal:11434` (Ollama on the host, seen from inside the container) |
| `LLM_TIMEOUT_SECONDS` | `60` |

The scripts add `--add-host host.docker.internal:host-gateway`, so the same address also works on Linux. Inside the container, `localhost` is the container itself, not your computer.

### Replay the Cases locally (no KUMA key)

```powershell
powershell -ExecutionPolicy Bypass -File kuma\replay-cases.ps1 -Label after -CompareWithKuma
```

This replays the prompts of the official Cases against `target\mealmind.jar` with local Ollama, one `--eval-session` process per Case, and saves the answers under `Stage3\evidence\replay\<label>\`. It needs no key, no Docker and no hosted Judge. `-CompareWithKuma` also writes `kuma-comparison.md`, which compares each answer with the official one. `-IncludeRetests` adds the official retests (Case 11 is retest 01, Case 12 is retest 02), and `-Only 12` replays only the listed Cases. Build the jar first and start Ollama; the tool warms `llama3` itself.

### Results

Runs are saved in `kuma\course-demo\results\` (git-ignored): `run_<id>-case.json` (the generated Case), `run_<id>.json` (the Judge report) and `.kuma/` (saved inputs, submissions and evidence). These raw files are not redacted.

### Report, reviews and evidence

- Report: [`Stage3/stage3-report.md`](Stage3/stage3-report.md), built to `Stage3/stage3-report.docx` and `.pdf` with `python tools/build-report.py Stage3/stage3-report.md`.
- Reviews of the ten Cases and the two retests: [`Stage3/reviews/`](Stage3/reviews/).
- Copies of each official run (Case file, Judge report, one submission per Input; scanned for secrets, nothing needed redacting, so copied unchanged): [`Stage3/evidence/runs/`](Stage3/evidence/runs/) (`case-01` to `case-10`, `retest-01`, `retest-02`); the layout and redaction rules are in [`Stage3/evidence/README.md`](Stage3/evidence/README.md).
- Local replays before and after the fixes: [`Stage3/evidence/replay/`](Stage3/evidence/replay/).

### Redaction rule

Never commit or paste a KUMA key, an LLM key, `.env` contents or OTLP header values. Copy only redacted files to `Stage3/evidence/`, and check screenshots for keys before adding them. The scripts never print a key; values are passed to Docker by variable name only.
