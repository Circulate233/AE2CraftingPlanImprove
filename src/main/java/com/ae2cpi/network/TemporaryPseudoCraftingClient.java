package com.ae2cpi.network;

import appeng.api.stacks.GenericStack;
import appeng.menu.me.items.CraftingTermMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Client API for temporary recipe transfers.
 */
public final class TemporaryPseudoCraftingClient {
    private TemporaryPseudoCraftingClient() {
    }

    public static void send(List<GenericStack> inputs, List<GenericStack> outputs) {
        var menu = currentCraftingTerminal();
        if (menu != null) {
            PacketDistributor.sendToServer(
                new StartTemporaryPseudoCraftingPayload(menu.containerId, inputs, outputs));
        }
    }

    public static void fillAndSend(CraftingTermMenu menu, @Nullable ResourceLocation recipeId,
                                   NonNullList<ItemStack> ingredientTemplates,
                                   List<GenericStack> missingInputs, List<GenericStack> outputs) {
        if (menu == currentCraftingTerminal()) {
            PacketDistributor.sendToServer(new FillTemporaryPseudoCraftingPayload(
                menu.containerId, recipeId, ingredientTemplates, missingInputs, outputs));
        }
    }

    private static @Nullable CraftingTermMenu currentCraftingTerminal() {
        var player = Minecraft.getInstance().player;
        return player != null && player.containerMenu instanceof CraftingTermMenu menu ? menu : null;
    }
}
