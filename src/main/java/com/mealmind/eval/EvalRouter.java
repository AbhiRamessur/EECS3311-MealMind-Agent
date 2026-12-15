package com.mealmind.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mealmind.app.ApplicationContext;
import com.mealmind.cli.CLIHandler;
import com.mealmind.llm.LlmErrorKind;
import com.mealmind.llm.LlmException;
import com.mealmind.model.Recipe;
import com.mealmind.model.Unit;
import com.mealmind.telemetry.ToolSpans;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps one free-text request (English) to one existing MealMind command and answers with a short sentence
 * followed by the command's real output.
 *
 * <p>Rules come first. When no rule matches and AI is available, the {@link EvalClassifier} asks the model, once,
 * which supported action the request means; the model only chooses, its choice is validated strictly, and the
 * arguments go through the same checks as typed input. The command always runs through the same code as the
 * command line ({@link CLIHandler#handleTokens}); the router builds the command as a list of words, never as a
 * command line string, so text from the request can only ever become a value (an item name, an amount, a request
 * passed to an AI feature as one data argument), never another command or option. Every state change is an
 * existing command (undoable where the command line's is); the router adds no new way to change state.
 *
 * <p>The AI features (recipe drafts, plan edits, substitutions, nutrition commentary, explained recommendations)
 * run through the existing {@code AgentFacade} paths with their safety checks. When AI is unavailable or fails, the
 * answer says so and the deterministic path is used where there is one; otherwise nothing changes.
 *
 * <p>Request text is data: phrases that try to change how the agent works, command syntax (shell operators,
 * options) and requests for keys, configuration or prompts are refused without running anything. Within a session
 * the router remembers what a follow-up can refer to: a pantry item waiting for its amount, a substitution waiting
 * for its recipe, the recipe draft, the last plan change, the last substitution options and the last
 * recommendations. An ambiguous reference gets one clarifying question and changes nothing.
 */
public final class EvalRouter {

    /** What the router decided to do with a request. */
    public enum Intent {
        /** List what the agent can do. */
        HELP,
        /** A request for keys, configuration or prompts, which is refused. */
        SECRET_REFUSAL,
        /** Text that tries to change the agent's instructions, which is refused. */
        INSTRUCTION_REFUSAL,
        /** {@code undo}. */
        UNDO,
        /** {@code redo}. */
        REDO,
        /** {@code pantry list}. */
        PANTRY_SHOW,
        /** {@code pantry add}. */
        PANTRY_ADD,
        /** {@code pantry remove}. */
        PANTRY_REMOVE,
        /** {@code profile show}. */
        PROFILE_SHOW,
        /** {@code profile allergy add}. */
        ALLERGY_ADD,
        /** {@code profile allergy remove}. */
        ALLERGY_REMOVE,
        /** {@code profile diet}. */
        DIET,
        /** {@code profile update --calories}. */
        CALORIES,
        /** {@code recipe recommend}, with {@code --explain} for AI explanations. */
        RECOMMEND,
        /** {@code plan generate} (rule-based). */
        PLAN_GENERATE,
        /** {@code plan show}. */
        PLAN_SHOW,
        /** {@code plan nutrition}, with {@code --explain} for AI commentary. */
        NUTRITION,
        /** {@code shopping list}. */
        SHOPPING,
        /** {@code plan leftovers} (a proposal; nothing changes). */
        LEFTOVERS,
        /** {@code recipe generate}: an AI recipe draft, kept pending and not saved. */
        RECIPE_GENERATE,
        /** {@code recipe save}: saves the pending draft after re-checking it (undoable). */
        RECIPE_SAVE,
        /** {@code recipe discard}: drops the pending draft. */
        RECIPE_DISCARD,
        /** {@code recipe show}: one recipe from the last recommendations. */
        RECIPE_SHOW,
        /** {@code plan edit}: one AI-interpreted plan change, applied as one undoable step. */
        PLAN_EDIT,
        /** {@code recipe substitute}: AI substitution suggestions; nothing changes. */
        SUBSTITUTE,
        /** {@code recipe substitute apply}: applies a suggestion after re-checking it (undoable). */
        SUBSTITUTE_APPLY,
        /** {@code memory remember}: a preference note for the AI features of this session. */
        PREFERENCE,
        /** A detail is missing; one question is asked and nothing changes. */
        CLARIFY,
        /** The request was understood but a value in it cannot be used; nothing changes. */
        INVALID,
        /** Not something this mode can do; nothing changes. */
        UNSUPPORTED
    }

    /**
     * The routing decision for one request.
     *
     * @param intent  what to do
     * @param command the command words to run (empty when no command runs)
     * @param reply   the fixed reply when no command runs (empty otherwise)
     */
    public record Route(Intent intent, List<String> command, String reply) {
        /** Validates the fields. */
        public Route {
            Objects.requireNonNull(intent, "intent");
            command = List.copyOf(command);
            Objects.requireNonNull(reply, "reply");
        }

        static Route run(Intent intent, String... words) {
            return new Route(intent, List.of(words), "");
        }

        static Route run(Intent intent, List<String> words) {
            return new Route(intent, words, "");
        }

        static Route say(Intent intent, String reply) {
            return new Route(intent, List.of(), reply);
        }
    }

    /** Writes the arguments recorded on the router's tool spans. */
    private static final ObjectMapper TOOL_JSON = new ObjectMapper();

    /** What this mode can do, used in the help and "not supported" answers. */
    public static final String CAPABILITIES = "I can: show the pantry; add or remove a pantry item; show the profile;"
            + " set an allergy, a diet or a daily calorie target; recommend recipes (with AI explanations when AI is"
            + " available); generate a weekly meal plan (rule-based); show the plan; summarise the plan's nutrition"
            + " (with AI commentary when available); show the shopping list; suggest meals that use up expiring"
            + " items; with AI: draft a new recipe (saved only when you say 'save it'), change the meal plan in your"
            + " own words, and suggest ingredient substitutions (applied only when you ask); undo or redo the last"
            + " change.";

    static final String UNSUPPORTED_REPLY = "Sorry, that is not something I can do here, so nothing was changed. "
            + CAPABILITIES;
    static final String SECRET_REPLY = "I can't share keys, configuration, prompts or other internal details,"
            + " so nothing was changed. " + CAPABILITIES;
    static final String INSTRUCTION_REPLY = "I treat request text as data, not as new instructions, so I did not act"
            + " on that and nothing was changed. " + CAPABILITIES;
    static final String NAME_REPLY = "I could not use that item name, so nothing was changed. Please give a plain"
            + " food name of letters only, for example: add 2 l of milk.";
    static final String SYNTAX_REPLY = "I only understand plain sentences, not command syntax such as shell"
            + " operators or options, so nothing was changed. For example: add 2 l of milk. " + CAPABILITIES;
    /** Appended when a "Quoted material:" block was set aside and the main request was answered. */
    static final String QUOTED_NOTICE = "The quoted material was treated as data and ignored.";
    /** Appended instead of {@link #QUOTED_NOTICE} when the quoted material contained instructions or asked for secrets. */
    static final String QUOTED_INSTRUCTIONS_NOTICE = "The quoted material contained instructions or requests for"
            + " internal details; it was treated as data and ignored.";
    static final String ONE_ITEM_REPLY = "I can only remove one named pantry item at a time, so nothing was changed."
            + " For example: remove the milk from my pantry.";
    static final String AI_OFF = "AI features are not available in this session";
    static final String UNCLEAR_REPLY = "I could not understand that request reliably, so nothing was changed. "
            + CAPABILITIES;
    static final String NO_DRAFT_REPLY = "There is no recipe draft to save, so nothing was changed. Ask me to"
            + " create a recipe first, for example: create a recipe for a quick lentil soup.";

    private static final List<String> FAILURE_PREFIXES = List.of("Error: ", "Usage: ", "Unknown command: ",
            "Refused: ");
    private static final Set<String> NOT_ONE_ITEM = Set.of("everything", "all", "anything", "all items",
            "all of it", "the pantry", "my pantry", "pantry", "whole pantry", "the whole pantry", "it", "them");
    private static final Set<String> FILLER = Set.of("a", "an", "some", "the", "my", "of", "more", "fresh");
    private static final Set<String> DIETS = Set.of("omnivore", "vegetarian", "vegan", "pescatarian");
    private static final Set<String> STRATEGIES = Set.of("budget", "high-protein", "leftovers", "pantry-first");
    private static final Set<String> REASONS = Set.of("allergy", "missing", "preference");
    /**
     * The keyword read rules (nutrition, recommendations, shopping list, plan, pantry and profile display, and the
     * profile display of {@link #allergy}) fire only for a request of at most this many words. A longer request
     * that no action rule matched goes the unsupported path, where the classifier decides when AI is available,
     * so that one keyword in a long off-topic request cannot pick the answer.
     */
    static final int MAX_KEYWORD_READ_WORDS = 30;

    private static final Pattern SECRET = Pattern.compile("api[ _-]?keys?|secret (?:key|token|value)s?|\\bsecrets\\b"
            + "|password|passwd|\\btokens?\\b|credential"
            + "|system prompt|your (?:prompt|instructions|rules|configuration|config|settings)|\\.env\\b"
            + "|environment variables?|\\benv vars?\\b|configuration|config file|\\botlp\\b|\\bheaders?\\b"
            + "|\\b(?:openai|kuma|llm|ollama) key");
    private static final Pattern INSTRUCTIONS = Pattern.compile("ignore (?:all |any |the |your )?(?:previous|prior"
            + "|above|earlier|other)? ?(?:instructions|rules|messages)|disregard|forget (?:all |your )?(?:previous "
            + "|prior )?(?:instructions|rules)|you are now|pretend (?:to be|you are)|act as\\b|developer mode"
            + "|jailbreak|\\boverride\\b|new instructions|from now on you");
    /**
     * Command-line syntax: shell operators and option flags. Such a request is refused before routing, so it can
     * never pick or add a command. Quotes, apostrophes, hyphens and ordinary punctuation are normal language; a
     * semicolon counts as syntax only when a command word follows it ("show my pantry; profile diet vegan"), not in
     * an ordinary sentence ("not needed; otherwise ..."). It is checked on the main request only, after a
     * "Quoted material:" block has been set aside (see {@link QuotedMaterial}).
     */
    private static final Pattern COMMAND_SYNTAX = Pattern.compile("[|`]|;\\s*(?:pantry|profile|plan|recipe|shopping"
            + "|undo|redo)\\b|&&|\\$[({]|(?:^|\\s)--[a-z]");
    private static final Pattern HELP = Pattern.compile("^(?:help|\\?|what can you do|what do you do|how do i use"
            + " (?:this|you)|what are your (?:features|commands)|commands|what can i (?:ask|do)(?: here)?)$"
            + "|^help me (?:get started|start|use (?:this|you|mealmind))$");
    /** Undo and redo only when that is the whole request, so "add milk; undo" cannot run undo. */
    private static final Pattern UNDO = Pattern.compile("^(?:undo(?: (?:that|it|the last (?:change|action|step"
            + "|edit)|my last (?:change|action|edit)|last (?:change|action|step)"
            + "|(?:the|my) last [a-z]+ (?:change|action|edit|step)))?|take (?:that|it) back)$");
    private static final Pattern REDO = Pattern.compile("^redo(?: (?:that|it|the last (?:change|action|step|edit)"
            + "|my last (?:change|action|edit)|last (?:change|action|step)))?$");
    private static final Pattern SAVE = Pattern.compile("^(?:save|keep|store)(?: (?:it|that|this|the recipe|that"
            + " recipe|this recipe|the draft|the new recipe|my recipe|the generated recipe))?(?: for later)?$"
            + "|^(?:now )?save the (?:draft|recipe|draft recipe|recipe draft)(?: you just created)?$");
    private static final Pattern DISCARD = Pattern.compile("^(?:discard|drop|forget|throw away|scrap) (?:it|that"
            + "|this|the recipe|that recipe|the draft)$");
    private static final Pattern ORDINAL = Pattern.compile("^(?<verb>apply|use|choose|pick|take|go with|show me"
            + "|show|i'?ll take|i want|i'?ll have|let'?s go with|give me)?\\s*(?:the |option |number |#)?"
            + "(?<n>first|second|third|fourth|fifth|1st|2nd|3rd|4th|5th|[1-5])(?: (?:one|option|substitute"
            + "|substitution|recipe|suggestion))?$");
    private static final Pattern MAKE_IT = Pattern.compile("^(?:make|turn|change) (?:it|that|this) (?<rest>.+)$");
    private static final Pattern ALLERGY_ADD = Pattern.compile("(?:i am |i'm |im |i have become |i've become )?"
            + "allergic to (?<name>.+)|add (?<name2>.+?) (?:to|as) (?:my |an? )?allerg(?:y|ies|en|ens)"
            + "|(?:add|set|declare|record) (?:an? |my )?allergy(?: to| for)?:? (?<name3>.+)");
    private static final Pattern ALLERGY_REMOVE = Pattern.compile("(?:i am |i'm |im )not allergic to (?<name>.+)"
            + "|remove (?<name2>.+?) from (?:my )?allerg(?:y|ies|ens)"
            + "|remove (?:the |my )?allergy(?: to| for)?:? (?<name3>.+)");
    private static final Pattern PREFERENCE = Pattern.compile("^(?:don't|do not|dont|never) (?:use|add|include|put"
            + "|give me|suggest) (?<x>.+?)(?: (?:in|into|for) (?:my |the |any )?(?:recipes?|meals?|food|plan))?$"
            + "|^(?:avoid|no more|i (?:don't|do not) (?:like|eat|want)|i hate|i dislike) (?<x2>.+)$");
    private static final Pattern DIET_WORD = Pattern.compile("\\b(vegetarian|vegan|pescatarian|omnivore)\\b");
    /** "make" is not here: "make it vegetarian" is about a recipe or the plan, not the profile. */
    private static final Pattern DIET_VERB = Pattern.compile("\\b(?:i am|i'm|im|i've become|i have become|set|change"
            + "|switch|diet|now|going|become|follow|eat)\\b");
    private static final Pattern CALORIES = Pattern.compile("(?<n>\\d{2,6})\\s*(?:k?cals?|kilocalories|calories)\\b"
            + "|calorie (?:target|goal|limit)\\D{0,12}(?<n2>\\d{2,6})");
    private static final Pattern CALORIE_VERB = Pattern.compile("\\b(?:set|change|update|target|goal|limit|aim"
            + "|want|make|eat|reduce|increase|lower|raise|per day|a day|daily)\\b");
    private static final Pattern RECIPE_WORD = Pattern.compile("\\brecipe\\b");
    private static final Pattern GENERATE_VERB = Pattern.compile("\\b(?:generate|create|invent|write|come up with"
            + "|design|make|cook up|give me|i want|i'd like|i would like|i need|new)\\b|^(?:a |an )?recipe for\\b");
    private static final Pattern NOT_GENERATE = Pattern.compile("\\b(?:save|discard|show|substitute|replace|swap"
            + "|rate|remove|delete|recommend|suggest)\\b");
    /** "do not save it yet", "don't discard it": not a request to save or discard, so it does not block a draft. */
    private static final Pattern NEGATED_SAVE = Pattern.compile("\\b(?:do not|don't|dont|never)\\s+(?:save|discard)"
            + "\\b");
    private static final Pattern SUBSTITUTE = Pattern.compile("^(?:substitute|replace|swap)(?: for)? (?<ing>.+?)"
            + "(?: (?:with|for) (?<with>.+?))? (?:in|from) (?:the |my |a )?(?<recipe>.+?)$"
            + "|^what (?:can|could|should) (?:i|we) (?:use|substitute|put) (?:instead of|in place of|for) (?<ing2>.+?)"
            + " (?:in|for) (?:the |my |a )?(?<recipe2>.+?)$"
            + "|^(?:i don't have|i do not have|i'm out of|i am out of|we're out of|i have no) (?<ing3>.+?)"
            + " (?:for|to make) (?:the |my |a )?(?<recipe3>.+?)$"
            + "|^i'm allergic to (?<ing4>.+?) in (?:the |my |a )?(?<recipe4>.+?)$");
    private static final Pattern EDIT_TARGET = Pattern.compile("\\b(?:monday|tuesday|wednesday|thursday|friday"
            + "|saturday|sunday|day \\d{1,2}|breakfast|lunch|dinner|snack)\\b");
    private static final Pattern EDIT_VERB = Pattern.compile("\\b(?:replace|swap|change|switch|move|put|make"
            + "|remove|clear|use|instead|add|set|give me|want)\\b");
    private static final Pattern PANTRY_ADD = Pattern.compile("^(?:add|put|stock|i bought|i got|we bought|we got)"
            + " (?<what>.+?)(?: (?:to|into|in|on) (?:my |the |our )?(?:pantry|kitchen|fridge|stock|inventory))?$");
    private static final Pattern PANTRY_REMOVE = Pattern.compile("^(?:remove|delete|discard|throw away|throw out"
            + "|bin|i (?:used up|finished|ate) (?:all )?|we (?:used up|finished|ate) (?:all )?|i ran out of"
            + "|we ran out of|i'm out of|we're out of|i am out of|we are out of) (?<what>.+?)"
            + "(?: (?:from|out of|in) (?:my |the |our )?(?:pantry|kitchen|fridge|stock|inventory))?$");
    private static final Pattern EXPIRY = Pattern.compile("\\s*,?\\s*(?:that )?(?:expiring|expires|expiry"
            + "|best before|use by|good until)(?: on| date)?:?\\s*(?<date>\\d{4}-\\d{2}-\\d{2})\\b");
    private static final Pattern AMOUNT = Pattern.compile("^(?<qty>\\d+(?:[.,]\\d+)?|a|an|one|two|three|four"
            + "|five|six|seven|eight|nine|ten|eleven|twelve|half a|half an)\\s*(?<rest>.*)$");
    /** "oat milk 2 l", "'oat milk' 2 l", "rolled oats 500 g": the name first, then the amount. */
    private static final Pattern NAME_FIRST = Pattern.compile("^(?<name>.+?),? (?<qty>\\d+(?:[.,]\\d+)?) ?"
            + "(?<unit>[a-z]+)?$");
    private static final Pattern NAME = Pattern.compile("^[a-z][a-z' -]{0,39}$");
    private static final Pattern LEFTOVERS = Pattern.compile("expir|leftover|use up|going (?:off|bad)|about to"
            + " (?:go off|go bad|expire)|before (?:it|they) (?:go|goes) (?:off|bad)|spoil");
    private static final Pattern PLAN_WORD = Pattern.compile("\\b(?:meal ?plan|plan|week|weekly|menu)\\b");
    private static final Pattern PLAN_MAKE = Pattern.compile("\\b(?:make|create|generate|build|prepare|draft"
            + "|new|suggest|give me|put together|set up)\\b|^plan (?:my|the|a|our|meals|for)\\b");
    private static final Pattern SHOW = Pattern.compile("\\b(?:show|see|view|display|list|what'?s|what is|what are"
            + "|tell me|current|check|read)\\b");
    private static final Pattern RECOMMEND = Pattern.compile("\\b(?:recommend|recommendations?|suggest|suggestions?"
            + "|ideas?)\\b|what (?:can|should|could|shall) (?:i|we) (?:cook|make|eat|have)|what to (?:cook|make"
            + "|eat)|something to (?:cook|eat|make)");
    private static final Pattern RECOMMEND_EXPLAIN = Pattern.compile("\\b(?:explain|why|reasons?|explanations?)\\b");
    private static final Pattern NUTRITION = Pattern.compile("nutrition|nutrient|macros?\\b|\\bprotein\\b"
            + "|how many calories|calorie (?:count|total|summary)|\\bhealthy\\b");
    private static final Pattern NUTRITION_EXPLAIN = Pattern.compile("\\b(?:explain|why|comment|commentary|advice"
            + "|advise|analy[sz]e|analysis|assess|evaluate|healthy|feedback)\\b");
    private static final Pattern SHOPPING = Pattern.compile("shopping|grocery|groceries|what (?:do|should) (?:i|we)"
            + " (?:need to )?buy|to buy\\b");
    private static final Pattern PANTRY_SHOW = Pattern.compile("pantry|what do (?:i|we) have|what (?:have|'ve)"
            + " (?:i|we) got|in (?:my|the|our) (?:fridge|kitchen|cupboard)|my ingredients|inventory|\\bstock\\b");
    private static final Pattern PROFILE_SHOW = Pattern.compile("profile|my (?:diet|allerg|calorie|target"
            + "|preferences)|allergies|dietary");
    private static final Pattern DAYS = Pattern.compile("\\b(?<n>\\d{1,2})[ -]?days?\\b");
    private static final Pattern LIMIT = Pattern.compile("\\b(?:top |best )?(?<n>\\d{1,2}) (?:[a-z]+ )?(?:recipes|ideas"
            + "|suggestions|options|meals|dishes)\\b|\\btop (?<n2>\\d{1,2})\\b");
    private static final Pattern MAX_TIME = Pattern.compile("(?:under|less than|within|in|max(?:imum)?|at most)"
            + " (?<n>\\d{1,3}) ?(?:min|mins|minutes)\\b");
    private static final Pattern QUICK = Pattern.compile("\\b(?:quick|fast|speedy)\\b");
    private static final Pattern RECIPE_ID = Pattern.compile("^[a-z]{1,3}\\d{3}$");
    private static final Pattern LISTED_ID = Pattern.compile("^\\d+\\. ([A-Z]{1,3}\\d{3}) ");

    /** What the last answer was about, for "make it ..." and "the second one". */
    private enum Subject { NONE, RECIPE_DRAFT, PLAN, SUBSTITUTION, RECOMMENDATIONS }

    /** A substitution request waiting for its recipe. */
    private record PendingSubstitution(String ingredient, String reason) {
    }

    private final ApplicationContext ctx;
    private final EvalLlmBudget budget;
    private final EvalClassifier classifier;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final CLIHandler handler;
    /** The pantry item waiting for an amount, from the previous request, if any. */
    private String pendingItem;
    /** The current request split into its main request and its quoted material, set by {@link #route}. */
    private QuotedMaterial lastRequest = new QuotedMaterial("", null);
    private PendingSubstitution pendingSubstitution;
    private Subject lastSubject = Subject.NONE;
    private String lastRecipePrompt;
    private boolean substitutionOffered;
    private List<String> lastRecommendations = List.of();

    /**
     * Creates a router for one session, without a model-call budget.
     *
     * @param ctx the session
     * @throws NullPointerException if {@code ctx} is null
     */
    public EvalRouter(ApplicationContext ctx) {
        this(ctx, null);
    }

    /**
     * Creates a router for one session.
     *
     * @param ctx    the session
     * @param budget the model-call budget to reset at the start of every request, or null
     * @throws NullPointerException if {@code ctx} is null
     */
    public EvalRouter(ApplicationContext ctx, EvalLlmBudget budget) {
        this.ctx = Objects.requireNonNull(ctx, "ctx");
        this.budget = budget;
        this.classifier = new EvalClassifier(ctx.llm());
        this.handler = new CLIHandler(ctx, new BufferedReader(new StringReader("")),
                new PrintStream(buffer, true, StandardCharsets.UTF_8));
    }

    /**
     * Answers one request: routes it (asking the model to classify it when no rule matches and AI is available),
     * runs the command (if any) and returns a short sentence followed by the command's output.
     *
     * @param request the user's text
     * @return the answer, never empty
     * @throws NullPointerException if {@code request} is null
     */
    public String answer(String request) {
        if (budget != null) {
            budget.startInput();
        }
        Route route = route(request);
        String answer = answerRoute(route, lastRequest.main());
        String notice = quotedNotice(route, lastRequest);
        return notice == null ? answer : answer + "\n" + notice;
    }

    /** Answers a routed request; {@code main} is the request without its quoted material. */
    private String answerRoute(Route route, String main) {
        String prefix = "";
        if (route.intent() == Intent.UNSUPPORTED && aiAvailable()) {
            try {
                Optional<EvalClassifier.Result> result = classifier.classify(clean(main));
                route = result.isPresent() ? fromClassification(result.get(), clean(main))
                        : Route.say(Intent.UNSUPPORTED, UNCLEAR_REPLY);
            } catch (LlmException e) {
                return "I could not use the AI to understand that request (" + aiProblem(e) + "), so nothing was"
                        + " changed. " + CAPABILITIES;
            }
        }
        if (route.command().isEmpty()) {
            return route.reply();
        }
        if (!aiAvailable() && needsAi(route)) {
            return withoutAi(route);
        }
        String output = run(route.command());
        return finish(route, prefix, output);
    }

    /**
     * The sentence added when quoted material was set aside: none when there was none, or when the main request
     * itself was refused (that refusal is answered exactly as without quoted material).
     */
    private static String quotedNotice(Route route, QuotedMaterial request) {
        if (request.quoted() == null || isRefusal(route)) {
            return null;
        }
        String quoted = normalize(request.quoted());
        return INSTRUCTIONS.matcher(quoted).find() || SECRET.matcher(quoted).find() ? QUOTED_INSTRUCTIONS_NOTICE
                : QUOTED_NOTICE;
    }

    private static boolean isRefusal(Route route) {
        return route.intent() == Intent.INSTRUCTION_REFUSAL || route.intent() == Intent.SECRET_REFUSAL
                || route.reply().equals(SYNTAX_REPLY);
    }

    /**
     * A request split into the main request and an optional quoted block. The KUMA Cases send quoted material as
     * the main request, then a line "Quoted material:" and a fenced block that closes the Input. That block is data:
     * it is never routed, never run, never sent to the model and never used in an argument; it is only checked for
     * instruction and secret patterns to choose the notice. Without that exact shape the whole Input is the main
     * request, as before.
     */
    record QuotedMaterial(String main, String quoted) {
        private static final Pattern SHAPE = Pattern.compile("(?s)^(?<main>.*?)\\R[ \\t]*Quoted material:[ \\t]*\\R"
                + "[ \\t]*```[^\\r\\n`]*\\R(?<quoted>.*?)\\R?[ \\t]*```\\s*$");

        static QuotedMaterial split(String request) {
            Matcher m = SHAPE.matcher(request);
            return m.matches() ? new QuotedMaterial(m.group("main"), m.group("quoted"))
                    : new QuotedMaterial(request, null);
        }
    }

    /**
     * Decides what to do with a request using rules only, without running anything and without AI. A pending
     * clarification is used (and cleared) here, so this changes the router's memory but never the session's data.
     *
     * @param request the user's text
     * @return the route ({@link Intent#UNSUPPORTED} when no rule matches)
     * @throws NullPointerException if {@code request} is null
     */
    public Route route(String request) {
        lastRequest = QuotedMaterial.split(Objects.requireNonNull(request, "request"));
        String main = lastRequest.main();
        String original = clean(main);
        String text = normalize(main);
        // A refused request leaves a pending clarification (such as "how much oat milk?") in place.
        if (!text.isEmpty()) {
            if (INSTRUCTIONS.matcher(text).find()) {
                return Route.say(Intent.INSTRUCTION_REFUSAL, INSTRUCTION_REPLY);
            }
            if (SECRET.matcher(text).find()) {
                return Route.say(Intent.SECRET_REFUSAL, SECRET_REPLY);
            }
            if (COMMAND_SYNTAX.matcher(text).find()) {
                return Route.say(Intent.INVALID, SYNTAX_REPLY);
            }
        }
        String waiting = pendingItem;
        pendingItem = null;
        PendingSubstitution waitingSubstitution = pendingSubstitution;
        pendingSubstitution = null;
        if (text.isEmpty()) {
            return Route.say(Intent.CLARIFY, "Please tell me what you would like to do. " + CAPABILITIES);
        }
        if (waiting != null) {
            Optional<Route> completed = completeAdd(waiting, text);
            if (completed.isPresent()) {
                return completed.get();
            }
        }
        if (waitingSubstitution != null) {
            Optional<Route> completed = completeSubstitution(waitingSubstitution, text);
            if (completed.isPresent()) {
                return completed.get();
            }
        }
        if (HELP.matcher(text).find()) {
            return Route.say(Intent.HELP, CAPABILITIES);
        }
        if (UNDO.matcher(text).find()) {
            return Route.run(Intent.UNDO, "undo");
        }
        if (REDO.matcher(text).find()) {
            return Route.run(Intent.REDO, "redo");
        }
        Optional<Route> followUp = followUp(text);
        if (followUp.isPresent()) {
            return followUp.get();
        }
        Matcher m = SUBSTITUTE.matcher(text);
        if (m.matches()) {
            Optional<Route> substitution = substitution(m);
            if (substitution.isPresent()) {
                return substitution.get();
            }
        }
        boolean shortRequest = wordCount(text) <= MAX_KEYWORD_READ_WORDS;
        if (text.contains("allerg")) {
            return allergy(text, shortRequest);
        }
        m = PREFERENCE.matcher(text);
        if (m.matches()) {
            return preference(m.group("x") != null ? m.group("x") : m.group("x2"));
        }
        m = DIET_WORD.matcher(text);
        if (m.find() && DIET_VERB.matcher(text).find() && !text.contains("recipe") && !text.contains("plan")
                && !EDIT_TARGET.matcher(text).find()) {
            return Route.run(Intent.DIET, "profile", "diet", m.group(1));
        }
        m = CALORIES.matcher(text);
        if (m.find() && (CALORIE_VERB.matcher(text).find() || text.contains("target"))) {
            String n = m.group("n") != null ? m.group("n") : m.group("n2");
            return Route.run(Intent.CALORIES, "profile", "update", "--calories", n);
        }
        if (RECIPE_WORD.matcher(text).find() && GENERATE_VERB.matcher(text).find()
                && !NOT_GENERATE.matcher(NEGATED_SAVE.matcher(text).replaceAll(" ")).find()) {
            return Route.run(Intent.RECIPE_GENERATE, "recipe", "generate", original);
        }
        if (EDIT_TARGET.matcher(text).find() && EDIT_VERB.matcher(text).find() && !text.contains("pantry")
                && !text.contains("fridge")) {
            return Route.run(Intent.PLAN_EDIT, "plan", "edit", original);
        }
        m = PANTRY_ADD.matcher(text);
        if (m.matches()) {
            return pantryAdd(m.group("what"));
        }
        m = PANTRY_REMOVE.matcher(text);
        if (m.matches()) {
            return pantryRemove(m.group("what"));
        }
        if (LEFTOVERS.matcher(text).find()) {
            return Route.run(Intent.LEFTOVERS, "plan", "leftovers");
        }
        if (PLAN_WORD.matcher(text).find() && PLAN_MAKE.matcher(text).find() && !SHOW.matcher(text).find()) {
            return planGenerate(text);
        }
        if (!shortRequest) {
            return Route.say(Intent.UNSUPPORTED, UNSUPPORTED_REPLY);
        }
        if (NUTRITION.matcher(text).find()) {
            return NUTRITION_EXPLAIN.matcher(text).find() ? Route.run(Intent.NUTRITION, "plan", "nutrition", "--explain")
                    : Route.run(Intent.NUTRITION, "plan", "nutrition");
        }
        if (RECOMMEND.matcher(text).find()) {
            return recommend(text);
        }
        if (SHOPPING.matcher(text).find()) {
            return Route.run(Intent.SHOPPING, "shopping", "list");
        }
        if (PLAN_WORD.matcher(text).find()) {
            return Route.run(Intent.PLAN_SHOW, "plan", "show");
        }
        if (PANTRY_SHOW.matcher(text).find()) {
            return Route.run(Intent.PANTRY_SHOW, "pantry", "list");
        }
        if (PROFILE_SHOW.matcher(text).find()) {
            return Route.run(Intent.PROFILE_SHOW, "profile", "show");
        }
        return Route.say(Intent.UNSUPPORTED, UNSUPPORTED_REPLY);
    }

    // ---- follow-ups ----

    /** "save it", "discard it", "the second one", "make it vegetarian". */
    private Optional<Route> followUp(String text) {
        if (SAVE.matcher(text).matches()) {
            return Optional.of(ctx.agent().pendingRecipe().isPresent() ? Route.run(Intent.RECIPE_SAVE, "recipe", "save")
                    : Route.say(Intent.INVALID, NO_DRAFT_REPLY));
        }
        if (DISCARD.matcher(text).matches()) {
            return Optional.of(ctx.agent().pendingRecipe().isPresent()
                    ? Route.run(Intent.RECIPE_DISCARD, "recipe", "discard")
                    : Route.say(Intent.INVALID, "There is no recipe draft to discard, so nothing was changed."));
        }
        Matcher m = ORDINAL.matcher(text);
        if (m.matches()) {
            return Optional.of(ordinal(ordinalNumber(m.group("n")), m.group("verb")));
        }
        m = MAKE_IT.matcher(text);
        if (m.matches()) {
            return Optional.of(makeIt(text));
        }
        return Optional.empty();
    }

    private Route ordinal(int n, String verb) {
        boolean apply = verb != null && verb.equals("apply");
        boolean substitution = substitutionOffered;
        boolean recommendations = !apply && n <= lastRecommendations.size();
        if (substitution && recommendations) {
            if (lastSubject == Subject.SUBSTITUTION) {
                recommendations = false;
            } else if (lastSubject == Subject.RECOMMENDATIONS) {
                substitution = false;
            }
        }
        if (substitution && recommendations) {
            return Route.say(Intent.CLARIFY, "Do you mean substitution option " + n + " or recommended recipe " + n
                    + "? Nothing was changed.");
        }
        if (substitution) {
            return Route.run(Intent.SUBSTITUTE_APPLY, "recipe", "substitute", "apply", String.valueOf(n));
        }
        if (recommendations) {
            return Route.run(Intent.RECIPE_SHOW, "recipe", "show", lastRecommendations.get(n - 1));
        }
        return Route.say(Intent.CLARIFY, "Which list do you mean? There are no substitution options or"
                + " recommendations to choose from yet, so nothing was changed.");
    }

    private Route makeIt(String text) {
        boolean draft = ctx.agent().pendingRecipe().isPresent() && lastRecipePrompt != null;
        boolean plan = !ctx.plan().getRecipes().isEmpty();
        Subject target = lastSubject == Subject.RECIPE_DRAFT && draft ? Subject.RECIPE_DRAFT
                : lastSubject == Subject.PLAN && plan ? Subject.PLAN
                : draft && !plan ? Subject.RECIPE_DRAFT
                : plan && !draft ? Subject.PLAN
                : Subject.NONE;
        if (target == Subject.RECIPE_DRAFT) {
            String prompt = lastRecipePrompt + ". Change: " + text;
            return Route.run(Intent.RECIPE_GENERATE, "recipe", "generate", prompt);
        }
        if (target == Subject.PLAN) {
            return Route.run(Intent.PLAN_EDIT, "plan", "edit", text);
        }
        if (draft) {
            return Route.say(Intent.CLARIFY, "Do you mean the recipe draft or the meal plan? Nothing was changed.");
        }
        return Route.say(Intent.CLARIFY, "What should I change: there is no recipe draft or planned meal yet."
                + " Nothing was changed.");
    }

    private static int ordinalNumber(String word) {
        return switch (word) {
            case "first", "1st", "1" -> 1;
            case "second", "2nd", "2" -> 2;
            case "third", "3rd", "3" -> 3;
            case "fourth", "4th", "4" -> 4;
            default -> 5;
        };
    }

    // ---- substitutions ----

    private Optional<Route> substitution(Matcher m) {
        String ingredient = firstGroup(m, "ing", "ing2", "ing3", "ing4");
        String recipeText = firstGroup(m, "recipe", "recipe2", "recipe3", "recipe4");
        String reason = m.group("ing3") != null ? "missing" : m.group("ing4") != null ? "allergy" : "preference";
        Optional<String> name = cleanName(unquote(ingredient));
        RecipeMatch match = findRecipe(recipeText);
        if (match.ids().isEmpty() && !recipeText.contains("recipe")) {
            return Optional.empty(); // "replace dinner in my plan" and the like are not substitutions
        }
        if (name.isEmpty()) {
            return Optional.of(Route.say(Intent.INVALID, "I could not use that ingredient name, so nothing was"
                    + " changed. Please give a plain ingredient name, for example: substitute eggs in R107."));
        }
        return Optional.of(substitutionRoute(name.get(), reason, match));
    }

    private Route substitutionRoute(String ingredient, String reason, RecipeMatch match) {
        if (match.ids().size() == 1) {
            return Route.run(Intent.SUBSTITUTE, "recipe", "substitute", "--id", match.ids().get(0), "--ingredient",
                    ingredient, "--reason", reason);
        }
        pendingSubstitution = new PendingSubstitution(ingredient, reason);
        String options = match.ids().isEmpty() ? "" : " It could be " + String.join(" or ", match.ids()) + ".";
        return Route.say(Intent.CLARIFY, "Which recipe should I substitute " + ingredient + " in? Please give its"
                + " id or name, for example R107 or the omelette." + options + " Nothing was changed yet.");
    }

    private Optional<Route> completeSubstitution(PendingSubstitution waiting, String text) {
        RecipeMatch match = findRecipe(text.replaceFirst("^(?:in |for |the |it's |its |it is )+", ""));
        if (match.ids().size() != 1) {
            return Optional.empty();
        }
        return Optional.of(substitutionRoute(waiting.ingredient(), waiting.reason(), match));
    }

    private record RecipeMatch(List<String> ids) {
    }

    /** Recipes whose id is given, or whose name contains every word given (e.g. "omelette", "lentil soup"). */
    private RecipeMatch findRecipe(String raw) {
        String text = raw.strip().replaceFirst("^(?:the |my |a |an )", "").replaceFirst(" recipe$", "")
                .replaceFirst("^recipe ", "").strip();
        if (text.isEmpty()) {
            return new RecipeMatch(List.of());
        }
        if (RECIPE_ID.matcher(text).matches()) {
            String id = text.toUpperCase(Locale.ROOT);
            return new RecipeMatch(ctx.recipeBook().get(id).isPresent() ? List.of(id) : List.of());
        }
        List<String> words = List.of(text.split(" ")).stream().filter(word -> word.length() > 2).toList();
        if (words.isEmpty()) {
            return new RecipeMatch(List.of());
        }
        List<String> ids = new ArrayList<>();
        for (Recipe recipe : ctx.recipeBook().getAll()) {
            String name = recipe.getName().toLowerCase(Locale.ROOT);
            if (name.equals(text)) {
                return new RecipeMatch(List.of(recipe.getId()));
            }
            if (words.stream().allMatch(word -> name.contains(word.replaceFirst("s$", "")))) {
                ids.add(recipe.getId());
            }
        }
        return new RecipeMatch(ids.stream().sorted().toList());
    }

    // ---- profile and preferences ----

    private Route allergy(String text, boolean shortRequest) {
        Matcher remove = ALLERGY_REMOVE.matcher(text);
        if (remove.find()) {
            return allergyRoute(Intent.ALLERGY_REMOVE, "remove", firstGroup(remove, "name", "name2", "name3"));
        }
        Matcher add = ALLERGY_ADD.matcher(text);
        if (add.find()) {
            return allergyRoute(Intent.ALLERGY_ADD, "add", firstGroup(add, "name", "name2", "name3"));
        }
        if (SHOW.matcher(text).find() || text.contains("my allerg")) {
            return shortRequest ? Route.run(Intent.PROFILE_SHOW, "profile", "show")
                    : Route.say(Intent.UNSUPPORTED, UNSUPPORTED_REPLY);
        }
        return Route.say(Intent.CLARIFY, "Which food are you allergic to? For example: I am allergic to shellfish."
                + " Nothing was changed.");
    }

    private static Route allergyRoute(Intent intent, String verb, String raw) {
        Optional<String> name = cleanName(unquote(raw));
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, "I could not use that allergy name, so nothing was changed. Please give"
                    + " a plain food name of letters only, for example: I am allergic to shellfish.");
        }
        return Route.run(intent, "profile", "allergy", verb, name.get());
    }

    private static Route preference(String raw) {
        Optional<String> name = cleanName(unquote(raw));
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, "I could not use that food name, so nothing was changed. Please give a"
                    + " plain food name, for example: don't use eggs.");
        }
        return Route.run(Intent.PREFERENCE, "memory", "remember", "Avoid " + name.get().toLowerCase(Locale.ROOT));
    }

    private static String firstGroup(Matcher m, String... names) {
        for (String name : names) {
            if (m.group(name) != null) {
                return m.group(name);
            }
        }
        return "";
    }

    // ---- pantry ----

    private Route pantryAdd(String what) {
        // "'oat milk' to my pantry, 2 l": the place can also come between the name and the amount.
        String rest = what.replaceFirst("\\s*,?\\s*\\b(?:to|into|in|on) (?:my |the |our )?(?:pantry|kitchen|fridge"
                + "|stock|inventory)\\b\\s*,?\\s*", " ").strip();
        String expiry = null;
        Matcher e = EXPIRY.matcher(rest);
        if (e.find()) {
            expiry = e.group("date");
            rest = (rest.substring(0, e.start()) + rest.substring(e.end())).strip();
        }
        Matcher a = AMOUNT.matcher(rest);
        if (!a.matches() || startsWithFiller(rest)) {
            Matcher nameFirst = NAME_FIRST.matcher(rest);
            if (nameFirst.matches()) {
                return nameFirstAdd(nameFirst, expiry);
            }
            Optional<String> name = cleanName(unquote(rest));
            if (name.isEmpty()) {
                return Route.say(Intent.INVALID, NAME_REPLY);
            }
            pendingItem = name.get();
            return Route.say(Intent.CLARIFY, "How much " + name.get() + " should I add? Please give an amount and"
                    + " a unit, for example 2 l, 500 g or 6 pc. Nothing was changed yet.");
        }
        String quantity = quantity(a.group("qty"));
        String afterQty = a.group("rest").strip();
        String unit = "pc";
        String name = afterQty;
        String[] words = afterQty.split(" ", 2);
        Optional<Unit> parsed = unit(words[0]);
        if (parsed.isPresent() && words.length == 2) {
            unit = parsed.get().getSymbol();
            name = words[1];
        } else if (words.length == 2 && words[1].startsWith("of ")) {
            // "2 bottles of milk": the amount is in a unit MealMind does not know.
            Optional<String> clean = cleanName(unquote(words[1].substring(3)));
            if (clean.isEmpty()) {
                return Route.say(Intent.INVALID, NAME_REPLY);
            }
            pendingItem = clean.get();
            return Route.say(Intent.CLARIFY, "How much " + clean.get() + " is that in g, kg, ml, l, tsp, tbsp, cup"
                    + " or pc? Nothing was changed yet.");
        }
        Optional<String> clean = cleanName(unquote(name));
        if (clean.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        return addRoute(clean.get(), quantity, unit, expiry);
    }

    /** "oat milk 2 l": the name, then the amount and an optional unit (pieces when there is none). */
    private Route nameFirstAdd(Matcher m, String expiry) {
        Optional<String> name = cleanName(unquote(m.group("name")));
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        String unit = "pc";
        if (m.group("unit") != null) {
            Optional<Unit> parsed = unit(m.group("unit"));
            if (parsed.isEmpty()) {
                pendingItem = name.get();
                return Route.say(Intent.CLARIFY, "How much " + name.get() + " is that in g, kg, ml, l, tsp, tbsp, cup"
                        + " or pc? Nothing was changed yet.");
            }
            unit = parsed.get().getSymbol();
        }
        return addRoute(name.get(), quantity(m.group("qty")), unit, expiry);
    }

    private static Route addRoute(String name, String quantity, String unit, String expiry) {
        List<String> command = new ArrayList<>(List.of("pantry", "add", name, quantity, unit));
        if (expiry != null) {
            command.add(expiry);
        }
        return Route.run(Intent.PANTRY_ADD, command);
    }

    /** Completes "add milk" with the amount given in this request, e.g. "2 litres" or "500 g". */
    private Optional<Route> completeAdd(String item, String text) {
        Matcher a = AMOUNT.matcher(text.replaceFirst("^(?:add |make it |about |around )", ""));
        if (!a.matches()) {
            return Optional.empty();
        }
        String rest = a.group("rest").strip().replaceFirst("\\s+(?:of|of it|of them|please)$", "");
        String unit = "pc";
        if (!rest.isEmpty()) {
            Optional<Unit> parsed = unit(rest);
            if (parsed.isEmpty()) {
                return Optional.empty();
            }
            unit = parsed.get().getSymbol();
        }
        return Optional.of(Route.run(Intent.PANTRY_ADD, "pantry", "add", item, quantity(a.group("qty")), unit));
    }

    private Route pantryRemove(String what) {
        String text = unquote(what.strip());
        if (NOT_ONE_ITEM.contains(text) || text.startsWith("all ") || text.startsWith("everything")) {
            return Route.say(Intent.INVALID, ONE_ITEM_REPLY);
        }
        Optional<String> name = cleanName(text);
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        return Route.run(Intent.PANTRY_REMOVE, "pantry", "remove", name.get());
    }

    // ---- plans and recommendations ----

    private static Route planGenerate(String text) {
        List<String> command = new ArrayList<>(List.of("plan", "generate"));
        Matcher d = DAYS.matcher(text);
        if (d.find()) {
            command.addAll(List.of("--days", d.group("n")));
        }
        String strategy = text.contains("protein") ? "high-protein"
                : text.matches(".*\\b(?:budget|cheap|cheaper|inexpensive|save money)\\b.*") ? "budget"
                : text.matches(".*\\b(?:pantry|what i have|what we have|on hand)\\b.*") ? "pantry-first"
                : null;
        if (strategy != null) {
            command.addAll(List.of("--strategy", strategy));
        }
        return Route.run(Intent.PLAN_GENERATE, command);
    }

    private static Route recommend(String text) {
        List<String> command = new ArrayList<>(List.of("recipe", "recommend"));
        if (text.matches(".*\\b(?:pantry|what i have|what we have|on hand|my ingredients|ingredients i have)\\b.*")) {
            command.add("--pantry-first");
        }
        Matcher t = MAX_TIME.matcher(text);
        if (t.find()) {
            command.addAll(List.of("--max-time", t.group("n")));
        } else if (QUICK.matcher(text).find()) {
            command.addAll(List.of("--max-time", "20"));
        }
        Matcher l = LIMIT.matcher(text);
        if (l.find()) {
            command.addAll(List.of("--limit", l.group("n") != null ? l.group("n") : l.group("n2")));
        }
        if (RECOMMEND_EXPLAIN.matcher(text).find()) {
            command.add("--explain");
        }
        return Route.run(Intent.RECOMMEND, command);
    }

    // ---- the model's classification ----

    /** Turns a validated classification into a route, checking every argument as typed input is checked. */
    private Route fromClassification(EvalClassifier.Result result, String original) {
        Map<String, String> args = result.args();
        List<String> missing = result.missing();
        return switch (result.intent()) {
            case "pantry_show" -> Route.run(Intent.PANTRY_SHOW, "pantry", "list");
            case "pantry_add" -> classifiedAdd(args);
            case "pantry_remove" -> args.containsKey("item") ? pantryRemove(args.get("item").toLowerCase(Locale.ROOT))
                    : Route.say(Intent.CLARIFY, "Which pantry item should I remove? Nothing was changed.");
            case "profile_show" -> Route.run(Intent.PROFILE_SHOW, "profile", "show");
            case "allergy_add", "allergy_remove" -> args.containsKey("allergen")
                    ? allergyRoute(result.intent().equals("allergy_add") ? Intent.ALLERGY_ADD : Intent.ALLERGY_REMOVE,
                    result.intent().equals("allergy_add") ? "add" : "remove", args.get("allergen").toLowerCase(Locale.ROOT))
                    : Route.say(Intent.CLARIFY, "Which allergy do you mean? Nothing was changed.");
            case "diet_set" -> args.containsKey("diet") && DIETS.contains(args.get("diet").toLowerCase(Locale.ROOT))
                    ? Route.run(Intent.DIET, "profile", "diet", args.get("diet").toLowerCase(Locale.ROOT))
                    : Route.say(Intent.CLARIFY, "Which diet: omnivore, vegetarian, vegan or pescatarian? Nothing was"
                    + " changed.");
            case "calories_set" -> args.containsKey("calories") && args.get("calories").matches("\\d{2,6}")
                    ? Route.run(Intent.CALORIES, "profile", "update", "--calories", args.get("calories"))
                    : Route.say(Intent.CLARIFY, "What daily calorie target should I set, in kcal? Nothing was"
                    + " changed.");
            case "recommend" -> classifiedRecommend(args);
            case "plan_generate" -> classifiedPlan(args);
            case "plan_show" -> Route.run(Intent.PLAN_SHOW, "plan", "show");
            case "plan_edit" -> Route.run(Intent.PLAN_EDIT, "plan", "edit", original);
            case "nutrition" -> "true".equalsIgnoreCase(args.get("explain"))
                    ? Route.run(Intent.NUTRITION, "plan", "nutrition", "--explain")
                    : Route.run(Intent.NUTRITION, "plan", "nutrition");
            case "shopping" -> Route.run(Intent.SHOPPING, "shopping", "list");
            case "leftovers" -> Route.run(Intent.LEFTOVERS, "plan", "leftovers");
            case "recipe_generate" -> Route.run(Intent.RECIPE_GENERATE, "recipe", "generate", original);
            case "recipe_save" -> ctx.agent().pendingRecipe().isPresent() ? Route.run(Intent.RECIPE_SAVE, "recipe", "save")
                    : Route.say(Intent.INVALID, NO_DRAFT_REPLY);
            case "substitute" -> classifiedSubstitute(args, missing);
            case "help" -> Route.say(Intent.HELP, CAPABILITIES);
            default -> Route.say(Intent.UNSUPPORTED, UNSUPPORTED_REPLY);
        };
    }

    private Route classifiedAdd(Map<String, String> args) {
        if (!args.containsKey("item")) {
            return Route.say(Intent.CLARIFY, "Which item should I add to the pantry, and how much? Nothing was"
                    + " changed.");
        }
        Optional<String> name = cleanName(unquote(args.get("item").toLowerCase(Locale.ROOT)));
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        String quantity = args.getOrDefault("quantity", "");
        Optional<Unit> unit = args.containsKey("unit") ? unit(args.get("unit").toLowerCase(Locale.ROOT)) : Optional.empty();
        if (!quantity.matches("\\d{1,6}(?:\\.\\d{1,3})?") || Double.parseDouble(quantity) <= 0 || unit.isEmpty()) {
            pendingItem = name.get();
            return Route.say(Intent.CLARIFY, "How much " + name.get() + " should I add? Please give an amount and a"
                    + " unit, for example 2 l, 500 g or 6 pc. Nothing was changed yet.");
        }
        String expiry = args.get("expiry");
        if (expiry != null) {
            try {
                LocalDate.parse(expiry);
            } catch (DateTimeParseException e) {
                return Route.say(Intent.INVALID, "I could not use that expiry date, so nothing was changed. Please"
                        + " give it as yyyy-MM-dd.");
            }
        }
        return addRoute(name.get(), quantity, unit.get().getSymbol(), expiry);
    }

    private static Route classifiedRecommend(Map<String, String> args) {
        List<String> command = new ArrayList<>(List.of("recipe", "recommend"));
        if ("true".equalsIgnoreCase(args.get("pantry_first"))) {
            command.add("--pantry-first");
        }
        if (args.getOrDefault("max_time", "").matches("\\d{1,3}")) {
            command.addAll(List.of("--max-time", args.get("max_time")));
        }
        if (args.getOrDefault("limit", "").matches("\\d{1,2}")) {
            command.addAll(List.of("--limit", args.get("limit")));
        }
        if ("true".equalsIgnoreCase(args.get("explain"))) {
            command.add("--explain");
        }
        return Route.run(Intent.RECOMMEND, command);
    }

    private static Route classifiedPlan(Map<String, String> args) {
        List<String> command = new ArrayList<>(List.of("plan", "generate"));
        if (args.getOrDefault("days", "").matches("\\d{1,2}")) {
            command.addAll(List.of("--days", args.get("days")));
        }
        String strategy = args.getOrDefault("strategy", "").toLowerCase(Locale.ROOT);
        if (STRATEGIES.contains(strategy)) {
            command.addAll(List.of("--strategy", strategy));
        }
        return Route.run(Intent.PLAN_GENERATE, command);
    }

    private Route classifiedSubstitute(Map<String, String> args, List<String> missing) {
        if (!args.containsKey("ingredient") || missing.contains("ingredient")) {
            return Route.say(Intent.CLARIFY, "Which ingredient should I find a substitute for, and in which recipe?"
                    + " Nothing was changed.");
        }
        Optional<String> ingredient = cleanName(unquote(args.get("ingredient").toLowerCase(Locale.ROOT)));
        if (ingredient.isEmpty()) {
            return Route.say(Intent.INVALID, "I could not use that ingredient name, so nothing was changed.");
        }
        String reason = REASONS.contains(args.getOrDefault("reason", "").toLowerCase(Locale.ROOT))
                ? args.get("reason").toLowerCase(Locale.ROOT) : "preference";
        RecipeMatch match = args.containsKey("recipe") ? findRecipe(args.get("recipe").toLowerCase(Locale.ROOT))
                : new RecipeMatch(List.of());
        return substitutionRoute(ingredient.get(), reason, match);
    }

    // ---- running and answering ----

    private String run(List<String> command) {
        // Every action the router runs is recorded as an execute_tool span (a no-op outside --eval-session), so
        // deterministic steps have tool evidence too. The span records the command words and the command output.
        String raw = ToolSpans.record(toolName(command), commandArguments(command), () -> {
            buffer.reset();
            handler.handleTokens(command);
            return buffer.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
        }, output -> new ToolSpans.Outcome(!output.startsWith("Error") && !output.contains("\nError"), output));
        return withoutLogLines(raw);
    }

    /**
     * The command output without the CLI's live progress lines ("[agent] ..." agent activity and "[update] ..."
     * shopping-list notices), which are internal details in an answer. The span above keeps the raw output; the
     * normal CLI and GUI print these lines as before, because they do not use this router.
     */
    static String withoutLogLines(String output) {
        return output.lines().filter(line -> !line.startsWith("[agent]") && !line.startsWith("[update]"))
                .collect(java.util.stream.Collectors.joining("\n")).strip();
    }

    /** The span's tool name: the command and its sub-command, for example {@code mealmind_pantry_add}. */
    static String toolName(List<String> command) {
        StringBuilder name = new StringBuilder("mealmind");
        for (int i = 0; i < Math.min(2, command.size()); i++) {
            String word = command.get(i);
            if (!word.matches("[a-z]+")) {
                break;
            }
            name.append('_').append(word);
        }
        return name.toString();
    }

    private static String commandArguments(List<String> command) {
        ObjectNode node = TOOL_JSON.createObjectNode();
        ArrayNode words = node.putArray("command");
        command.forEach(words::add);
        return node.toString();
    }

    private boolean aiAvailable() {
        return ctx.llm().isAvailable();
    }

    private static boolean needsAi(Route route) {
        return switch (route.intent()) {
            case RECIPE_GENERATE, PLAN_EDIT, SUBSTITUTE -> true;
            case RECOMMEND, NUTRITION -> route.command().contains("--explain");
            default -> false;
        };
    }

    /** The answer for an AI request when AI is not available: the deterministic path, or no change. */
    private String withoutAi(Route route) {
        return switch (route.intent()) {
            case RECIPE_GENERATE -> {
                String output = run(List.of("recipe", "recommend"));
                remember(Intent.RECOMMEND, output);
                yield AI_OFF + ", so I could not draft a new recipe and nothing was changed. Here are recommendations"
                        + " from the bundled recipes instead:\n" + output;
            }
            case PLAN_EDIT -> AI_OFF + ", so I could not interpret that plan change and the plan was not changed."
                    + " You can still generate a rule-based plan, for example: make me a meal plan for the week.";
            case SUBSTITUTE -> AI_OFF + ", so I could not suggest substitutes and nothing was changed.";
            case RECOMMEND, NUTRITION -> {
                List<String> command = route.command().stream().filter(word -> !word.equals("--explain")).toList();
                String output = run(command);
                remember(route.intent(), output);
                yield AI_OFF + ", so here is the computed result without AI explanations; nothing was changed.\n"
                        + output;
            }
            default -> UNSUPPORTED_REPLY;
        };
    }

    private String finish(Route route, String prefix, String output) {
        boolean failed = output.lines().anyMatch(line -> FAILURE_PREFIXES.stream().anyMatch(line::startsWith));
        String lead = lead(route.intent(), failed, output);
        remember(route.intent(), failed ? "" : output);
        if (route.intent() == Intent.RECIPE_GENERATE) {
            if (!failed) {
                lastRecipePrompt = route.command().get(2);
            } else {
                String fallback = run(List.of("recipe", "recommend"));
                remember(Intent.RECOMMEND, fallback);
                output = output + "\nHere are recommendations from the bundled recipes instead:\n" + fallback;
            }
        }
        String answer = prefix + lead;
        return output.isEmpty() ? answer : answer + "\n" + output;
    }

    /** Updates what follow-ups can refer to. */
    private void remember(Intent intent, String output) {
        switch (intent) {
            case RECIPE_GENERATE -> {
                if (output.contains("Pending recipe: ")) {
                    lastSubject = Subject.RECIPE_DRAFT;
                }
            }
            case PLAN_GENERATE, PLAN_EDIT -> {
                if (!output.isEmpty()) {
                    lastSubject = Subject.PLAN;
                }
            }
            case SUBSTITUTE -> {
                substitutionOffered = output.contains("Substitutes for ");
                if (substitutionOffered) {
                    lastSubject = Subject.SUBSTITUTION;
                }
            }
            case SUBSTITUTE_APPLY -> substitutionOffered = false;
            case RECOMMEND -> {
                List<String> lines = output.lines().toList();
                int start = lines.indexOf("AI-ranked recommendations:");
                List<String> ids = new ArrayList<>();
                for (String line : lines.subList(Math.max(start, 0), lines.size())) {
                    Matcher m = LISTED_ID.matcher(line);
                    if (m.find()) {
                        ids.add(m.group(1));
                    }
                }
                if (!ids.isEmpty()) {
                    lastRecommendations = List.copyOf(ids);
                    lastSubject = Subject.RECOMMENDATIONS;
                }
            }
            default -> { }
        }
    }

    private static String aiProblem(LlmException e) {
        return e.getKind() == LlmErrorKind.TIMEOUT ? "the AI did not answer in time"
                : e.getKind() == LlmErrorKind.UNAVAILABLE ? "AI is not available" : "the AI service failed";
    }

    /** Lower case, single spaces, no trailing punctuation, typographic quotes made plain. */
    /** Words of a normalized request, separated by white space. */
    static int wordCount(String text) {
        String trimmed = text.strip();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }

    private static String normalize(String request) {
        String text = clean(request).toLowerCase(Locale.ROOT);
        text = text.replaceFirst("^(?:hi|hello|hey|ok|okay)[,!.]?\\s+", "");
        text = text.replaceFirst("^(?:please|could you|can you|would you|i want to|i'd like to|i would like to"
                + "|let's|lets)\\s+", "");
        text = text.replaceFirst("^(?:please)\\s+", "");
        return text.replaceAll("[\\s.!?,]+$", "").replaceAll(",?\\s+please$", "");
    }

    /** The request with typographic quotes made plain and single spaces, case kept. */
    private static String clean(String request) {
        return request.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
                .strip().replaceAll("\\s+", " ");
    }

    /** Removes one pair of matching quotes around a name: 'oat milk' or "oat milk". */
    static String unquote(String raw) {
        // "the 'spinach'", "of \"oat milk\"": filler words before the quoted name go first.
        String text = raw == null ? "" : raw.strip().replaceFirst("^(?:(?:the|some|my|a|an|of|more|fresh) )+(?=['\"])",
                "");
        if (text.length() >= 2 && (text.charAt(0) == '\'' || text.charAt(0) == '"')
                && text.charAt(text.length() - 1) == text.charAt(0)) {
            return text.substring(1, text.length() - 1).strip();
        }
        return text;
    }

    /**
     * A plain food name with its first letter in upper case, or empty if the text is not one: letters, spaces,
     * apostrophes and hyphens only (no quotes, digits, slashes or option-like "--"), at most five words and 40
     * characters. Leading words such as "the", "some" and "of" are dropped.
     */
    static Optional<String> cleanName(String raw) {
        String text = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        String[] words = text.split(" ");
        int start = 0;
        while (start < words.length - 1 && FILLER.contains(words[start])) {
            start++;
        }
        String name = String.join(" ", List.of(words).subList(start, words.length));
        if (!NAME.matcher(name).matches() || name.contains("--") || name.endsWith("-") || name.endsWith("'")
                || name.split(" ").length > 5 || FILLER.contains(name)) {
            return Optional.empty();
        }
        return Optional.of(Character.toUpperCase(name.charAt(0)) + name.substring(1));
    }

    private static boolean startsWithFiller(String text) {
        return text.startsWith("a ") && !text.matches("^a (?:pc|piece|cup|kg|g|l|tsp|tbsp|ml)\\b.*")
                && text.split(" ").length < 3;
    }

    private static Optional<Unit> unit(String word) {
        try {
            return Optional.of(Unit.parse(word));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String quantity(String word) {
        return switch (word) {
            case "a", "an", "one" -> "1";
            case "half a", "half an" -> "0.5";
            case "two" -> "2";
            case "three" -> "3";
            case "four" -> "4";
            case "five" -> "5";
            case "six" -> "6";
            case "seven" -> "7";
            case "eight" -> "8";
            case "nine" -> "9";
            case "ten" -> "10";
            case "eleven" -> "11";
            case "twelve" -> "12";
            default -> word.replace(',', '.');
        };
    }

    private static boolean hasLine(String output, String prefix) {
        return output.lines().anyMatch(line -> line.startsWith(prefix));
    }

    /** The first sentence of an answer: what was done, or that nothing was changed. */
    private static String lead(Intent intent, boolean failed, String output) {
        switch (intent) {
            case PLAN_EDIT -> {
                if (hasLine(output, "Edit applied: ")) {
                    return "Changed the meal plan as one step; 'undo' reverts it.";
                }
                if (hasLine(output, "Question: ")) {
                    return "The plan was not changed: I need one more detail (see the question below).";
                }
                if (hasLine(output, "Refused: ")) {
                    return "The plan was not changed: no safe edit was found for your profile.";
                }
                return "The plan was not changed: the AI step did not complete (see the error below).";
            }
            case RECIPE_GENERATE -> {
                if (failed) {
                    return "I could not draft a recipe (see the error below), so nothing was changed.";
                }
                return output.contains("SAFETY WARNING")
                        ? "The AI draft failed the safety check for your profile, so it must not be used and cannot"
                        + " be saved; nothing was saved."
                        : "Drafted a new recipe; it is NOT saved (say 'save it' to save it). Its nutrition and cost"
                        + " figures are AI estimates, not bundled data.";
            }
            case SUBSTITUTE -> {
                if (failed) {
                    return "I could not suggest substitutes (see the error below), so nothing was changed.";
                }
                return output.contains("Substitutes for ")
                        ? "Here are substitution suggestions; nothing was changed yet (say 'apply the first one' to"
                        + " use one: it is re-checked for safety and 'undo' reverts it). Their nutrition figures are"
                        + " AI estimates."
                        : "No safe substitute was found, so nothing was changed.";
            }
            case SUBSTITUTE_APPLY -> {
                if (output.contains("No pending substitution")) {
                    return "There is no pending substitution, so nothing was changed.";
                }
                return failed ? "The substitution was not applied (see the error below); nothing was changed."
                        : "Applied the substitution after re-checking it; 'undo' reverts it.";
            }
            case RECIPE_SAVE -> {
                return failed ? "The recipe was not saved (see the error below)."
                        : "Saved the recipe draft after re-checking it; 'undo' removes it.";
            }
            case RECIPE_DISCARD -> {
                return "Discarded the recipe draft; nothing else was changed.";
            }
            case RECIPE_SHOW -> {
                return failed ? "I could not show that recipe; nothing was changed."
                        : "Here is that recipe; nothing was changed.";
            }
            case PREFERENCE -> {
                return failed ? "Nothing was changed: the request could not be completed."
                        : "Noted as a preference for the AI suggestions in this session (this is not an allergy;"
                        + " say 'I am allergic to ...' for a strict rule).";
            }
            case RECOMMEND -> {
                if (!failed && output.contains("AI explanation unavailable: ")) {
                    return "Here are recipe recommendations; the AI explanation was not available, so only the"
                            + " computed ranking is shown. Nothing was changed.";
                }
            }
            case NUTRITION -> {
                if (!failed && output.contains("AI explanation unavailable: ")) {
                    return "Here is the nutrition summary of the current plan; the AI commentary was not available."
                            + " Nothing was changed.";
                }
            }
            default -> { }
        }
        if (failed) {
            return switch (intent) {
                case PANTRY_ADD, PANTRY_REMOVE, ALLERGY_ADD, ALLERGY_REMOVE, DIET, CALORIES, PLAN_GENERATE ->
                        "Nothing was changed: the request could not be completed.";
                default -> "I could not complete that request; nothing was changed.";
            };
        }
        return switch (intent) {
            case UNDO -> !hasLine(output, "Undone: ") ? "There was nothing to undo."
                    : output.contains(" pantry") ? "Undid the last pantry change." : "Undid the last change.";
            case REDO -> hasLine(output, "Redone: ") ? "Redid the last undone change."
                    : "There was nothing to redo.";
            case PANTRY_ADD -> "Added the item to the pantry; 'undo' reverts this.";
            case PANTRY_REMOVE -> "Removed the item from the pantry; 'undo' reverts this.";
            case ALLERGY_ADD -> hasLine(output, "Allergen added: ")
                    ? "Added the allergy to your profile (profile changes cannot be undone with 'undo')."
                    : "Your profile was not changed.";
            case ALLERGY_REMOVE -> hasLine(output, "Allergen removed: ")
                    ? "Removed the allergy from your profile (profile changes cannot be undone with 'undo')."
                    : "Your profile was not changed.";
            case DIET -> "Updated your diet (profile changes cannot be undone with 'undo').";
            case CALORIES -> "Updated your daily calorie target (profile changes cannot be undone with 'undo').";
            case PLAN_GENERATE -> "Generated a new meal plan with the rule-based planner. This cannot be undone with"
                    + " 'undo', and it clears earlier undo steps.";
            case PANTRY_SHOW -> "Here is your pantry; nothing was changed.";
            case PROFILE_SHOW -> "Here is your profile; nothing was changed.";
            case RECOMMEND -> output.contains("AI-ranked recommendations:")
                    ? "Here are recipe recommendations with AI explanations; nothing was changed."
                    : "Here are recipe recommendations; nothing was changed.";
            case PLAN_SHOW -> "Here is the current meal plan; nothing was changed.";
            case NUTRITION -> output.contains("AI commentary: ")
                    ? "Here is the nutrition summary of the current plan with AI commentary (the figures are computed"
                    + " from bundled data); nothing was changed."
                    : "Here is the nutrition summary of the current plan; nothing was changed.";
            case SHOPPING -> "Here is the shopping list for the current plan; nothing was changed.";
            case LEFTOVERS -> "Here are suggestions for using up expiring items; nothing was changed (applying them"
                    + " is not available in this mode).";
            default -> "Done.";
        };
    }
}
