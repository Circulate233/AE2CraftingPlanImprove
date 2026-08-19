package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Compatibility hooks for fork-only providers, patterns and pseudo-pattern semantics.
 */
public final class CraftingCompatibilityRegistry {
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
        return Stream.concat(temporary.stream(),
            EXTENSIONS.stream().flatMap(extension -> extension.additionalPatterns(requester).stream())).toList();
    }

    public static List<ICraftingProvider> additionalProviders(ICraftingSimulationRequester requester) {
        var temporary = requester instanceof TemporaryPseudoCraftingRequester temporaryRequester
            ? List.<ICraftingProvider>of(temporaryRequester.provider())
            : List.<ICraftingProvider>of();
        if (EXTENSIONS.isEmpty()) {
            return temporary;
        }
        return Stream.concat(temporary.stream(),
            EXTENSIONS.stream().flatMap(extension -> extension.additionalProviders(requester).stream())).toList();
    }

    public static boolean isPseudo(IPatternDetails pattern) {
        if (PseudoPatternDetails.isPseudo(pattern)) {
            return true;
        }
        if (EXTENSIONS.isEmpty()) {
            return false;
        }
        return EXTENSIONS.stream().anyMatch(extension -> extension.isPseudo(pattern));
    }

    public static boolean isFinalOutputPseudo(IPatternDetails pattern) {
        if (PseudoPatternDetails.isPseudo(pattern)) {
            return true;
        }
        if (EXTENSIONS.isEmpty()) {
            return false;
        }
        return EXTENSIONS.stream().anyMatch(extension -> extension.isFinalOutputPseudo(pattern));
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
