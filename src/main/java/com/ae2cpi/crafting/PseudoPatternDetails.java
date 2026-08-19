package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsTooltip;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.pattern.AEProcessingPattern;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

public final class PseudoPatternDetails implements IPatternDetails {
    private final IPatternDetails delegate;

    private PseudoPatternDetails(IPatternDetails delegate) {
        this.delegate = delegate;
    }

    public static IPatternDetails wrap(IPatternDetails details) {
        if (!(details instanceof AEProcessingPattern)) {
            return details;
        }
        return new PseudoPatternDetails(details);
    }

    public static boolean isPseudo(IPatternDetails details) {
        return details instanceof PseudoPatternDetails;
    }

    public static IPatternDetails unwrap(IPatternDetails details) {
        return details instanceof PseudoPatternDetails pseudo ? pseudo.delegate : details;
    }

    @Override
    public AEItemKey getDefinition() {
        return delegate.getDefinition();
    }

    @Override
    public IInput[] getInputs() {
        return delegate.getInputs();
    }

    @Override
    public List<GenericStack> getOutputs() {
        return delegate.getOutputs();
    }

    @Override
    public boolean supportsPushInputsToExternalInventory() {
        return delegate.supportsPushInputsToExternalInventory();
    }

    @Override
    public void pushInputsToExternalInventory(KeyCounter[] inputHolder, PatternInputSink inputSink) {
        delegate.pushInputsToExternalInventory(inputHolder, inputSink);
    }

    @Override
    public PatternDetailsTooltip getTooltip(Level level, TooltipFlag flags) {
        return delegate.getTooltip(level, flags);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PseudoPatternDetails other && delegate.equals(other.delegate);
    }

    @Override
    public int hashCode() {
        return 31 * delegate.hashCode() + 1;
    }

    @Override
    public String toString() {
        return "PseudoPatternDetails[delegate=" + delegate + "]";
    }
}
