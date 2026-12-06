package com.ae2cpi.crafting.execution;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.parts.IPartHost;
import appeng.api.stacks.AEKey;
import appeng.parts.AEBasePart;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Function;

public final class CraftingSupplierLocator {
    private CraftingSupplierLocator() {
    }

    public static List<CraftingSupplierLocation> collectMatchingProviderLocations(
        AEKey target, Iterable<IPatternDetails> patterns,
        Function<IPatternDetails, Iterable<ICraftingProvider>> providersForPattern,
        Function<ICraftingProvider, @Nullable CraftingSupplierLocation> locationResolver) {
        var locations = new ObjectLinkedOpenHashSet<CraftingSupplierLocation>();
        for (var pattern : patterns) {
            if (!patternProducesTarget(pattern, target)) {
                continue;
            }
            for (var provider : providersForPattern.apply(pattern)) {
                var location = locationResolver.apply(provider);
                if (location != null) {
                    locations.add(location);
                }
            }
        }
        return List.copyOf(locations);
    }

    public static List<CraftingSupplierLocation> collectMatchingProviderLocations(
        IGrid grid, AEKey target, Iterable<IPatternDetails> patterns,
        Function<IPatternDetails, Iterable<ICraftingProvider>> providersForPattern) {
        return collectMatchingProviderLocations(target, patterns, providersForPattern,
            provider -> resolveLocation(grid, provider));
    }

    public static @Nullable CraftingSupplierLocation resolveLocation(IGrid grid, ICraftingProvider provider) {
        for (var node : grid.getNodes()) {
            if (node.getService(ICraftingProvider.class) == provider) {
                return resolveLocation(node);
            }
        }
        return null;
    }

    public static boolean patternProducesTarget(IPatternDetails pattern, AEKey target) {
        var outputList = ListTraversal.randomAccess(pattern.getOutputs());
        Object[] outputElements = ListTraversal.elements(outputList);
        for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
            var output = ListTraversal.get(outputList, outputElements, outputIndex);
            if (target.matches(output)) return true;
        }
        return false;
    }

    static <T> List<T> distinctInEncounterOrder(Iterable<T> values) {
        var distinct = new ObjectLinkedOpenHashSet<T>();
        for (var value : values) {
            distinct.add(value);
        }
        return List.copyOf(distinct);
    }

    public static @Nullable CraftingSupplierLocation resolveLocation(IGridNode node) {
        BlockPos position = resolveBlockPos(node.getOwner());
        return position == null ? null : new CraftingSupplierLocation(node.getLevel().dimension(), position);
    }

    private static @Nullable BlockPos resolveBlockPos(Object owner) {
        if (owner instanceof BlockEntity blockEntity) {
            return blockEntity.getBlockPos();
        }
        if (owner instanceof Entity entity) {
            return entity.blockPosition();
        }
        if (owner instanceof IPartHost partHost) {
            return partHost.getLocation().getPos();
        }
        if (owner instanceof AEBasePart part && part.getHost() != null) {
            return part.getHost().getLocation().getPos();
        }
        return null;
    }
}
