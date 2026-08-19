package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.AEKeyFilter;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable provider and pattern view rebuilt only when the network provider set changes.
 */
public final class CraftingPlanningSnapshot {
    public static final CraftingPlanningSnapshot EMPTY = new CraftingPlanningSnapshot(
        Map.of(), Set.of(), Map.of(), Map.of());

    private static final Comparator<PatternContainerGroup> MACHINE_GROUP_COMPARATOR =
        Comparator.comparing(group -> group.name().getString().toLowerCase(Locale.ROOT));

    private final Map<AEKey, List<IPatternDetails>> patternsByOutput;
    private final Set<AEKey> emittableKeys;
    private final Map<IPatternDetails, List<ICraftingProvider>> providersByPattern;
    private final Map<ICraftingProvider, ProviderInfo> providerInfo;
    private final KeyCounter craftableKeys = new KeyCounter();

    public CraftingPlanningSnapshot(Map<AEKey, List<IPatternDetails>> patternsByOutput,
                                    Set<AEKey> emittableKeys,
                                    Map<IPatternDetails, List<ICraftingProvider>> providersByPattern,
                                    Map<ICraftingProvider, ProviderInfo> providerInfo) {
        var frozenPatterns = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>(patternsByOutput.size());
        for (var entry : patternsByOutput.entrySet()) {
            frozenPatterns.put(entry.getKey(), List.copyOf(entry.getValue()));
            craftableKeys.add(entry.getKey(), 1);
        }
        this.patternsByOutput = Map.copyOf(frozenPatterns);
        this.emittableKeys = Set.copyOf(emittableKeys);

        var frozenProviders = new Reference2ObjectOpenHashMap<IPatternDetails, List<ICraftingProvider>>();
        for (var entry : providersByPattern.entrySet()) {
            frozenProviders.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.providersByPattern = immutableIdentityMap(frozenProviders);
        this.providerInfo = immutableIdentityMap(providerInfo);
    }

    private static <K, V> Map<K, V> immutableIdentityMap(Map<K, V> source) {
        var copy = new IdentityHashMap<K, V>(source);
        return Collections.unmodifiableMap(copy);
    }

    public List<IPatternDetails> getCraftingFor(AEKey what) {
        return patternsByOutput.getOrDefault(what, List.of());
    }

    public boolean canEmitFor(AEKey what) {
        return emittableKeys.contains(what);
    }

    public @Nullable AEKey getFuzzyCraftable(AEKey what, AEKeyFilter filter) {
        for (var candidate : craftableKeys.findFuzzy(what, appeng.api.config.FuzzyMode.IGNORE_ALL)) {
            if (filter.matches(candidate.getKey())) {
                return candidate.getKey();
            }
        }
        return null;
    }

    public CraftingTreeProcess.MachineInfo getMachineInfo(IPatternDetails pattern) {
        var providers = providersByPattern.getOrDefault(pattern, List.of());
        var entries = new ArrayList<StableGroupedLocations.Entry<PatternContainerGroup,
            CraftingSupplierLocation>>(providers.size());
        for (var provider : providers) {
            if (provider instanceof TemporaryPseudoCraftingProvider) {
                continue;
            }
            var info = providerInfo.get(provider);
            if (info != null) {
                entries.add(new StableGroupedLocations.Entry<>(info.group(), info.location()));
            }
        }
        var grouped = StableGroupedLocations.collect(entries, MACHINE_GROUP_COMPARATOR);
        var groups = new ArrayList<PatternContainerGroup>(grouped.groups().size());
        var locations = new LinkedHashMap<PatternContainerGroup, List<CraftingSupplierLocation>>();
        for (var sourceGroup : grouped.groups()) {
            var group = copyGroup(sourceGroup);
            groups.add(group);
            locations.put(group, grouped.locations().get(sourceGroup));
        }
        return new CraftingTreeProcess.MachineInfo(groups, locations);
    }

    public static ProviderInfo providerInfo(PatternContainerGroup group,
                                            @Nullable CraftingSupplierLocation location) {
        return new ProviderInfo(copyGroup(group), location);
    }

    private static PatternContainerGroup copyGroup(PatternContainerGroup source) {
        List<Component> tooltip = source.tooltip().stream()
            .map(component -> (Component) component.copy())
            .toList();
        return new PatternContainerGroup(source.icon(), source.name().copy(), tooltip);
    }

    public record ProviderInfo(PatternContainerGroup group,
                               @Nullable CraftingSupplierLocation location) {
    }
}
