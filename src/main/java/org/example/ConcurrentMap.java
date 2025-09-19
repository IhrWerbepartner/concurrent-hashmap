package org.example;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

public class ConcurrentMap<K, V> {

    Object[] table;
    EntryLock[] tableLocks;
    int capacity;
    int extraSpace;
    final Entry<K, V> EMPTY = new Entry<>();
    final Entry<K, V> LOCKED = new Entry<>();
    private static final int DEFAULT_CAPACITY = 256;

    static class EntryLock {
        ReentrantLock lock = new ReentrantLock();
        AtomicInteger versionNr = new AtomicInteger(0);
    }

    public class ThreadLocalManager {
        Map<Integer, Integer> speculations = new HashMap<>();
        List<ReentrantLock> acquiredLocks = new ArrayList<>();

        void lock(int index) {
            tableLocks[index].lock.lock();
            acquiredLocks.add(tableLocks[index].lock);
        }

        boolean speculate(int index) {
            var lock = tableLocks[index];
            speculations.put(index, lock.versionNr.get());
            return tableLocks[index].lock.isLocked();
        }

        boolean finishSpeculate() {
            for (var entry : speculations.entrySet()) {
                if (tableLocks[entry.getKey()].versionNr.get() != entry.getValue()) {
                    speculations.clear();
                    return true;
                }
            }
            speculations.clear();
            return false;
        }

        void releaseAllLocks() {
            for (var lock : acquiredLocks) {
                lock.unlock();
            }
            acquiredLocks.clear();
        }
    }

    static class Entry<K, V> implements Map.Entry<K, V> {
        K key;
        V val;
        byte dist;

        private Entry() {
        }

        public Entry(K key, V val, byte dist) {
            this.key = key;
            this.val = val;
            this.dist = dist;
        }

        @Override
        public K getKey() {
            return key;
        }

        @Override
        public V getValue() {
            return val;
        }

        @Override
        public V setValue(V v) {
            V old = val;
            val = v;
            return old;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Map.Entry<?, ?>)) {
                return false;
            }
            var obj = (Entry<?, ?>) o;
            return obj.getKey().equals(this.getKey()) && obj.getValue().equals(this.getValue());
        }
    }

    @SuppressWarnings("unchecked")
    private Entry<K, V> entryAt(Object[] table, int index) {
        return ((AtomicReference<Entry<K, V>>) table[index]).get();
    }

    @SuppressWarnings("unchecked")
    private AtomicReference<Entry<K, V>> referenceAt(Object[] table, int index) {
        return ((AtomicReference<Entry<K, V>>) table[index]);
    }

    public ConcurrentMap(int initialCapacity) {
        capacity = nextPowerOfTwo(initialCapacity);
        extraSpace = 2 * (32 - Integer.numberOfLeadingZeros(capacity));
        table = new AtomicReference<?>[capacity + extraSpace];
        for (int i = 0; i < table.length; i++) {
            table[i] = new AtomicReference<>(EMPTY);
        }
        tableLocks = new EntryLock[capacity + extraSpace];
        for (int i = 0; i < tableLocks.length; i++) {
            tableLocks[i] = new EntryLock();
        }
    }

    public ConcurrentMap() {
        capacity = nextPowerOfTwo(DEFAULT_CAPACITY);
        extraSpace = 2 * (32 - Integer.numberOfLeadingZeros(capacity));
        table = new AtomicReference<?>[capacity + extraSpace];
        for (int i = 0; i < table.length; i++) {
            table[i] = new AtomicReference<>(EMPTY);
        }
        tableLocks = new EntryLock[capacity + extraSpace];
        for (int i = 0; i < tableLocks.length; i++) {
            tableLocks[i] = new EntryLock();
        }
    }

    public V insert(K key, V val, ThreadLocalManager manager) {
        assert key != null;
        int index = key.hashCode() & (capacity - 1);
        //System.out.println("Key: " + key + " has initial hash of: " + index);
        DistanceZeroInsertResult<V> res = distanceZeroInsert(key, val, index);
        if (res.inserted) {
            return null;
        }
        if (res.keyExists) {
            return res.prevVal;
        }
        Entry<K, V> toInsert = new Entry<>(key, val, (byte) 0);
        NextIndex nextIndex = findNextIndexLock(manager, index, toInsert);
        if (nextIndex.found) {
            manager.releaseAllLocks();
            return res.prevVal;
        }
        lockedInsert(toInsert, nextIndex.index, manager);
        manager.releaseAllLocks();
        return null;
    }

    public V insertOrUpdate(K key, V val, ThreadLocalManager manager) {
        assert key != null;
        int index = key.hashCode() & (capacity - 1);
        int i = index;
        for (int dist = 0; entryAt(table, index).dist >= dist; dist++, i++) {
            while (key.equals(entryAt(table, i).key)) {
                Entry<K, V> prevEntry = compareAndSetKeyVal(index, entryAt(table, i), key, val);
                if (key.equals(prevEntry.key)) {
                    return prevEntry.val;
                }
            }
        }
        DistanceZeroInsertResult<V> res = distanceZeroInsert(key, val, index);
        if (res.inserted) {
            return null;
        }
        Entry<K, V> toInsert = new Entry<>(key, val, (byte) 0);
        NextIndex nextIndex = findNextIndexLock(manager, index, toInsert);
        if (nextIndex.found) {
            V oldVal = entryAt(table, nextIndex.index).val;
            entryAt(table, nextIndex.index).val = val;
            manager.releaseAllLocks();
            return oldVal;
        }
        V oldVal = lockedInsert(toInsert, nextIndex.index, manager);
        manager.releaseAllLocks();
        return oldVal;
    }

    private record SpeculativeFindResult<V>(V val, boolean found, boolean speculateSuccess) {
    }

    public V find(K key, ThreadLocalManager manager) {
        final int MAX_TRIES = 20;
        assert key != null;
        int index = key.hashCode() & (capacity - 1);
        Entry<K, V> zeroDistEntry = entryAt(table, index);
        if (key.equals(zeroDistEntry.key)) {
            return zeroDistEntry.val;
        }
        if (zeroDistEntry == EMPTY) {
            return null;
        }
        SpeculativeFindResult<V> findResult;
        int tries = 0;
        while (tries < MAX_TRIES) {
            tries++;
            findResult = findSpeculate(key, index, manager);
            if (findResult.speculateSuccess) {
                return zeroDistEntry.val;
            }
        }
        Entry<K, V> toFind = new Entry<>(key, null, (byte) 0);
        NextIndex nextIndex = findNextIndexLock(manager, index, toFind);
        V val = entryAt(table, nextIndex.index).val;
        manager.releaseAllLocks();
        return val;
    }

    private SpeculativeFindResult<V> findSpeculate(K key, int startIndex, ThreadLocalManager manager) {
        boolean speculateSuccess;
        V val = null;
        boolean found = false;
        int index = startIndex;
        for (int dist = 0; entryAt(table, index).dist >= dist; dist++, index++) {
            manager.speculate(index);
            if (key.equals(entryAt(table, index).key)) {
                val = entryAt(table, index).val;
                found = true;
                break;
            }
        }
        speculateSuccess = manager.finishSpeculate();
        return new SpeculativeFindResult<>(val, found, speculateSuccess);
    }

    public V delete(K key, ThreadLocalManager manager) {
        int index = key.hashCode() & (capacity - 1);
        Entry<K, V> toDelete = new Entry<>(key, null, (byte) 0);
        NextIndex search = findNextIndexLock(manager, index, toDelete);
        if (!search.found) {
            manager.releaseAllLocks();
            return null;
        }
        int nextIndex = search.index + 1;
        manager.lock(nextIndex);

        while (entryAt(table, nextIndex).dist > 0) {
            Entry<K, V> entryToMove = doAtomicSwap(LOCKED, nextIndex);
            referenceAt(table, index).set(entryToMove);
            entryAt(table, index).dist -= 1;
            index = nextIndex;
            nextIndex++;
        }
        V oldVal = entryAt(table, index).val;
        referenceAt(table, index).set(EMPTY);
        manager.releaseAllLocks();
        return oldVal;
    }

    private V lockedInsert(Entry<K, V> entryToInsert, int insertIndex, ThreadLocalManager manager) {
        int swapIndex = insertIndex;
        while (true) {
            entryToInsert = doAtomicSwap(entryToInsert, swapIndex);
            if (entryToInsert.key == EMPTY) {
                return null;
            }
            swapIndex = findNextIndexLock(manager, swapIndex, entryToInsert).index;
        }
    }

    private record DistanceZeroInsertResult<V>(boolean inserted, boolean keyExists, V prevVal) {
    }

    private DistanceZeroInsertResult<V> distanceZeroInsert(K key, V val, int distZeroSlot) {
        assert key != null;
        boolean keyExists = false;
        boolean inserted = false;
        V prevVal = null;
        if (entryAt(table, distZeroSlot) == EMPTY) {
            Entry<K, V> prevPair = compareAndSetKeyVal(distZeroSlot, EMPTY, key, val);
            if (prevPair == EMPTY) {
                inserted = true;
            }
        }
        if (key.equals(entryAt(table, distZeroSlot).key)) {
            keyExists = true;
            prevVal = entryAt(table, distZeroSlot).val;
        }
        return new DistanceZeroInsertResult<>(inserted, keyExists, prevVal);
    }

    private record NextIndex(int index, boolean found) {
    }

    private NextIndex findNextIndexLock(ThreadLocalManager manager, int startIndex, Entry<K, V> entry) {
        int currentIndex = startIndex;
        byte currentDist = entry.dist;
        manager.lock(currentIndex);
        while (!entry.key.equals(entryAt(table, currentIndex).key)) {
            if (currentDist > entryAt(table, currentIndex).dist) {
                entry.dist = (byte) (currentIndex - startIndex);
                return new NextIndex(currentIndex, false);
            }
            currentIndex++;
            currentDist++;
            manager.lock(currentIndex);
        }
        return new NextIndex(currentIndex, true);
    }

    public ThreadLocalManager getThreadLockManager() {
        return new ThreadLocalManager();
    }

    private Entry<K, V> compareAndSetKeyVal(int index, Entry<K, V> prevEntry, K newKey, V newVal) {
        assert prevEntry != null;
        AtomicReference<Entry<K, V>> ref = referenceAt(table, index);
        return ref.compareAndExchange(prevEntry, new Entry<>(newKey, newVal, prevEntry.dist));
    }

    private Entry<K, V> doAtomicSwap(Entry<K, V> swapEntry, int index) {
        AtomicReference<Entry<K, V>> ref = referenceAt(table, index);
        return ref.getAndSet(swapEntry);
    }

    private static int nextPowerOfTwo(int n) {
        n--;
        n |= n >> 1;
        n |= n >> 2;
        n |= n >> 4;
        n |= n >> 8;
        n |= n >> 16;
        n++;
        return n;
    }
}
