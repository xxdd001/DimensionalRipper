package dev.modzuozhi.core.dimthread;

import java.util.ArrayList;
import java.util.List;

/** One owner per collection phase. Clear only after the last reader has joined. */
public final class ShardBuffers<T> {
    private static final int RETAIN_PER_SLOT = 8192;
    @SuppressWarnings("unchecked")
    private final ArrayList<T>[] slots = (ArrayList<T>[]) new ArrayList<?>[ShardGate.SHARDS];
    private int used;

    public void add(int slot, T item, int capacity) {
        ArrayList<T> part = slots[slot];
        if (part == null) slots[slot] = part = new ArrayList<>(Math.min(capacity, RETAIN_PER_SLOT));
        part.add(item);
        used = Math.max(used, slot + 1);
    }

    public List<T> part(int slot) {
        ArrayList<T> list = slots[slot];
        return list == null || list.isEmpty() ? null : list;
    }

    public void clear() {
        for (int i = 0; i < used; i++) {
            ArrayList<T> part = slots[i];
            if (part == null) continue;
            if (part.size() > RETAIN_PER_SLOT) slots[i] = null;
            else part.clear();
        }
        used = 0;
    }
}
