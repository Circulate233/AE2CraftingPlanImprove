package com.ae2cpi.crafting;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import java.util.List;
import java.util.UUID;

/** Evaluates the same result hooks as the 1.21.1 molecular assembler on the recipe callback thread. */
final class CraftingEventSimulation {
    private static final GameProfile PROFILE = new GameProfile(
        UUID.fromString("0ae2a7ce-9a52-4b7e-8b1c-6f6f51e2a0be"), "[AE2]");
    private SimulatedCraftingLevel level;
    private SimulatedPlayer player;

    ItemStack process(ItemStack output, List<ItemStack> grid, Level realLevel) {
        if (!(realLevel instanceof ServerLevel serverLevel) || output.isEmpty()) return output;
        if (level == null) {
            level = new SimulatedCraftingLevel(serverLevel);
            player = new SimulatedPlayer(serverLevel, level);
        }
        output.onCraftedBySystem(level);
        NeoForge.EVENT_BUS.post(new PlayerEvent.ItemCraftedEvent(player, output,
            new SimpleContainer(grid.toArray(ItemStack[]::new))));
        return output;
    }

    private static final class SimulatedPlayer extends FakePlayer {
        SimulatedPlayer(ServerLevel realLevel, Level simulation) {
            super(realLevel, PROFILE);
            setLevel(simulation);
        }
    }
}
