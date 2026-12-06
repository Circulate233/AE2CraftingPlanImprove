package com.ae2cpi.util;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntMaps;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMaps;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;

import java.util.Iterator;
import java.util.Map;

/**
 * Selects fastutil's reusable entry iterator for maps exposed through the Java Map API.
 */
public final class MapTraversal {
    private MapTraversal() {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <K, V> Iterator<Map.Entry<K, V>> fastIterator(Map<K, V> source) {
        if (source instanceof Object2ObjectMap<?, ?> map) return (Iterator) Object2ObjectMaps.fastIterator(map);
        if (source instanceof Reference2ObjectMap<?, ?> map) return (Iterator) Reference2ObjectMaps.fastIterator(map);
        if (source instanceof Object2LongMap<?> map) return (Iterator) Object2LongMaps.fastIterator(map);
        if (source instanceof Reference2LongMap<?> map) return (Iterator) Reference2LongMaps.fastIterator(map);
        if (source instanceof Object2IntMap<?> map) return (Iterator) Object2IntMaps.fastIterator(map);
        if (source instanceof Reference2IntMap<?> map) return (Iterator) Reference2IntMaps.fastIterator(map);
        return source.entrySet().iterator();
    }
}
