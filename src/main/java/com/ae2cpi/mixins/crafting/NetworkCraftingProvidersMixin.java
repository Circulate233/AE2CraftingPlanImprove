package com.ae2cpi.mixins.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.helpers.patternprovider.PatternProviderLogic;
import appeng.me.service.helpers.NetworkCraftingProviders;
import com.ae2cpi.crafting.CraftingPlanningSnapshot;
import com.ae2cpi.crafting.CraftingProviderRevision;
import com.ae2cpi.crafting.CraftingProviderSnapshot;
import com.ae2cpi.crafting.execution.CraftingSupplierLocator;
import com.ae2cpi.util.MapTraversal;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mixin(NetworkCraftingProviders.class)
public abstract class NetworkCraftingProvidersMixin implements CraftingProviderRevision, CraftingProviderSnapshot {
    @Final
    @Shadow(remap = false)
    private Map<IGridNode, ?> craftingProviders;
    @Final
    @Shadow(remap = false)
    private List<?> globalProviders;
    @Final
    @Shadow(remap = false)
    private Map<IPatternDetails, ?> craftingMethods;
    @Final
    @Shadow(remap = false)
    private Map<AEKey, ?> craftableItems;
    @Final
    @Shadow(remap = false)
    private Map<AEKey, Integer> emitableItems;

    @Shadow(remap = false)
    public abstract Collection<IPatternDetails> getCraftingFor(AEKey whatToCraft);

    @Unique
    private volatile long ae2cpi$revision;

    @Unique
    private volatile Map<IPatternDetails, List<ICraftingProvider>> ae2cpi$providerSnapshot = Map.of();

    @Unique
    private volatile CraftingPlanningSnapshot ae2cpi$planningSnapshot = CraftingPlanningSnapshot.EMPTY;

    @Unique
    private final Map<ICraftingProvider, CraftingPlanningSnapshot.ProviderInfo> ae2cpi$providerInfo =
        new Reference2ObjectOpenHashMap<>();

    /**
     * Provider mutations all funnel through the four add/remove methods (provider nodes, global providers, and pattern
     * refreshes are implemented as a remove followed by an add). Rebuilding the immutable snapshot only on those
     * mutation paths keeps the copy cost proportional to actual changes instead of the tick cadence.
     */
    @Inject(method = "addProvider(Lappeng/api/networking/IGridNode;)V", at = @At("TAIL"), require = 1, remap = false)
    private void ae2cpi$rebuildSnapshotAfterNodeAdd(IGridNode node, CallbackInfo callback) {
        var provider = node.getService(ICraftingProvider.class);
        if (provider != null) {
            ae2cpi$providerInfo.put(provider, CraftingPlanningSnapshot.providerInfo(
                ae2cpi$getMachineGroup(provider), CraftingSupplierLocator.resolveLocation(node)));
        }
        ae2cpi$rebuildSnapshot();
    }

    @Inject(method = "addProvider(Lappeng/api/networking/crafting/ICraftingProvider;)V",
        at = @At("TAIL"), require = 1, remap = false)
    private void ae2cpi$rebuildSnapshotAfterGlobalAdd(ICraftingProvider provider, CallbackInfo callback) {
        ae2cpi$providerInfo.put(provider, CraftingPlanningSnapshot.providerInfo(
            ae2cpi$getMachineGroup(provider), null));
        ae2cpi$rebuildSnapshot();
    }

    @Inject(method = "removeProvider(Lappeng/api/networking/IGridNode;)V", at = @At("TAIL"), require = 1, remap = false)
    private void ae2cpi$rebuildSnapshotAfterNodeRemove(IGridNode node, CallbackInfo callback) {
        var provider = node.getService(ICraftingProvider.class);
        if (provider != null) {
            ae2cpi$providerInfo.remove(provider);
        }
        ae2cpi$rebuildSnapshot();
    }

    @Inject(method = "removeProvider(Lappeng/api/networking/crafting/ICraftingProvider;)V",
        at = @At("TAIL"), require = 1, remap = false)
    private void ae2cpi$rebuildSnapshotAfterGlobalRemove(ICraftingProvider provider, CallbackInfo callback) {
        ae2cpi$providerInfo.remove(provider);
        ae2cpi$rebuildSnapshot();
    }

    @Unique
    private void ae2cpi$rebuildSnapshot() {
        var snapshot = new Object2ObjectOpenHashMap<IPatternDetails, List<ICraftingProvider>>(this.craftingMethods.size());
        for (var entryIterator = MapTraversal.fastIterator(this.craftingMethods); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            snapshot.put(entry.getKey(),
                List.copyOf(((CraftingProviderListAccessor) entry.getValue()).ae2cpi$getProviders()));
        }
        this.ae2cpi$providerSnapshot = Map.copyOf(snapshot);
        var patternsByOutput = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>(this.craftableItems.size());
        for (var output : this.craftableItems.keySet()) {
            patternsByOutput.put(output, List.copyOf(getCraftingFor(output)));
        }
        // Read the same registered priorities that AE2 sorted by, including duplicate recipes.
        var priorities = new Reference2IntOpenHashMap<ICraftingProvider>();
        for (var states : List.of(craftingProviders.values(), globalProviders)) {
            for (var state : states) {
                var registered = (CraftingProviderStateAccessor) state;
                priorities.put(registered.ae2cpi$getProvider(), registered.ae2cpi$getPriority());
            }
        }
        this.ae2cpi$planningSnapshot = new CraftingPlanningSnapshot(
            patternsByOutput, this.emitableItems.keySet(), snapshot, this.ae2cpi$providerInfo, pattern -> {
                int highest = Integer.MIN_VALUE;
                for (var provider : snapshot.getOrDefault(pattern, List.of())) {
                    highest = Math.max(highest, priorities.getInt(provider));
                }
                return highest;
            });
        this.ae2cpi$revision = Math.incrementExact(this.ae2cpi$revision);
    }

    @Override
    public long ae2cpi$getRevision() {
        return this.ae2cpi$revision;
    }

    @Override
    public List<ICraftingProvider> ae2cpi$getProvidersSnapshot(IPatternDetails pattern) {
        return this.ae2cpi$providerSnapshot.getOrDefault(pattern, List.of());
    }

    @Override
    public CraftingPlanningSnapshot ae2cpi$getPlanningSnapshot() {
        return this.ae2cpi$planningSnapshot;
    }

    @Unique
    private static PatternContainerGroup ae2cpi$getMachineGroup(ICraftingProvider provider) {
        return provider instanceof PatternProviderLogic logic
            ? logic.getTerminalGroup()
            : PatternContainerGroup.nothing();
    }
}
