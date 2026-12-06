package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import com.ae2cpi.util.MapTraversal;
import org.jetbrains.annotations.NotNull;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

public final class CraftingTaskMapView extends AbstractMap<IPatternDetails, Object> {
    private final Map<IPatternDetails, ?> nativeTasks;
    private final Map<IPatternDetails, MergedCraftingTask> mergedTasks;

    public CraftingTaskMapView(Map<IPatternDetails, ?> nativeTasks,
                               Map<IPatternDetails, MergedCraftingTask> mergedTasks) {
        this.nativeTasks = nativeTasks;
        this.mergedTasks = mergedTasks;
    }

    @Override
    public boolean containsKey(Object key) {
        return nativeTasks.containsKey(key) || mergedTasks.containsKey(key);
    }

    @Override
    public Object get(Object key) {
        var nativeTask = nativeTasks.get(key);
        return nativeTask != null ? nativeTask : mergedTasks.get(key);
    }

    @Override
    public @NotNull Set<Entry<IPatternDetails, Object>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public @NotNull Iterator<Entry<IPatternDetails, Object>> iterator() {
                return new CombinedIterator(MapTraversal.fastIterator(nativeTasks), MapTraversal.fastIterator(mergedTasks));
            }

            @Override
            public int size() {
                return nativeTasks.size() + mergedTasks.size();
            }
        };
    }

    private static final class CombinedIterator implements Iterator<Entry<IPatternDetails, Object>> {
        private final Iterator<? extends Entry<IPatternDetails, ?>> nativeIterator;
        private final Iterator<? extends Entry<IPatternDetails, ?>> mergedIterator;
        private Iterator<? extends Entry<IPatternDetails, ?>> currentIterator;

        private CombinedIterator(Iterator<? extends Entry<IPatternDetails, ?>> nativeIterator,
                                 Iterator<? extends Entry<IPatternDetails, ?>> mergedIterator) {
            this.nativeIterator = nativeIterator;
            this.mergedIterator = mergedIterator;
        }

        private static Entry<IPatternDetails, Object> copy(Entry<IPatternDetails, ?> entry) {
            return new SimpleImmutableEntry<>(entry.getKey(), entry.getValue());
        }

        @Override
        public boolean hasNext() {
            return nativeIterator.hasNext() || mergedIterator.hasNext();
        }

        @Override
        public Entry<IPatternDetails, Object> next() {
            if (nativeIterator.hasNext()) {
                currentIterator = nativeIterator;
                return copy(nativeIterator.next());
            }
            if (mergedIterator.hasNext()) {
                currentIterator = mergedIterator;
                return copy(mergedIterator.next());
            }
            throw new NoSuchElementException();
        }

        @Override
        public void remove() {
            if (currentIterator == null) {
                throw new IllegalStateException();
            }
            currentIterator.remove();
            currentIterator = null;
        }
    }
}
