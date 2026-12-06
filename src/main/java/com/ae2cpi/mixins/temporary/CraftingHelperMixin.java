package com.ae2cpi.mixins.temporary;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.integration.modules.itemlists.CraftingHelper;
import appeng.integration.modules.itemlists.EncodingHelper;
import appeng.menu.me.common.GridInventoryEntry;
import appeng.menu.me.items.CraftingTermMenu;
import appeng.util.CraftingRecipeUtil;
import com.ae2cpi.network.TemporaryPseudoCraftingClient;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Comparator;
import java.util.List;

@Mixin(value = CraftingHelper.class, remap = false)
public abstract class CraftingHelperMixin {
    @Unique
    private static final Comparator<GridInventoryEntry> AE2CPI_ENTRY_COMPARATOR = Comparator
        .comparing(GridInventoryEntry::getStoredAmount);

    @Inject(method = "performTransfer", at = @At("HEAD"), cancellable = true, require = 1)
    private static void ae2cpi$transferTemporaryPseudoRecipe(CraftingTermMenu menu,
                                                             @Nullable ResourceLocation recipeId,
                                                             Recipe<?> recipe,
                                                             boolean craftMissing,
                                                             CallbackInfo callback) {
        if (!craftMissing) {
            return;
        }

        var outputStack = recipe.getResultItem(menu.getPlayer().level().registryAccess());
        var outputKey = AEItemKey.of(outputStack);
        if (outputKey == null || outputStack.isEmpty()) {
            return;
        }

        if (recipeId != null && menu.getPlayer().level().getRecipeManager().byKey(recipeId).isEmpty()) {
            recipeId = null;
        }
        TemporaryPseudoCraftingClient.fillAndSend(
            menu,
            recipeId,
            ae2cpi$findGoodTemplateItems(recipe, menu),
            List.of(),
            List.of(new GenericStack(outputKey, outputStack.getCount())));
        callback.cancel();
    }

    @Unique
    private static NonNullList<ItemStack> ae2cpi$findGoodTemplateItems(Recipe<?> recipe, CraftingTermMenu menu) {
        var ingredientPriorities = EncodingHelper.getIngredientPriorities(menu, AE2CPI_ENTRY_COMPARATOR);
        var templateItems = NonNullList.withSize(9, ItemStack.EMPTY);
        var ingredients = CraftingRecipeUtil.ensure3by3CraftingMatrix(recipe);
        var ingredientsList = ListTraversal.randomAccess(ingredients);
        Object[] ingredientsElements = ListTraversal.elements(ingredientsList);
        int ingredientsSize = ingredientsList.size();
        for (int i = 0; i < ingredientsSize; i++) {
            var ingredient = ListTraversal.get(ingredientsList, ingredientsElements, i);
            if (ingredient.isEmpty()) {
                continue;
            }

            var stack = ingredient.getItems()[0];
            AEItemKey best = null;
            int bestPriority = Integer.MIN_VALUE;
            for (var entryIterator = MapTraversal.fastIterator(ingredientPriorities); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                if (entry.getKey() instanceof AEItemKey itemKey && itemKey.matches(ingredient)
                    && (best == null || entry.getValue() > bestPriority)) {
                    best = itemKey;
                    bestPriority = entry.getValue();
                }
            }
            if (best != null) stack = best.toStack();
            templateItems.set(i, stack);
        }
        return templateItems;
    }
}
