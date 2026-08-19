package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.pattern.AEProcessingPattern;

import java.util.List;

public record TemporaryPseudoCraftingProvider(IPatternDetails pattern) implements ICraftingProvider {

    public TemporaryPseudoCraftingProvider(List<GenericStack> inputs, List<GenericStack> outputs) {
        this(createPattern(inputs, outputs));
    }

    public TemporaryPseudoCraftingProvider {
        var basePattern = PseudoPatternDetails.unwrap(pattern);
        if (!(basePattern instanceof AEProcessingPattern)) {
            throw new IllegalArgumentException("Temporary pseudo patterns must be processing patterns");
        }
        pattern = PseudoPatternDetails.wrap(basePattern);
    }

    private static IPatternDetails createPattern(List<GenericStack> inputs, List<GenericStack> outputs) {
        var definition = AEItemKey.of(PatternDetailsHelper.encodeProcessingPattern(inputs, outputs));
        if (definition == null) {
            throw new IllegalArgumentException("Failed to create temporary pseudo pattern definition");
        }
        return new AEProcessingPattern(definition);
    }

    @Override
    public List<IPatternDetails> getAvailablePatterns() {
        return List.of(pattern);
    }

    @Override
    public int getPatternPriority() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean pushPattern(IPatternDetails patternDetails, KeyCounter[] inputHolder) {
        return matches(patternDetails);
    }

    @Override
    public boolean isBusy() {
        return false;
    }

    private boolean matches(IPatternDetails candidate) {
        return PseudoPatternDetails.unwrap(candidate).getDefinition()
                                   .equals(PseudoPatternDetails.unwrap(pattern).getDefinition());
    }
}
