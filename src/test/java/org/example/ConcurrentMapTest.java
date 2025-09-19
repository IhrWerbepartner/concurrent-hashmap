package org.example;


import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

class ConcurrentMapTest {
    private final Random rand = new Random();

    @Test
    void CreateUpdateDeleteTest() throws Exception {
        final int NUM_THREADS = Runtime.getRuntime().availableProcessors();
        final int NUM_OPS_TOTAL = 1000000;
        final int NUM_KEYS = 1024;
        final ConcurrentMap<Integer, Integer> map = new ConcurrentMap<>(NUM_KEYS * 2);
        final Set<Integer> insertedKeys = new ConcurrentSkipListSet<>();
        final Set<Integer> inUseKeys = new ConcurrentSkipListSet<>();

        ExecutorService exec = Executors.newFixedThreadPool(NUM_THREADS);
        List<Future<Integer>> results = new ArrayList<>(NUM_OPS_TOTAL);

        for (int i = 0; i < NUM_OPS_TOTAL; ++i) {
            results.add(exec.submit(new Callable<Integer>() {
                @Override
                public Integer call() throws Exception {
                    final ConcurrentMapThreadHandler<Integer, Integer> handler = new ConcurrentMapThreadHandler<>(map);
                    int op = rand.nextInt(99) + 1;
                    int nextKey = getKey(inUseKeys, NUM_KEYS);
                    Integer res;

                    try {
                        if (op <= 15 || !insertedKeys.contains(nextKey)) {
                            res = handler.put(nextKey, nextKey * 10);
                            insertedKeys.add(nextKey);
                            if (res == null) {
                                res = 0;
                            }
                        } else if (op <= 30 && insertedKeys.remove(nextKey)) {
                            res = handler.remove(nextKey);
                            if (res == null) {
                                throw new Exception("Deleted non existing item with key " + nextKey);
                            }
                        } else {
                            res = handler.get(nextKey);
                            if (res == null || nextKey * 10 != res) {
                                throw new Exception("Got value " + res + " for key " + nextKey);
                            }
                        }
                    } finally {
                        inUseKeys.remove(nextKey);
                    }
                    return null;
                }
            }));
        }

        for (Future<Integer> r : results) {
            r.get();
        }
        exec.close();
    }

    @Test
    public void GetUpdateSameKeyTest() throws Exception {
        final int NUM_THREADS = 10;
        final int NUM_OPS_PER_THREAD = 100000;
        final AtomicInteger value = new AtomicInteger(1);
        final ConcurrentMap<Integer, Integer> map = new ConcurrentMap<>();

        ExecutorService exec = Executors.newFixedThreadPool(NUM_THREADS);
        List<Future<Integer>> results = new ArrayList<>(NUM_THREADS);

        for (int i = 0; i < NUM_THREADS; ++i) {
            results.add(exec.submit(() -> {
                final ConcurrentMapThreadHandler<Integer, Integer> handler = new ConcurrentMapThreadHandler<>(map);
                handler.put(1, value.get());
                for (int i1 = 0; i1 < NUM_OPS_PER_THREAD; ++i1) {
                    Integer r1 = handler.get(1);
                    int newValue = value.incrementAndGet();
                    handler.put(1, newValue);
                    if (r1 == null) {
                        throw new Exception("Got value null for key 1");
                    } else if (r1 > newValue) {
                        throw new Exception("Should have r1 <= newValue but got " + r1 + " <= " + newValue);
                    }
                }
                return null;
            }));
        }

        for (Future<Integer> r : results) {
            r.get();
        }
        exec.close();
    }

    private int getKey(Set<Integer> inUseKeys, int NUM_KEYS) {
        int nextKey;
        do {
            nextKey = rand.nextInt(NUM_KEYS) + 1;
        } while (!inUseKeys.add(nextKey));
        return nextKey;
    }

}