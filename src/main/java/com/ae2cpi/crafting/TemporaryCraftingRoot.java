package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;
import com.ae2cpi.crafting.graph.LocalDisplayFragment;
import com.mojang.serialization.MapCodec;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;

/** All requested materials are simultaneous inputs to one private, non-emittable planning target. */
final class TemporaryCraftingRoot implements IPatternDetails, StaticProcessingPattern {
    private final IPatternDetails placeholder;
    private final List<GenericStack> outputs;

    TemporaryCraftingRoot(IPatternDetails placeholder) {
        this.placeholder = placeholder;
        outputs = List.of(new GenericStack(new PlanningKey(), placeholder.getPrimaryOutput().amount()));
    }

    IPatternDetails placeholder() {
        return placeholder;
    }

    @Override public AEItemKey getDefinition() { return placeholder.getDefinition(); }
    @Override public IInput[] getInputs() { return placeholder.getInputs(); }
    @Override public List<GenericStack> getOutputs() { return outputs; }

    List<CraftingDispatchOrder.Batch> replaceInOrder(List<CraftingDispatchOrder.Batch> order) {
        if (order.isEmpty()) return order;
        var result = new ObjectArrayList<>(order);
        for (int i = 0; i < order.size(); i++) {
            var batch = order.get(i);
            var steps = batch.steps();
            for (int j = 0; j < steps.size(); j++) {
                var step = steps.get(j);
                if (step.pattern() != this) continue;
                var updated = new ObjectArrayList<>(steps);
                updated.set(j, new CraftingDispatchOrder.Step(placeholder, step.crafts()));
                result.set(i, new CraftingDispatchOrder.Batch(updated, batch.repetitions(), batch.ordered()));
                return List.copyOf(result);
            }
        }
        throw new IllegalStateException("Temporary delivery is missing from the dispatch order");
    }

    // Both graph replay and repaired/legacy trees keep the private root until metadata is materialized.
    CraftingGraphDisplaySnapshot replaceInDisplay(CraftingGraphDisplaySnapshot graph) {
        var nodes = new ObjectArrayList<>(graph.nodes());
        var root = nodes.getFirst();
        var output = placeholder.getPrimaryOutput();
        var local = root.localDisplay();
        if (local != null) {
            var processes = new ObjectArrayList<>(local.processes());
            for (int i = 0; i < processes.size(); i++) {
                var process = processes.get(i);
                if (process.pattern() == this) {
                    processes.set(i, new LocalDisplayFragment.Process(process.times(), placeholder,
                        process.machines(), process.locations(), process.inputs()));
                }
            }
            local = new LocalDisplayFragment(output.what(), local.amount(), local.missing(), processes);
        }
        nodes.set(0, new CraftingGraphDisplaySnapshot.Node(output.what(), root.pattern() == this ? placeholder : root.pattern(),
            root.outputPerCraft(), root.demandAmount(), root.craftTimes(), root.executed(), root.inputs(),
            root.machines(), root.machineLocations(), local, root.external(), root.missing(),
            root.componentId(), root.componentOrder()));
        return new CraftingGraphDisplaySnapshot(output.what(), graph.requestedAmount(), nodes);
    }

    private static final class PlanningKey extends AEKey {
        private static final AEKeyType TYPE = new AEKeyType(ResourceLocation.fromNamespaceAndPath("ae2cpi", "temporary"),
            PlanningKey.class, Component.literal("Temporary crafting request")) {
            @Override public MapCodec<? extends AEKey> codec() { throw new UnsupportedOperationException(); }
            @Override public AEKey readFromPacket(RegistryFriendlyByteBuf input) { throw new UnsupportedOperationException(); }
        };

        @Override public AEKeyType getType() { return TYPE; }
        @Override public AEKey dropSecondary() { return this; }
        @Override public Object getPrimaryKey() { return this; }
        @Override public ResourceLocation getId() { return TYPE.getId(); }
        @Override public boolean hasComponents() { return false; }
        @Override protected Component computeDisplayName() { return TYPE.getDescription(); }
        @Override public CompoundTag toTag(HolderLookup.Provider registries) { throw new UnsupportedOperationException(); }
        @Override public void writeToPacket(RegistryFriendlyByteBuf output) { throw new UnsupportedOperationException(); }
        @Override public void addDrops(long amount, List<ItemStack> drops, Level level, BlockPos pos) {
            throw new UnsupportedOperationException();
        }
    }
}
