package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.crafting.pattern.AEProcessingPattern;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Compatibility hooks for fork-only providers, patterns and pseudo-pattern semantics.
 */
public final class CraftingCompatibilityRegistry {
    public static boolean supportsStaticExecution(IPatternDetails pattern) {
        return pattern instanceof AEProcessingPattern || pattern instanceof StaticProcessingPattern;
    }
    private static final CopyOnWriteArrayList<Extension> EXTENSIONS = new CopyOnWriteArrayList<>();
    private static final AtomicLong REVISION = new AtomicLong();

    private CraftingCompatibilityRegistry() {
    }

    public static AutoCloseable register(Extension extension) {
        EXTENSIONS.add(Objects.requireNonNull(extension, "extension"));
        REVISION.incrementAndGet();
        return () -> {
            if (EXTENSIONS.remove(extension)) {
                REVISION.incrementAndGet();
            }
        };
    }

    public static boolean hasExtensions() {
        return !EXTENSIONS.isEmpty();
    }

    public static long revision() {
        return REVISION.get();
    }

    public static List<IPatternDetails> additionalPatterns(ICraftingSimulationRequester requester) {
        var temporary = requester instanceof TemporaryPseudoCraftingRequester temporaryRequester
            ? List.of(temporaryRequester.provider().pattern())
            : List.<IPatternDetails>of();
        if (EXTENSIONS.isEmpty()) {
            return temporary;
        }
        var result = new ObjectArrayList<IPatternDetails>(temporary);
        var extensionList = ListTraversal.randomAccess(EXTENSIONS);
        Object[] extensionElements = ListTraversal.elements(extensionList);
        for (int extensionIndex = 0, extensionCount = extensionList.size(); extensionIndex < extensionCount; extensionIndex++) {
            var extension = ListTraversal.get(extensionList, extensionElements, extensionIndex);
            result.addAll(extension.additionalPatterns(requester));
        }
        return ObjectLists.unmodifiable(result);
    }

    public static List<ICraftingProvider> additionalProviders(ICraftingSimulationRequester requester) {
        var temporary = requester instanceof TemporaryPseudoCraftingRequester temporaryRequester
            ? List.<ICraftingProvider>of(temporaryRequester.provider())
            : List.<ICraftingProvider>of();
        if (EXTENSIONS.isEmpty()) {
            return temporary;
        }
        var result = new ObjectArrayList<ICraftingProvider>(temporary);
        var extensionList2 = ListTraversal.randomAccess(EXTENSIONS);
        Object[] extensionElements2 = ListTraversal.elements(extensionList2);
        for (int extensionIndex2 = 0, extensionCount2 = extensionList2.size(); extensionIndex2 < extensionCount2; extensionIndex2++) {
            var extension = ListTraversal.get(extensionList2, extensionElements2, extensionIndex2);
            result.addAll(extension.additionalProviders(requester));
        }
        return ObjectLists.unmodifiable(result);
    }

    public static boolean isPseudo(IPatternDetails pattern) {
        if (PseudoPatternDetails.isPseudo(pattern)) {
            return true;
        }
        if (EXTENSIONS.isEmpty()) {
            return false;
        }
        var extensionList3 = ListTraversal.randomAccess(EXTENSIONS);
        Object[] extensionElements3 = ListTraversal.elements(extensionList3);
        for (int extensionIndex3 = 0, extensionCount3 = extensionList3.size(); extensionIndex3 < extensionCount3; extensionIndex3++) {
            var extension = ListTraversal.get(extensionList3, extensionElements3, extensionIndex3);
            if (extension.isPseudo(pattern)) return true;
        }
        return false;
    }

    public static boolean isFinalOutputPseudo(IPatternDetails pattern) {
        if (PseudoPatternDetails.isPseudo(pattern)) {
            return true;
        }
        if (EXTENSIONS.isEmpty()) {
            return false;
        }
        var extensionList4 = ListTraversal.randomAccess(EXTENSIONS);
        Object[] extensionElements4 = ListTraversal.elements(extensionList4);
        for (int extensionIndex4 = 0, extensionCount4 = extensionList4.size(); extensionIndex4 < extensionCount4; extensionIndex4++) {
            var extension = ListTraversal.get(extensionList4, extensionElements4, extensionIndex4);
            if (extension.isFinalOutputPseudo(pattern)) return true;
        }
        return false;
    }

    public interface Extension {
        default List<IPatternDetails> additionalPatterns(ICraftingSimulationRequester requester) {
            return List.of();
        }

        default List<ICraftingProvider> additionalProviders(ICraftingSimulationRequester requester) {
            return List.of();
        }

        default boolean isPseudo(IPatternDetails pattern) {
            return false;
        }

        default boolean isFinalOutputPseudo(IPatternDetails pattern) {
            return isPseudo(pattern);
        }
    }
}
