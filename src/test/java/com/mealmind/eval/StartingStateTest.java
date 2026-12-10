package com.mealmind.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mealmind.app.ApplicationContext;
import com.mealmind.model.Recipe;
import com.mealmind.model.Unit;
import com.mealmind.pantry.PantryItem;
import com.mealmind.profile.DietType;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The starting state is exactly what Stage3/eval-starting-state.md documents. */
class StartingStateTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 9);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private ApplicationContext started() {
        ApplicationContext ctx = ApplicationContext.create(dir, CLOCK, message -> { });
        StartingState.load().applyTo(ctx);
        return ctx;
    }

    @Test
    void profileIsOmnivoreWithAPeanutAllergy2000KcalAndTwoServings() {
        ApplicationContext ctx = started();
        assertEquals(DietType.OMNIVORE, ctx.profile().getDiet());
        assertEquals(Set.of("peanuts"), ctx.profile().getAllergens());
        assertEquals(Optional.of(2000), ctx.profile().getCalorieTarget());
        assertEquals(2, ctx.profile().getHouseholdServings());
        assertEquals(Optional.empty(), ctx.profile().getProteinTargetG());
        assertEquals(Optional.empty(), ctx.profile().getCarbsTargetG());
        assertEquals(Optional.empty(), ctx.profile().getFatTargetG());
        assertEquals(Optional.empty(), ctx.profile().getWeeklyBudget());
    }

    @Test
    void pantryHasEightItemsTwoOfThemExpiringWithinThreeDays() {
        ApplicationContext ctx = started();
        List<PantryItem> expected = List.of(
                new PantryItem("Spinach", 100, Unit.GRAM, TODAY.plusDays(2)),
                new PantryItem("Greek yogurt", 500, Unit.GRAM, TODAY.plusDays(3)),
                new PantryItem("Eggs", 6, Unit.COUNT, TODAY.plusDays(10)),
                new PantryItem("Basmati rice", 1, Unit.KILOGRAM, null),
                new PantryItem("Red lentils", 500, Unit.GRAM, null),
                new PantryItem("Onion", 500, Unit.GRAM, null),
                new PantryItem("Olive oil", 500, Unit.MILLILITER, null),
                new PantryItem("Rolled oats", 500, Unit.GRAM, null));
        assertEquals(expected.size(), ctx.pantry().size());
        for (PantryItem item : expected) {
            PantryItem actual = ctx.pantry().getItem(item.getName()).orElseThrow();
            assertEquals(item.getQuantity(), actual.getQuantity(), 1e-9, item.getName());
            assertEquals(item.getUnit(), actual.getUnit(), item.getName());
            assertEquals(item.getExpiry(), actual.getExpiry(), item.getName());
        }
        assertEquals(Set.of("Spinach", "Greek yogurt"), ctx.pantry().getExpiringItems(TODAY, 3).stream()
                .map(PantryItem::getName).collect(Collectors.toSet()));
    }

    @Test
    void theTenBundledRecipesAndAnEmptyPlanAndHistory() {
        ApplicationContext ctx = started();
        assertEquals(List.of("R101", "R102", "R103", "R104", "R105", "R106", "R107", "R108", "R109", "R110"),
                ctx.recipeBook().getAll().stream().map(Recipe::getId).sorted().toList());
        assertEquals(7, ctx.plan().getNumberOfDays());
        assertTrue(ctx.plan().getRecipes().isEmpty(), "the plan starts empty");
        assertTrue(ctx.history().nextUndoDescription().isEmpty(), "the starting state is not undoable");
    }
}
