package com.ae2cpi.crafting;

import appeng.api.networking.IGrid;
import appeng.api.stacks.AEKey;
import com.ae2cpi.Config;
import com.ae2cpi.crafting.graph.CraftingGraph;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-grid runtime state used by the planner and by the CraftingService integration mixin.
 */
public final class CraftingServiceExtensionRegistry {
    public static final String RESERVE_TAG = "recursiveIngredientReserveAmount";
    public static final long DEFAULT_RESERVE = 1;
    public static final long MAX_PROCESSING_PATTERN_AMOUNT = Integer.MAX_VALUE;

    private static final Map<IGrid, State> FALLBACK_STATES = Collections.synchronizedMap(new WeakHashMap<>());

    private CraftingServiceExtensionRegistry() {
    }

    public static State state(IGrid grid) {
        var craftingService = grid.getCraftingService();
        if (craftingService instanceof CraftingServiceIntrospection introspection) {
            return introspection.ae2cpi$getPlannerState();
        }
        synchronized (FALLBACK_STATES) {
            return FALLBACK_STATES.computeIfAbsent(grid, ignored -> createState());
        }
    }

    public static State createState() {
        return new State(Config.recursiveIngredientReserveAmount());
    }

    private static long clamp(long value) {
        return Math.clamp(value, 0, MAX_PROCESSING_PATTERN_AMOUNT);
    }

    public static final class State {
        private final Map<AEKey, CraftingGraph> graphCache = new ConcurrentHashMap<>();
        private Cache<Object, Object> memoCache;
        private int memoCacheSize;
        private long providerRevision = Long.MIN_VALUE;
        private long compatibilityRevision = Long.MIN_VALUE;
        private long recursiveIngredientReserveAmount;
        private boolean restored;

        private State(long defaultReserve) {
            this(defaultReserve, Config.MEMOIZATION_CACHE_SIZE.get());
        }

        State(long defaultReserve, int memoCacheSize) {
            recursiveIngredientReserveAmount = clamp(defaultReserve);
            rebuildMemoCache(memoCacheSize);
        }

        public synchronized long recursiveIngredientReserveAmount() {
            return recursiveIngredientReserveAmount;
        }

        public synchronized void setRecursiveIngredientReserveAmount(long value) {
            recursiveIngredientReserveAmount = clamp(value);
        }

        /**
         * Restores persisted state once; persisted data wins over the configured default.
         */
        public synchronized boolean restoreOnce(long persistedValue) {
            if (restored) {
                return false;
            }
            restored = true;
            recursiveIngredientReserveAmount = clamp(persistedValue);
            return true;
        }

        synchronized Object cacheGeneration() {
            return memoCache;
        }

        synchronized boolean memoEnabled() {
            return memoCacheSize > 0;
        }

        synchronized GraphLease takeCachedGraph(AEKey output, Object generation) {
            return memoCache == generation ? takeCachedGraph(output) : null;
        }

        synchronized CraftingGraph snapshotGraph(AEKey output, long providers, long compatibility) {
            return providerRevision == providers && compatibilityRevision == compatibility ? graphCache.get(output) : null;
        }

        public synchronized GraphLease takeCachedGraph(AEKey output) {
            return new GraphLease(providerRevision, compatibilityRevision, graphCache.remove(output));
        }

        public synchronized CraftingGraph peekCachedGraph(AEKey output) {
            return graphCache.get(output);
        }

        public synchronized boolean putCachedGraph(AEKey output, GraphLease lease, CraftingGraph graph) {
            if (lease.providerRevision != providerRevision
                || lease.compatibilityRevision != compatibilityRevision) {
                return false;
            }
            graphCache.put(output, graph);
            return true;
        }

        public synchronized Cache<Object, Object> prepareForPlanning(long currentProviderRevision,
                                                                     long currentCompatibilityRevision) {
            return prepareForPlanning(
                currentProviderRevision,
                currentCompatibilityRevision,
                Config.MEMOIZATION_CACHE_SIZE.get());
        }

        synchronized Cache<Object, Object> prepareForPlanning(long currentProviderRevision,
                                                              long currentCompatibilityRevision,
                                                              int configuredCacheSize) {
            if (configuredCacheSize != memoCacheSize || providerRevision != currentProviderRevision
                || compatibilityRevision != currentCompatibilityRevision) {
                providerRevision = currentProviderRevision;
                compatibilityRevision = currentCompatibilityRevision;
                graphCache.clear();
                rebuildMemoCache(configuredCacheSize);
            }
            return memoCache;
        }

        private void rebuildMemoCache(int cacheSize) {
            memoCacheSize = cacheSize;
            memoCache = CacheBuilder.newBuilder().maximumSize(memoCacheSize).build();
        }

        public record GraphLease(long providerRevision, long compatibilityRevision, CraftingGraph graph) {
        }
    }
}
