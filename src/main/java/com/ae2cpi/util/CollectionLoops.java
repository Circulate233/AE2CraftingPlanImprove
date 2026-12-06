package com.ae2cpi.util;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Collection operations that use backing arrays or indexed access when available.
 */
public final class CollectionLoops {
    private CollectionLoops() {
    }

    @SuppressWarnings("unchecked")
    public static <T> boolean anyMatch(Iterable<? extends T> source, Predicate<? super T> predicate) {
        if (source instanceof List<?> list) {
            var indexed = ListTraversal.randomAccess((List<? extends T>) list);
            Object[] elements = ListTraversal.elements(indexed);
            for (int i = 0, size = indexed.size(); i < size; i++) {
                if (predicate.test(ListTraversal.get(indexed, elements, i))) return true;
            }
        } else {
            for (var value : source) if (predicate.test(value)) return true;
        }
        return false;
    }

    public static <T> boolean noneMatch(Iterable<? extends T> source, Predicate<? super T> predicate) {
        return !anyMatch(source, predicate);
    }

    @SuppressWarnings("unchecked")
    public static <T> Optional<T> findFirst(Iterable<T> source, Predicate<? super T> predicate) {
        if (source instanceof List<?> list) {
            var indexed = ListTraversal.randomAccess((List<T>) list);
            Object[] elements = ListTraversal.elements(indexed);
            for (int i = 0, size = indexed.size(); i < size; i++) {
                var value = ListTraversal.get(indexed, elements, i);
                if (predicate.test(value)) return Optional.of(value);
            }
        } else {
            for (var value : source) if (predicate.test(value)) return Optional.of(value);
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    public static <T> void forEach(Iterable<? extends T> source, Consumer<? super T> action) {
        if (source instanceof List<?> list) {
            var indexed = ListTraversal.randomAccess((List<? extends T>) list);
            Object[] elements = ListTraversal.elements(indexed);
            for (int i = 0, size = indexed.size(); i < size; i++)
                action.accept(ListTraversal.get(indexed, elements, i));
        } else {
            for (var value : source) action.accept(value);
        }
    }

    public static <T> ObjectArrayList<T> copy(Iterable<? extends T> source) {
        var result = new ObjectArrayList<T>();
        forEach(source, result::add);
        return result;
    }
}
