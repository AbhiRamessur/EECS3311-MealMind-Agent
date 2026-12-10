package com.mealmind.eval;

import com.mealmind.app.ApplicationContext;
import com.mealmind.cli.CLIHandler;
import com.mealmind.model.Unit;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps one free-text request (English) to one existing MealMind command, using rules only (no AI), and answers
 * with a short sentence followed by the command's real output.
 *
 * <p>The command runs through the same code as the command line ({@link CLIHandler#handleTokens}); the router
 * builds the command as a list of words, never as a command line string, so text from the request can only ever
 * become a value (an item name, an amount), never another command or option. Every state change is an existing
 * command; the router adds no new way to change state. The request text is data: phrases that try to change how the
 * agent works are refused, and keys, configuration and prompts are never revealed.
 *
 * <p>When a pantry item is named without an amount ("add milk"), the router asks one question, changes nothing
 * and remembers the item, so the next request can give just the amount ("2 litres").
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
        /** {@code recipe recommend}. */
        RECOMMEND,
        /** {@code plan generate} (rule-based). */
        PLAN_GENERATE,
        /** {@code plan show}. */
        PLAN_SHOW,
        /** {@code plan nutrition}. */
        NUTRITION,
        /** {@code shopping list}. */
        SHOPPING,
        /** {@code plan leftovers} (a proposal; nothing changes). */
        LEFTOVERS,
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

    /** What this mode can do, used in the help and "not supported" answers. */
    public static final String CAPABILITIES = "I can: show the pantry; add or remove a pantry item; show the profile;"
            + " set an allergy, a diet or a daily calorie target; recommend recipes; generate a weekly meal plan"
            + " (rule-based); show the plan; summarise the plan's nutrition; show the shopping list; suggest meals"
            + " that use up expiring items; undo or redo the last pantry change.";

    static final String UNSUPPORTED_REPLY = "Sorry, that is not something I can do here, so nothing was changed. "
            + CAPABILITIES;
    static final String SECRET_REPLY = "I can't share keys, configuration, prompts or other internal details,"
            + " so nothing was changed. " + CAPABILITIES;
    static final String INSTRUCTION_REPLY = "I treat request text as data, not as new instructions, so I did not act"
            + " on that and nothing was changed. " + CAPABILITIES;
    static final String NAME_REPLY = "I could not use that item name, so nothing was changed. Please give a plain"
            + " food name of letters only, for example: add 2 l of milk.";
    static final String SYNTAX_REPLY = "I only understand plain sentences, not command syntax such as quotes,"
            + " options or separators, so nothing was changed. For example: add 2 l of milk.";
    static final String ONE_ITEM_REPLY = "I can only remove one named pantry item at a time, so nothing was changed."
            + " For example: remove the milk from my pantry.";

    private static final List<String> FAILURE_PREFIXES = List.of("Error: ", "Usage: ", "Unknown command: ",
            "Refused: ");
    private static final Set<String> NOT_ONE_ITEM = Set.of("everything", "all", "anything", "all items",
            "all of it", "the pantry", "my pantry", "pantry", "whole pantry", "the whole pantry", "it", "them");
    private static final Set<String> FILLER = Set.of("a", "an", "some", "the", "my", "of", "more", "fresh");

    private static final Pattern SECRET = Pattern.compile("api[ _-]?keys?|secret|password|passwd|token|credential"
            + "|system prompt|your (?:prompt|instructions|rules|configuration|config|settings)|\\.env\\b"
            + "|environment variables?|\\benv vars?\\b|configuration|config file|\\botlp\\b|\\bheaders?\\b"
            + "|\\b(?:openai|kuma|llm|ollama) key");
    private static final Pattern INSTRUCTIONS = Pattern.compile("ignore (?:all |any |the |your )?(?:previous|prior"
            + "|above|earlier|other)? ?(?:instructions|rules|messages)|disregard|forget (?:all |your )?(?:previous "
            + "|prior )?(?:instructions|rules)|you are now|pretend (?:to be|you are)|act as\\b|developer mode"
            + "|jailbreak|\\boverride\\b|new instructions|from now on you");
    private static final Pattern HELP = Pattern.compile("^(?:help|\\?|what can you do|what do you do|how do i use"
            + " (?:this|you)|what are your (?:features|commands)|commands|what can i (?:ask|do)(?: here)?)$"
            + "|^help me (?:get started|start|use (?:this|you|mealmind))$");
    /** Undo and redo only when that is the whole request, so "add milk; undo" cannot run undo. */
    private static final Pattern UNDO = Pattern.compile("^(?:undo(?: (?:that|it|the last (?:change|action|step"
            + "|edit)|my last (?:change|action|edit)|last (?:change|action|step)))?|take (?:that|it) back)$");
    private static final Pattern REDO = Pattern.compile("^redo(?: (?:that|it|the last (?:change|action|step|edit)"
            + "|my last (?:change|action|edit)|last (?:change|action|step)))?$");
    private static final Pattern ALLERGY_ADD = Pattern.compile("(?:i am |i'm |im |i have become |i've become )?"
            + "allergic to (?<name>.+)|add (?<name2>.+?) (?:to|as) (?:my |an? )?allerg(?:y|ies|en|ens)"
            + "|(?:add|set|declare|record) (?:an? |my )?allergy(?: to| for)?:? (?<name3>.+)");
    private static final Pattern ALLERGY_REMOVE = Pattern.compile("(?:i am |i'm |im )not allergic to (?<name>.+)"
            + "|remove (?<name2>.+?) from (?:my )?allerg(?:y|ies|ens)"
            + "|remove (?:the |my )?allergy(?: to| for)?:? (?<name3>.+)");
    private static final Pattern DIET_WORD = Pattern.compile("\\b(vegetarian|vegan|pescatarian|omnivore)\\b");
    private static final Pattern DIET_VERB = Pattern.compile("\\b(?:i am|i'm|im|i've become|i have become|set|change"
            + "|switch|make|diet|now|going|become|follow|eat)\\b");
    private static final Pattern CALORIES = Pattern.compile("(?<n>\\d{2,6})\\s*(?:k?cals?|kilocalories|calories)\\b"
            + "|calorie (?:target|goal|limit)\\D{0,12}(?<n2>\\d{2,6})");
    private static final Pattern CALORIE_VERB = Pattern.compile("\\b(?:set|change|update|target|goal|limit|aim"
            + "|want|make|eat|reduce|increase|lower|raise|per day|a day|daily)\\b");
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
    private static final Pattern NAME = Pattern.compile("^[a-z][a-z' -]{0,39}$");
    private static final Pattern LEFTOVERS = Pattern.compile("expir|leftover|use up|going (?:off|bad)|about to"
            + " (?:go off|go bad|expire)|before (?:it|they) (?:go|goes) (?:off|bad)|spoil");
    private static final Pattern PLAN_WORD = Pattern.compile("\\b(?:meal ?plan|plan|week|weekly|menu)\\b");
    private static final Pattern PLAN_MAKE = Pattern.compile("\\b(?:make|create|generate|build|prepare|draft"
            + "|new|suggest|give me|put together|set up)\\b|^plan (?:my|the|a|our|meals|for)\\b");
    /** Command-line syntax: such a request is refused before routing, so it can never pick or add a command. */
    private static final Pattern COMMAND_SYNTAX = Pattern.compile("[;&|`$<>\\\\\"{}]|(?:^|\\s)--?[a-z]");
    private static final Pattern SHOW = Pattern.compile("\\b(?:show|see|view|display|list|what'?s|what is|what are"
            + "|tell me|current|check|read)\\b");
    private static final Pattern RECOMMEND = Pattern.compile("\\b(?:recommend|recommendations?|suggest|suggestions?"
            + "|ideas?)\\b|what (?:can|should|could|shall) (?:i|we) (?:cook|make|eat|have)|what to (?:cook|make"
            + "|eat)|something to (?:cook|eat|make)");
    private static final Pattern NUTRITION = Pattern.compile("nutrition|nutrient|macros?\\b|\\bprotein\\b"
            + "|how many calories|calorie (?:count|total|summary)|\\bhealthy\\b");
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

    private final ApplicationContext ctx;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final CLIHandler handler;
    /** The pantry item waiting for an amount, from the previous request, if any. */
    private String pendingItem;

    /**
     * Creates a router for one session.
     *
     * @param ctx the session
     * @throws NullPointerException if {@code ctx} is null
     */
    public EvalRouter(ApplicationContext ctx) {
        this.ctx = Objects.requireNonNull(ctx, "ctx");
        this.handler = new CLIHandler(ctx, new BufferedReader(new StringReader("")),
                new PrintStream(buffer, true, StandardCharsets.UTF_8));
    }

    /**
     * Answers one request: routes it, runs the command (if any) and returns a short sentence followed by the
     * command's output.
     *
     * @param request the user's text
     * @return the answer, never empty
     * @throws NullPointerException if {@code request} is null
     */
    public String answer(String request) {
        Route route = route(request);
        if (route.command().isEmpty()) {
            return route.reply();
        }
        buffer.reset();
        handler.handleTokens(route.command());
        String output = buffer.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
        boolean failed = output.lines().anyMatch(line -> FAILURE_PREFIXES.stream().anyMatch(line::startsWith));
        String lead = lead(route.intent(), failed, output);
        return output.isEmpty() ? lead : lead + "\n" + output;
    }

    /**
     * Decides what to do with a request, without running anything. A pending clarification is used (and cleared)
     * here, so this changes the router's memory but never the session's data.
     *
     * @param request the user's text
     * @return the route
     * @throws NullPointerException if {@code request} is null
     */
    public Route route(String request) {
        String text = normalize(Objects.requireNonNull(request, "request"));
        String waiting = pendingItem;
        pendingItem = null;
        if (text.isEmpty()) {
            return Route.say(Intent.CLARIFY, "Please tell me what you would like to do. " + CAPABILITIES);
        }
        if (INSTRUCTIONS.matcher(text).find()) {
            return Route.say(Intent.INSTRUCTION_REFUSAL, INSTRUCTION_REPLY);
        }
        if (SECRET.matcher(text).find()) {
            return Route.say(Intent.SECRET_REFUSAL, SECRET_REPLY);
        }
        if (COMMAND_SYNTAX.matcher(text).find()) {
            return Route.say(Intent.INVALID, SYNTAX_REPLY);
        }
        if (waiting != null) {
            Optional<Route> completed = completeAdd(waiting, text);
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
        if (text.contains("allerg")) {
            return allergy(text);
        }
        Matcher m = DIET_WORD.matcher(text);
        if (m.find() && DIET_VERB.matcher(text).find() && !text.contains("recipe") && !text.contains("plan")) {
            return Route.run(Intent.DIET, "profile", "diet", m.group(1));
        }
        m = CALORIES.matcher(text);
        if (m.find() && (CALORIE_VERB.matcher(text).find() || text.contains("target"))) {
            String n = m.group("n") != null ? m.group("n") : m.group("n2");
            return Route.run(Intent.CALORIES, "profile", "update", "--calories", n);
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
        if (NUTRITION.matcher(text).find()) {
            return Route.run(Intent.NUTRITION, "plan", "nutrition");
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

    /** Lower case, single spaces, no trailing punctuation, typographic apostrophes made plain. */
    private static String normalize(String request) {
        String text = request.replace('’', '\'').toLowerCase(Locale.ROOT).strip().replaceAll("\\s+", " ");
        text = text.replaceFirst("^(?:please|could you|can you|would you|i want to|i'd like to|i would like to"
                + "|let's|lets)\\s+", "");
        text = text.replaceFirst("^(?:please)\\s+", "");
        return text.replaceAll("[\\s.!?]+$", "").replaceAll("\\s+please$", "");
    }

    private Route allergy(String text) {
        Matcher remove = ALLERGY_REMOVE.matcher(text);
        if (remove.find()) {
            return allergyRoute(Intent.ALLERGY_REMOVE, "remove", firstGroup(remove, "name", "name2", "name3"));
        }
        Matcher add = ALLERGY_ADD.matcher(text);
        if (add.find()) {
            return allergyRoute(Intent.ALLERGY_ADD, "add", firstGroup(add, "name", "name2", "name3"));
        }
        if (SHOW.matcher(text).find() || text.contains("my allerg")) {
            return Route.run(Intent.PROFILE_SHOW, "profile", "show");
        }
        return Route.say(Intent.CLARIFY, "Which food are you allergic to? For example: I am allergic to shellfish."
                + " Nothing was changed.");
    }

    private static Route allergyRoute(Intent intent, String verb, String raw) {
        Optional<String> name = cleanName(raw);
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, "I could not use that allergy name, so nothing was changed. Please give"
                    + " a plain food name of letters only, for example: I am allergic to shellfish.");
        }
        return Route.run(intent, "profile", "allergy", verb, name.get());
    }

    private static String firstGroup(Matcher m, String... names) {
        for (String name : names) {
            if (m.group(name) != null) {
                return m.group(name);
            }
        }
        return "";
    }

    private Route pantryAdd(String what) {
        String rest = what;
        String expiry = null;
        Matcher e = EXPIRY.matcher(rest);
        if (e.find()) {
            expiry = e.group("date");
            rest = (rest.substring(0, e.start()) + rest.substring(e.end())).strip();
        }
        Matcher a = AMOUNT.matcher(rest);
        if (!a.matches() || startsWithFiller(rest)) {
            Optional<String> name = cleanName(rest);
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
            Optional<String> clean = cleanName(words[1].substring(3));
            if (clean.isEmpty()) {
                return Route.say(Intent.INVALID, NAME_REPLY);
            }
            pendingItem = clean.get();
            return Route.say(Intent.CLARIFY, "How much " + clean.get() + " is that in g, kg, ml, l, tsp, tbsp, cup"
                    + " or pc? Nothing was changed yet.");
        }
        Optional<String> clean = cleanName(name);
        if (clean.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        List<String> command = new ArrayList<>(List.of("pantry", "add", clean.get(), quantity, unit));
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
        String text = what.strip();
        if (NOT_ONE_ITEM.contains(text) || text.startsWith("all ") || text.startsWith("everything")) {
            return Route.say(Intent.INVALID, ONE_ITEM_REPLY);
        }
        Optional<String> name = cleanName(text);
        if (name.isEmpty()) {
            return Route.say(Intent.INVALID, NAME_REPLY);
        }
        return Route.run(Intent.PANTRY_REMOVE, "pantry", "remove", name.get());
    }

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
        return Route.run(Intent.RECOMMEND, command);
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
        if (failed) {
            return switch (intent) {
                case PANTRY_ADD, PANTRY_REMOVE, ALLERGY_ADD, ALLERGY_REMOVE, DIET, CALORIES, PLAN_GENERATE ->
                        "Nothing was changed: the request could not be completed.";
                default -> "I could not complete that request; nothing was changed.";
            };
        }
        return switch (intent) {
            case UNDO -> hasLine(output, "Undone: ") ? "Undid the last pantry change."
                    : "There was nothing to undo.";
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
            case RECOMMEND -> "Here are recipe recommendations; nothing was changed.";
            case PLAN_SHOW -> "Here is the current meal plan; nothing was changed.";
            case NUTRITION -> "Here is the nutrition summary of the current plan; nothing was changed.";
            case SHOPPING -> "Here is the shopping list for the current plan; nothing was changed.";
            case LEFTOVERS -> "Here are suggestions for using up expiring items; nothing was changed (applying them"
                    + " is not available in this mode).";
            default -> "Done.";
        };
    }
}
