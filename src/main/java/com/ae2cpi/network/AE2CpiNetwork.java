package com.ae2cpi.network;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.core.network.serverbound.FillCraftingGridFromRecipePacket;
import appeng.menu.me.items.CraftingTermMenu;
import appeng.util.CraftingRecipeUtil;
import com.ae2cpi.AE2CraftingPlanImprove;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;
import com.ae2cpi.temporary.TemporaryPseudoCraftingTermMenu;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.List;

public final class AE2CpiNetwork {
    private AE2CpiNetwork() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1")
             .playToServer(
                 RequesterForceStatePayload.TYPE,
                 RequesterForceStatePayload.STREAM_CODEC,
                 RequesterForceStatePayload::handle)
             .playToServer(
                 StartTemporaryPseudoCraftingPayload.TYPE,
                 StartTemporaryPseudoCraftingPayload.STREAM_CODEC,
                 (payload, context) -> context.enqueueWork(() -> handle(payload, context.player())))
             .playToServer(
                 FillTemporaryPseudoCraftingPayload.TYPE,
                 FillTemporaryPseudoCraftingPayload.STREAM_CODEC,
                 (payload, context) -> context.enqueueWork(() -> handle(payload, context.player())));
    }

    private static void handle(StartTemporaryPseudoCraftingPayload payload, Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)
            || !(serverPlayer.containerMenu instanceof CraftingTermMenu menu)
            || menu.containerId != payload.containerId()
            || !isConnected(menu)) {
            return;
        }

        try {
            var provider = new TemporaryPseudoCraftingProvider(payload.inputs(), payload.outputs());
            ((TemporaryPseudoCraftingTermMenu) menu).ae2cpi$startTemporaryPseudoCrafting(provider);
        } catch (RuntimeException exception) {
            AE2CraftingPlanImprove.LOGGER.warn(
                "Rejected invalid temporary pseudo crafting request from {}", serverPlayer.getGameProfile().getName(),
                exception);
        }
    }

    private static void handle(FillTemporaryPseudoCraftingPayload payload, Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)
            || !(serverPlayer.containerMenu instanceof CraftingTermMenu menu)
            || menu.containerId != payload.containerId()
            || !isConnected(menu)) {
            return;
        }

        try {
            validateRegisteredRecipe(menu, payload);
            new FillCraftingGridFromRecipePacket(payload.recipeId(), payload.ingredientTemplates(), false)
                .handleOnServer(serverPlayer);
            if (serverPlayer.containerMenu != menu || !isConnected(menu)) {
                return;
            }

            menu.getGridNode().getGrid().getStorageService().invalidateCache();
            var missingInputs = payload.missingInputs().isEmpty()
                ? collectMissingInputs(menu, getDesiredIngredients(menu, payload))
                : payload.missingInputs();
            if (missingInputs.isEmpty()) {
                return;
            }

            var provider = new TemporaryPseudoCraftingProvider(missingInputs, payload.outputs());
            ((TemporaryPseudoCraftingTermMenu) menu).ae2cpi$startTemporaryPseudoCrafting(provider);
        } catch (RuntimeException exception) {
            AE2CraftingPlanImprove.LOGGER.warn(
                "Rejected invalid temporary pseudo recipe transfer from {}",
                serverPlayer.getGameProfile().getName(), exception);
        }
    }

    private static void validateRegisteredRecipe(CraftingTermMenu menu,
                                                 FillTemporaryPseudoCraftingPayload payload) {
        if (payload.recipeId() == null) {
            return;
        }
        var holder = menu.getPlayer().level().getRecipeManager().byKey(payload.recipeId())
                         .orElseThrow(() -> new IllegalArgumentException("Unknown recipe id"));
        var recipe = holder.value();
        var result = recipe.getResultItem(menu.getPlayer().level().registryAccess());
        var resultKey = AEItemKey.of(result);
        var primaryOutput = payload.outputs().getFirst();
        if (payload.outputs().size() != 1 || resultKey == null
            || !resultKey.equals(primaryOutput.what()) || result.getCount() != primaryOutput.amount()) {
            throw new IllegalArgumentException("Temporary output does not match the registered recipe");
        }

        var ingredients = CraftingRecipeUtil.ensure3by3CraftingMatrix(recipe);
        var usedSlots = new boolean[ingredients.size()];
        var inputList = ListTraversal.randomAccess(payload.missingInputs());
        Object[] inputElements = ListTraversal.elements(inputList);
        for (int inputIndex = 0, inputCount = inputList.size(); inputIndex < inputCount; inputIndex++) {
            var input = ListTraversal.get(inputList, inputElements, inputIndex);
            if (!(input.what() instanceof AEItemKey itemKey)) {
                throw new IllegalArgumentException("Registered crafting recipes only accept item inputs");
            }
            for (long remaining = input.amount(); remaining > 0; remaining--) {
                boolean matched = false;
                var ingredientsList = ListTraversal.randomAccess(ingredients);
                Object[] ingredientsElements = ListTraversal.elements(ingredientsList);
                int ingredientsSize = ingredientsList.size();
                for (int slot = 0; slot < ingredientsSize; slot++) {
                    if (!usedSlots[slot] && ListTraversal.get(ingredientsList, ingredientsElements, slot).test(itemKey.toStack())) {
                        usedSlots[slot] = true;
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    throw new IllegalArgumentException("Temporary input does not match the registered recipe");
                }
            }
        }
    }

    static List<GenericStack> collectMissingInputs(CraftingTermMenu menu, List<Ingredient> ingredients) {
        var missing = new Object2LongLinkedOpenHashMap<AEItemKey>();
        var matrix = menu.getCraftingMatrix();
        int matrixSize = matrix.size();
        var ingredientsList2 = ListTraversal.randomAccess(ingredients);
        Object[] ingredientsElements2 = ListTraversal.elements(ingredientsList2);
        for (int i = 0; i < matrixSize; i++) {
            var ingredient = ListTraversal.get(ingredientsList2, ingredientsElements2, i);
            if (ingredient.isEmpty() || ingredient.test(matrix.getStackInSlot(i))) {
                continue;
            }
            var template = ingredient.getItems()[0];
            var key = AEItemKey.of(template);
            if (key != null) {
                long previous = missing.addTo(key, 1L);
                Math.addExact(previous, 1L);
            }
        }
        var result = new ObjectArrayList<GenericStack>(missing.size());
        for (var entryIterator = Object2LongMaps.fastIterator(missing); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            result.add(new GenericStack(entry.getKey(), entry.getLongValue()));
        }
        return List.copyOf(result);
    }

    private static NonNullList<Ingredient> getDesiredIngredients(CraftingTermMenu menu,
                                                                 FillTemporaryPseudoCraftingPayload payload) {
        if (payload.recipeId() != null) {
            var recipe = menu.getPlayer().level().getRecipeManager().byKey(payload.recipeId()).orElse(null);
            if (recipe != null) {
                return CraftingRecipeUtil.ensure3by3CraftingMatrix(recipe.value());
            }
        }

        var ingredients = NonNullList.withSize(FillTemporaryPseudoCraftingPayload.CRAFTING_GRID_SIZE, Ingredient.EMPTY);
        int ingredientsSize2 = ingredients.size();
        var ingredientTemplatesList = ListTraversal.randomAccess(payload.ingredientTemplates());
        Object[] ingredientTemplatesElements = ListTraversal.elements(ingredientTemplatesList);
        for (int i = 0; i < ingredientsSize2; i++) {
            var template = ListTraversal.get(ingredientTemplatesList, ingredientTemplatesElements, i);
            if (!template.isEmpty()) {
                ingredients.set(i, Ingredient.of(template));
            }
        }
        return ingredients;
    }

    private static boolean isConnected(CraftingTermMenu menu) {
        return menu.isValidMenu()
            && menu.getGridNode() != null
            && menu.getGridNode().getGrid() != null
            && menu.getLinkStatus().connected();
    }
}
