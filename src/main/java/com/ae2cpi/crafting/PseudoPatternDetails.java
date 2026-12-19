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
    private final List<GenericStack> outputs;
    private final boolean temporary;

    private PseudoPatternDetails(IPatternDetails delegate, boolean temporary) {
        this.delegate = delegate;
        this.temporary = temporary;
        // The player keeps all manual recipe by-products. CPU tasks and pending work see only the display item.
        this.outputs = temporary ? List.of(delegate.getPrimaryOutput()) : delegate.getOutputs();
    }

    public static IPatternDetails wrap(IPatternDetails details) {
        if (!(details instanceof AEProcessingPattern)) {
            return details;
        }
        return new PseudoPatternDetails(details, false);
    }

    static IPatternDetails temporary(AEProcessingPattern details) {
        return new PseudoPatternDetails(details, true);
    }

    public static boolean isTemporary(IPatternDetails details) {
        return details instanceof PseudoPatternDetails pseudo && pseudo.temporary;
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
        return outputs;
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
        return obj instanceof PseudoPatternDetails other && temporary == other.temporary && delegate.equals(other.delegate);
    }

    @Override
    public int hashCode() {
        return 31 * delegate.hashCode() + (temporary ? 2 : 1);
    }

    @Override
    public String toString() {
        return "PseudoPatternDetails[delegate=" + delegate + "]";
    }
}
