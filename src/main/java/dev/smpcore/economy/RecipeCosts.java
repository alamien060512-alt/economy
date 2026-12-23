package dev.smpcore.economy;

import org.bukkit.Material;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmithingTransformRecipe;
import org.bukkit.inventory.StonecuttingRecipe;
import org.bukkit.inventory.TransmuteRecipe;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/** Reads the server's recipes as "these ingredients make this many of that". */
final class RecipeCosts {

    /** Each ingredient is the set of materials that may fill one slot. */
    record Entry(Material result, int amount, List<List<Material>> ingredients) {

        /** The cheapest way to pay for one result, if every slot has a priced material. */
        OptionalLong costEach(Map<Material, Long> prices) {
            long total = 0;
            for (List<Material> slot : ingredients) {
                long cheapest = Long.MAX_VALUE;
                for (Material material : slot) {
                    Long price = prices.get(material);
                    if (price == null) {
                        continue;
                    }
                    // Buckets and bottles come back, so only the filling is used up.
                    Material kept = material.getCraftingRemainingItem();
                    long used = kept == null ? price : Math.max(0, price - prices.getOrDefault(kept, 0L));
                    cheapest = Math.min(cheapest, used);
                }
                if (cheapest == Long.MAX_VALUE) {
                    return OptionalLong.empty();
                }
                total += cheapest;
            }
            return OptionalLong.of(total / amount);
        }
    }

    private RecipeCosts() {
    }

    static List<Entry> read(Iterator<Recipe> recipes) {
        List<Entry> entries = new ArrayList<>();
        while (recipes.hasNext()) {
            Recipe recipe = recipes.next();
            List<RecipeChoice> choices = choices(recipe);
            ItemStack result = recipe.getResult();
            if (choices.isEmpty() || result.isEmpty()) {
                continue;
            }
            List<List<Material>> ingredients = new ArrayList<>();
            for (RecipeChoice choice : choices) {
                if (choice instanceof RecipeChoice.MaterialChoice materials) {
                    ingredients.add(materials.getChoices());
                } else if (choice instanceof RecipeChoice.ExactChoice exact) {
                    ingredients.add(exact.getChoices().stream().map(ItemStack::getType).toList());
                }
            }
            if (ingredients.size() == choices.size()) {
                entries.add(new Entry(result.getType(), result.getAmount(), ingredients));
            }
        }
        return entries;
    }

    /** One choice per consumed item, or nothing for recipes that cannot be priced. */
    private static List<RecipeChoice> choices(Recipe recipe) {
        List<RecipeChoice> choices = new ArrayList<>();
        switch (recipe) {
            case ShapedRecipe shaped -> {
                for (String row : shaped.getShape()) {
                    for (char symbol : row.toCharArray()) {
                        choices.add(shaped.getChoiceMap().get(symbol));
                    }
                }
            }
            case ShapelessRecipe shapeless -> choices.addAll(shapeless.getChoiceList());
            case CookingRecipe<?> cooking -> choices.add(cooking.getInputChoice());
            case StonecuttingRecipe cutting -> choices.add(cutting.getInputChoice());
            case SmithingTransformRecipe smithing -> {
                choices.add(smithing.getTemplate());
                choices.add(smithing.getBase());
                choices.add(smithing.getAddition());
            }
            case TransmuteRecipe transmute -> {
                choices.add(transmute.getInput());
                choices.add(transmute.getMaterial());
            }
            default -> {
                // Special recipes have no fixed ingredient list.
            }
        }
        choices.removeIf(choice -> choice == null || choice == RecipeChoice.empty());
        return choices;
    }
}
