package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.world.level.Level;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable inputs used to replay display metadata without accessing the live network.
 */
public final class CraftingMetadataReplayContext {
    private final Level level;
    private final GenericStack output;
    private final CalculationStrategy strategy;
    private final NetworkCraftingSimulationState networkInventory;
    private final CraftingPlanningSnapshot planningSnapshot;
    private final List<IPatternDetails> additionalPatterns;
    private final List<ICraftingProvider> temporaryProviders;
    private final Map<IPatternDetails, CompatibilityFlags> compatibilityFlags;
    private final long recursiveIngredientReserveAmount;
    private final boolean graphOptimizationEnabled;
    private final long calculatedAmount;
    private final boolean greedy;
    private final Map<AEKey, IPatternDetails> choices;

    public CraftingMetadataReplayContext(Level level, GenericStack output, CalculationStrategy strategy,
                                         NetworkCraftingSimulationState networkInventory,
                                         CraftingPlanningSnapshot planningSnapshot,
                                         List<IPatternDetails> additionalPatterns,
                                         List<ICraftingProvider> temporaryProviders,
                                         Map<IPatternDetails, CompatibilityFlags> compatibilityFlags,
                                         long recursiveIngredientReserveAmount,
                                         boolean graphOptimizationEnabled,
                                         long calculatedAmount, boolean greedy,
                                         Map<AEKey, IPatternDetails> choices) {
        this.level = level;
        this.output = output;
        this.strategy = strategy;
        this.networkInventory = networkInventory;
        this.planningSnapshot = planningSnapshot;
        this.additionalPatterns = List.copyOf(additionalPatterns);
        this.temporaryProviders = List.copyOf(temporaryProviders);
        this.compatibilityFlags = Collections.unmodifiableMap(new Reference2ObjectOpenHashMap<>(compatibilityFlags));
        this.recursiveIngredientReserveAmount = recursiveIngredientReserveAmount;
        this.graphOptimizationEnabled = graphOptimizationEnabled;
        this.calculatedAmount = calculatedAmount;
        this.greedy = greedy;
        this.choices = Map.copyOf(choices);
    }

    ImprovedCraftingCalculation createCalculation() {
        return ImprovedCraftingCalculation.replay(this);
    }

    Level level() {
        return level;
    }

    GenericStack output() {
        return output;
    }

    CalculationStrategy strategy() {
        return strategy;
    }

    NetworkCraftingSimulationState networkInventory() {
        return networkInventory;
    }

    CraftingPlanningSnapshot planningSnapshot() {
        return planningSnapshot;
    }

    List<IPatternDetails> additionalPatterns() {
        return additionalPatterns;
    }

    List<ICraftingProvider> temporaryProviders() {
        return temporaryProviders;
    }

    Map<IPatternDetails, CompatibilityFlags> compatibilityFlags() {
        return compatibilityFlags;
    }

    long recursiveIngredientReserveAmount() {
        return recursiveIngredientReserveAmount;
    }

    boolean graphOptimizationEnabled() {
        return graphOptimizationEnabled;
    }

    boolean greedy() {
        return greedy;
    }

    Map<AEKey, IPatternDetails> choices() {
        return choices;
    }

    long calculatedAmount() {
        return calculatedAmount;
    }

    public record CompatibilityFlags(boolean pseudo, boolean finalOutputPseudo) {
    }
}
