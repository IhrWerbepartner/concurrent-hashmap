package org.example;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public class ConcurrentMapThreadHandler<K, V> implements Map<K, V> {
    private ConcurrentMap<K, V> map;
    ConcurrentMap<K, V>.ThreadLocalManager manager;

    public ConcurrentMapThreadHandler(ConcurrentMap<K, V> map) {
        this.map = map;
        manager = map.getThreadLockManager();
    }

    @SuppressWarnings("unchecked")
    private K toKeyClass(Object o) {
        K obj;
        try {
            obj = (K) o;
        } catch (ClassCastException e) {
            return null;
        }
        return obj;
    }

    @Override
    public int size() {
        throw new RuntimeException();
    }

    @Override
    public boolean isEmpty() {
        throw new RuntimeException();
    }

    @Override
    public boolean containsKey(Object o) {
        K obj = toKeyClass(o);
        if (obj == null) {
            return false;
        }
        return map.find(obj, manager) != null;
    }

    @Override
    public boolean containsValue(Object o) {
        throw new RuntimeException();
    }

    @Override
    public V get(Object o) {
        K obj = toKeyClass(o);
        if (obj == null) {
            return null;
        }
        return map.find(obj, manager);
    }

    @Override
    public V put(K k, V v) {
        return map.insertOrUpdate(k, v, manager);
    }

    @Override
    public V remove(Object o) {
        K obj = toKeyClass(o);
        if (obj == null) {
            return null;
        }
        return map.delete(obj, manager);
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> map) {
        for (var entry : map.entrySet()) {
            this.map.insert(entry.getKey(), entry.getValue(), manager);
        }
    }

    @Override
    public V putIfAbsent(K k, V v) {
        return map.insert(k, v, manager);
    }

    @Override
    public void clear() {
    }

    @Override
    public Set<K> keySet() {
        return entrySet().stream().map(Entry::getKey).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    @Override
    public Collection<V> values() {
        return entrySet().stream().map(Entry::getValue).filter(Objects::nonNull).collect(Collectors.toList());
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return Arrays.stream(map.table).map(e -> {
            var ref = (AtomicReference<ConcurrentMap.Entry<K, V>>) e;
            return ref.get();
        }).filter(e -> e != map.EMPTY).collect(Collectors.toSet());
    }
}
