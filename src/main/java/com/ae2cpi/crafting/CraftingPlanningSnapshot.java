package com.ae2cpi.crafting;

import appeng.api.config.FuzzyMode;
import appeng.api.crafting.IPatternDetails;
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.AEKeyFilter;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

/**
 * Immutable provider and pattern view rebuilt only when the network provider set changes.
 */
public final class CraftingPlanningSnapshot {
    public static final CraftingPlanningSnapshot EMPTY = new CraftingPlanningSnapshot(
        Map.of(), Set.of(), Map.of(), Map.of());

    private static final Comparator<PatternContainerGroup> MACHINE_GROUP_COMPARATOR =
        Comparator.comparing(group -> group.name().getString().toLowerCase(Locale.ROOT));

    private final Map<AEKey, List<IPatternDetails>> patternsByOutput;
    private final Object2IntOpenHashMap<AEKey> topPriorityCounts = new Object2IntOpenHashMap<>();
    private final Set<AEKey> emittableKeys;
    private final Map<IPatternDetails, List<ICraftingProvider>> providersByPattern;
    private final Map<ICraftingProvider, ProviderInfo> providerInfo;
    private final KeyCounter craftableKeys = new KeyCounter();

    public CraftingPlanningSnapshot(Map<AEKey, List<IPatternDetails>> patternsByOutput,
                                    Set<AEKey> emittableKeys,
                                    Map<IPatternDetails, List<ICraftingProvider>> providersByPattern,
                                    Map<ICraftingProvider, ProviderInfo> providerInfo) {
        this(patternsByOutput, emittableKeys, providersByPattern, providerInfo, pattern -> 0);
    }

    public CraftingPlanningSnapshot(Map<AEKey, List<IPatternDetails>> patternsByOutput,
                                    Set<AEKey> emittableKeys,
                                    Map<IPatternDetails, List<ICraftingProvider>> providersByPattern,
                                    Map<ICraftingProvider, ProviderInfo> providerInfo,
                                    ToIntFunction<IPatternDetails> priority) {
        var frozenPatterns = new Object2ObjectOpenHashMap<AEKey, List<IPatternDetails>>(patternsByOutput.size());
        for (var entryIterator = MapTraversal.fastIterator(patternsByOutput); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            var patterns = entry.getValue();
            frozenPatterns.put(entry.getKey(), ObjectList.of(patterns.toArray(IPatternDetails[]::new)));
            if (patterns.size() > 1) {
                int top = priority.applyAsInt(patterns.getFirst());
                int count = 1;
                while (count < patterns.size() && priority.applyAsInt(patterns.get(count)) == top) count++;
                topPriorityCounts.put(entry.getKey(), count);
            }
            craftableKeys.add(entry.getKey(), 1);
        }
        this.patternsByOutput = Map.copyOf(frozenPatterns);
        this.emittableKeys = Set.copyOf(emittableKeys);

        var frozenProviders = new Reference2ObjectOpenHashMap<IPatternDetails, List<ICraftingProvider>>();
        for (var entryIterator2 = MapTraversal.fastIterator(providersByPattern); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            frozenProviders.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.providersByPattern = immutableIdentityMap(frozenProviders);
        this.providerInfo = immutableIdentityMap(providerInfo);
    }

    private static <K, V> Map<K, V> immutableIdentityMap(Map<K, V> source) {
        var copy = new Reference2ObjectOpenHashMap<K, V>(source);
        return Collections.unmodifiableMap(copy);
    }

    public List<IPatternDetails> getCraftingFor(AEKey what) {
        return patternsByOutput.getOrDefault(what, ObjectList.of());
    }

    /** Only the registered, highest-priority group may replace an incomplete plan. */
    public boolean hasTopPriority(AEKey output, IPatternDetails candidate) {
        var patterns = getCraftingFor(output);
        int count = patterns.size() <= 1 ? patterns.size() : topPriorityCounts.getInt(output);
        for (int i = 0; i < count; i++) {
            if (patterns.get(i) == candidate) return true;
        }
        return false;
    }

    public boolean canEmitFor(AEKey what) {
        return emittableKeys.contains(what);
    }

    private static PatternContainerGroup copyGroup(PatternContainerGroup source) {
        var tooltip = new ObjectArrayList<Component>(source.tooltip().size());
        var componentList = ListTraversal.randomAccess(source.tooltip());
        Object[] componentElements = ListTraversal.elements(componentList);
        for (int componentIndex = 0, componentCount = componentList.size(); componentIndex < componentCount; componentIndex++) {
            var component = ListTraversal.get(componentList, componentElements, componentIndex);
            tooltip.add(component.copy());
        }
        return new PatternContainerGroup(source.icon(), source.name().copy(), ObjectLists.unmodifiable(tooltip));
    }

    public @Nullable AEKey getFuzzyCraftable(AEKey what, AEKeyFilter filter) {
        for (var candidate : craftableKeys.findFuzzy(what, FuzzyMode.IGNORE_ALL)) {
            if (filter.matches(candidate.getKey())) {
                return candidate.getKey();
            }
        }
        return null;
    }

    public static ProviderInfo providerInfo(PatternContainerGroup group,
                                            @Nullable CraftingSupplierLocation location) {
        return new ProviderInfo(copyGroup(group), location);
    }

    public CraftingTreeProcess.MachineInfo getMachineInfo(IPatternDetails pattern) {
        var providers = providersByPattern.getOrDefault(pattern, List.of());
        var entries = new ObjectArrayList<StableGroupedLocations.Entry<PatternContainerGroup,
            CraftingSupplierLocation>>(providers.size());
        var providerList = ListTraversal.randomAccess(providers);
        Object[] providerElements = ListTraversal.elements(providerList);
        for (int providerIndex = 0, providerCount = providerList.size(); providerIndex < providerCount; providerIndex++) {
            var provider = ListTraversal.get(providerList, providerElements, providerIndex);
            if (provider instanceof TemporaryPseudoCraftingProvider) {
                continue;
            }
            var info = providerInfo.get(provider);
            if (info != null) {
                entries.add(new StableGroupedLocations.Entry<>(info.group(), info.location()));
            }
        }
        var grouped = StableGroupedLocations.collect(entries, MACHINE_GROUP_COMPARATOR);
        var groups = new ObjectArrayList<PatternContainerGroup>(grouped.groups().size());
        var locations = new Object2ObjectLinkedOpenHashMap<PatternContainerGroup, List<CraftingSupplierLocation>>();
        var sourceGroupList = ListTraversal.randomAccess(grouped.groups());
        Object[] sourceGroupElements = ListTraversal.elements(sourceGroupList);
        for (int sourceGroupIndex = 0, sourceGroupCount = sourceGroupList.size(); sourceGroupIndex < sourceGroupCount; sourceGroupIndex++) {
            var sourceGroup = ListTraversal.get(sourceGroupList, sourceGroupElements, sourceGroupIndex);
            var group = copyGroup(sourceGroup);
            groups.add(group);
            locations.put(group, grouped.locations().get(sourceGroup));
        }
        return new CraftingTreeProcess.MachineInfo(groups, locations);
    }

    public record ProviderInfo(PatternContainerGroup group,
                               @Nullable CraftingSupplierLocation location) {
    }
}
