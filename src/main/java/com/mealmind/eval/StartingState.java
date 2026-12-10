package com.mealmind.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mealmind.app.ApplicationContext;
import com.mealmind.model.Unit;
import com.mealmind.pantry.PantryItem;
import com.mealmind.profile.DietType;
import com.mealmind.profile.UserProfile;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * The fixed starting state of every {@code --eval-session} run, read from the resource {@value #RESOURCE} and
 * documented in {@code Stage3/eval-starting-state.md} (keep both in step).
 *
 * <p>It is applied through the normal application APIs ({@link UserProfile} setters and
 * {@link com.mealmind.pantry.Pantry#addItem}), so it passes the same validation as user input. It is applied
 * before the session's first request and is not part of the undo history. Expiry dates are relative to the
 * session clock's "today", so the same items are always "expiring soon". The 10 bundled sample recipes are loaded
 * by {@link ApplicationContext} itself.
 *
 * @param profile the profile settings
 * @param pantry  the pantry items
 */
@JsonIgnoreProperties(value = "description")
public record StartingState(Profile profile, List<Item> pantry) {

    /** The class-path resource with the starting state. */
    public static final String RESOURCE = "/eval/starting-state.json";

    /**
     * The profile part.
     *
     * @param diet              the diet ({@code omnivore}, {@code vegetarian}, {@code vegan} or {@code pescatarian})
     * @param allergies         the declared allergies
     * @param calorieTarget     the daily calorie target in kcal
     * @param householdServings the household size used for servings
     */
    public record Profile(String diet, List<String> allergies, int calorieTarget, int householdServings) {
    }

    /**
     * One pantry item.
     *
     * @param name          the item name
     * @param quantity      the amount
     * @param unit          the unit symbol, e.g. {@code g}, {@code ml} or {@code pc}
     * @param expiresInDays days from today until it expires, or null for no expiry date
     */
    public record Item(String name, double quantity, String unit, Integer expiresInDays) {
    }

    /** Validates the fields. */
    public StartingState {
        Objects.requireNonNull(profile, "profile");
        pantry = List.copyOf(Objects.requireNonNull(pantry, "pantry"));
    }

    /**
     * Reads the starting state from {@value #RESOURCE}.
     *
     * @return the starting state
     * @throws UncheckedIOException if the resource is missing or invalid
     */
    public static StartingState load() {
        try (InputStream in = StartingState.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new UncheckedIOException(new IOException("Missing resource " + RESOURCE));
            }
            return new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
                    .readValue(in, StartingState.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Invalid starting state " + RESOURCE + ": " + e.getMessage(), e);
        }
    }

    /**
     * Applies this state to a fresh session: sets the profile and adds the pantry items with expiry dates relative
     * to the session clock's today.
     *
     * @param ctx the session (its pantry should be empty and its profile at the defaults)
     * @throws IllegalArgumentException if a value is rejected by the profile or pantry validation
     */
    public void applyTo(ApplicationContext ctx) {
        UserProfile target = ctx.profile();
        target.setDiet(DietType.parse(profile.diet()));
        profile.allergies().forEach(target::addAllergen);
        target.setCalorieTarget(profile.calorieTarget());
        target.setHouseholdServings(profile.householdServings());
        LocalDate today = LocalDate.now(ctx.clock());
        for (Item item : pantry) {
            LocalDate expiry = item.expiresInDays() == null ? null : today.plusDays(item.expiresInDays());
            ctx.pantry().addItem(new PantryItem(item.name(), item.quantity(), Unit.parse(item.unit()), expiry));
        }
    }
}
