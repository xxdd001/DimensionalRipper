package dev.modzuozhi.core.collection;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

public final class DirtySections extends LongLinkedOpenHashSet {
    @Override
    public synchronized boolean add(long k) {
        return super.add(k);
    }

    @Override
    public synchronized boolean remove(long k) {
        return super.remove(k);
    }

    @Override
    public synchronized boolean contains(long k) {
        return super.contains(k);
    }

    @Override
    public synchronized boolean isEmpty() {
        return super.isEmpty();
    }

    @Override
    public synchronized long firstLong() {
        return super.firstLong();
    }

    @Override
    public synchronized int size() {
        return super.size();
    }

    @Override
    public synchronized void clear() {
        super.clear();
    }
}
