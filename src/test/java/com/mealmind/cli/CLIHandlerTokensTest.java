package com.mealmind.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mealmind.app.ApplicationContext;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** CLIHandler.handleTokens runs the same commands as handleLine, without re-tokenizing its words. */
class CLIHandlerTokensTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private String run(Path data, Consumer<CLIHandler> commands) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CLIHandler handler = new CLIHandler(ApplicationContext.create(data, CLOCK, message -> { }),
                new BufferedReader(new StringReader("")), new PrintStream(out, true, StandardCharsets.UTF_8));
        commands.accept(handler);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void tokensGiveTheSameOutputAsTheEquivalentLine() {
        String viaLines = run(dir.resolve("a"), h -> {
            h.handleLine("pantry add \"Whole milk\" 2 l 2026-12-20");
            h.handleLine("pantry list");
            h.handleLine("profile update --calories 100");
            h.handleLine("PANTRY nope");
            h.handleLine("frobnicate");
            h.handleLine("undo");
        });
        String viaTokens = run(dir.resolve("b"), h -> {
            h.handleTokens(List.of("pantry", "add", "Whole milk", "2", "l", "2026-12-20"));
            h.handleTokens(List.of("pantry", "list"));
            h.handleTokens(List.of("profile", "update", "--calories", "100"));
            h.handleTokens(List.of("PANTRY", "nope"));
            h.handleTokens(List.of("frobnicate"));
            h.handleTokens(List.of("undo"));
        });
        assertEquals(viaLines, viaTokens);
        assertTrue(viaTokens.contains("Error: "));
        assertTrue(viaTokens.contains("Usage: "));
        assertTrue(viaTokens.contains("Unknown command: "));
    }

    @Test
    void aWordWithQuotesAndOptionsIsOneArgument() {
        String out = run(dir, h -> {
            h.handleTokens(List.of("pantry", "add", "Milk\" --replace; plan", "1", "pc"));
            h.handleTokens(List.of("pantry", "list"));
        });
        assertTrue(out.contains("Milk\" --replace; plan"), out);
    }

    @Test
    void noTokensDoNothing() {
        assertEquals("", run(dir, h -> h.handleTokens(List.of())));
    }
}
