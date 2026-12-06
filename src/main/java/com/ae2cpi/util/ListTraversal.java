package com.ae2cpi.util;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.util.List;
import java.util.RandomAccess;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Prepares external lists for indexed traversal without turning a linked list into a quadratic scan.
 */
public final class ListTraversal {
    private ListTraversal() {
    }

    public static <T> List<T> randomAccess(List<T> source) {
        // The extension registry relies on snapshot traversal while registrations can change concurrently.
        if (source instanceof CopyOnWriteArrayList<?>) return new ObjectArrayList<>(source);
        return source instanceof RandomAccess ? source : new ObjectArrayList<>(source);
    }

    public static Object[] elements(List<?> source) {
        return source instanceof ObjectArrayList<?> array ? array.elements() : null;
    }

    @SuppressWarnings("unchecked")
    public static <T> T get(List<T> source, Object[] elements, int index) {
        return elements == null ? source.get(index) : (T) elements[index];
    }
}
