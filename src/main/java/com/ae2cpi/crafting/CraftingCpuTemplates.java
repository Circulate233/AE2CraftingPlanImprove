package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.crafting.execution.InputTemplate;
import com.ae2cpi.crafting.inv.ICraftingInventory;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.world.level.Level;

import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Template operations specialized for the planner's own inventory interface.
 */
public final class CraftingCpuTemplates {
    private CraftingCpuTemplates() {
    }

    public static Iterable<InputTemplate> getValidItemTemplates(ICraftingInventory inventory,
                                                                IPatternDetails.IInput input, Level level) {
        return () -> new Iterator<>() {
            private final GenericStack[] possibleInputs = input.getPossibleInputs();
            private final ObjectOpenHashSet<FuzzyInputKey> checkedInputs = new ObjectOpenHashSet<>();
            private int possibleInputIndex;
            private Iterator<AEKey> fuzzyIterator;
            private long fuzzyAmount;
            private InputTemplate next;

            @Override
            public boolean hasNext() {
                if (next == null) {
                    next = findNext();
                }
                return next != null;
            }

            @Override
            public InputTemplate next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                var result = next;
                next = null;
                return result;
            }

            private InputTemplate findNext() {
                while (true) {
                    while (fuzzyIterator != null && fuzzyIterator.hasNext()) {
                        var fuzzy = fuzzyIterator.next();
                        if (input.isValid(fuzzy, level)) {
                            return new InputTemplate(fuzzy, fuzzyAmount);
                        }
                    }
                    fuzzyIterator = null;
                    if (!advancePossibleInput()) {
                        return null;
                    }
                }
            }

            private boolean advancePossibleInput() {
                while (possibleInputIndex < possibleInputs.length) {
                    var stack = possibleInputs[possibleInputIndex++];
                    if (!checkedInputs.add(new FuzzyInputKey(stack.what(), stack.amount()))) {
                        continue;
                    }
                    fuzzyAmount = stack.amount();
                    fuzzyIterator = inventory.findFuzzyTemplates(stack.what()).iterator();
                    return true;
                }
                return false;
            }
        };
    }

    public static long extractTemplates(ICraftingInventory inventory, InputTemplate template, long multiplier) {
        long maxTotal = KeyAmounts.multiply(template.key(), template.amount(), multiplier);
        long extracted = inventory.extract(template.key(), maxTotal, Actionable.SIMULATE);
        if (extracted == 0 || template.amount() == 0) {
            return 0;
        }
        multiplier = wholeTemplateCount(extracted, template.amount());
        maxTotal = KeyAmounts.multiply(template.key(), template.amount(), multiplier);
        if (maxTotal == 0) {
            return 0;
        }
        extracted = inventory.extract(template.key(), maxTotal, Actionable.MODULATE);
        if (extracted != maxTotal) {
            throw new IllegalStateException("Failed to extract the simulated whole template amount");
        }
        return multiplier;
    }

    static long wholeTemplateCount(long available, long templateAmount) {
        return templateAmount <= 0 ? 0 : available / templateAmount;
    }

    private record FuzzyInputKey(Object primaryKey, long amount) {
        private FuzzyInputKey(AEKey key, long amount) {
            this(key.getPrimaryKey(), amount);
        }
    }
}
