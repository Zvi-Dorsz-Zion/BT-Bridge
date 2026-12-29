package com.btbridge.app.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps only the last [most] things that were put in it. In Java on purpose: the same in Kotlin comes with calls to methods of Map
 * that Android 4.4 doesn't have, and it refuses the whole class because of them.
 */
public final class Newest<K, V> extends LinkedHashMap<K, V> {
    private final int most;

    public Newest(int most) { this.most = most; }

    @Override protected boolean removeEldestEntry(Map.Entry<K, V> eldest) { return size() > most; }
}
