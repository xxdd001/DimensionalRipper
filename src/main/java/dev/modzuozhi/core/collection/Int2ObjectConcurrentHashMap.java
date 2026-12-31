package dev.modzuozhi.core.collection;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.AbstractObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectIterator;


import java.util.Collection;
import java.util.concurrent.atomic.AtomicReference;
import dev.modzuozhi.core.dimthread.PerfStats;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第14步（对齐 Async 零锁路线）：并发的 {@code Int2ObjectMap} 实现（借鉴 MCMT/Async 思路，独立重写）。
 * <p>
 * {@code EntityLookup.byId} 字段类型是 fastutil {@code Int2ObjectMap}，mixin 无法改字段类型，
 * 只能替换<b>实例</b>。fastutil 无现成并发版，因此继承 {@link Int2ObjectOpenHashMap}（保持字段类型兼容），
 * 内部用 {@link ConcurrentHashMap} 作为实际存储，仅覆盖 {@code EntityLookup} 用到的
 * get/put/remove/values/size 等方法。
 * <p>
 * {@link #values()} 返回 {@link ConcurrentHashMap#values()} 的弱一致视图（迭代并发增删不抛 CME），
 * 供 {@code EntityLookup.getEntities/getAllEntities} 安全遍历。
 */
public final class Int2ObjectConcurrentHashMap<V> extends Int2ObjectOpenHashMap<V> {
    private static final long serialVersionUID = 1L;

    /** 实际存储：并发哈希表。 */
    private final Map<Integer, V> backing = new ConcurrentHashMap<>();

    // Only the ChunkMap.move hook requests a snapshot. Other callers keep a live view.
    private static final Object WARM = new Object();
    private transient AtomicReference<Object> scan = new AtomicReference<>();
    private void readObject(java.io.ObjectInputStream in) throws java.io.IOException, ClassNotFoundException {
        in.defaultReadObject();
        scan = new AtomicReference<>();
    }
    private void changed() {
        if (scan.get() != null) scan.set(null);
    }

    public boolean ownsView(Object live) {
        return live instanceof ValuesView<?> view && view.owner == this;
    }

    @SuppressWarnings("unchecked")
    public ObjectCollection<V> trackingSnapshot(PerfStats.Stages stats) {
        Object state = scan.get();
        if (state instanceof Snapshot<?> snapshot) {
            if (stats != null) stats.cached.increment();
            return (ObjectCollection<V>) snapshot;
        }
        if (state == null) {
            if (backing.size() >= 64) scan.compareAndSet(null, WARM);
            return null;
        }
        if (state != WARM) return null;
        Object token = new Object();
        if (!scan.compareAndSet(WARM, token)) return null;
        try {
            Snapshot<V> view = new Snapshot<>(backing.values().toArray());
            // Any concurrent writer revokes this build, even if the map size is unchanged.
            return scan.compareAndSet(token, view) ? view : null;
        } finally {
            scan.compareAndSet(token, null);
        }
    }

    private static final class Snapshot<V> extends AbstractObjectCollection<V> {
        private final Object[] data;
        Snapshot(Object[] data) { this.data = data; }
        @Override public int size() { return data.length; }
        @Override public ObjectIterator<V> iterator() {
            return new ObjectIterator<V>() {
                int index;
                public boolean hasNext() { return index < data.length; }
                @SuppressWarnings("unchecked") public V next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    return (V)data[index++];
                }
            };
        }
    }

    @Override
    public V get(int key) {
        V v = backing.get(key);
        return (v == null && !backing.containsKey(key)) ? defaultReturnValue() : v;
    }

    @Override
    public V get(Object key) {
        return (key instanceof Integer) ? get((int) (Integer) key) : defaultReturnValue();
    }

    @Override
    public boolean containsKey(int key) {
        return backing.containsKey(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return key instanceof Integer && backing.containsKey(key);
    }

    @Override
    public V put(int key, V value) {
        V previous = backing.put(key, value);
        changed();
        return previous;
    }

    @Override
    public V put(Integer key, V value) {
        V previous = backing.put(key, value);
        changed();
        return previous;
    }

    @Override
    public V remove(int key) {
        V previous = backing.remove(key);
        if (previous != null) changed();
        return previous;
    }

    @Override
    public V remove(Object key) {
        V previous = backing.remove(key);
        if (previous != null) changed();
        return previous;
    }

    @Override
    public int size() {
        return backing.size();
    }

    @Override
    public boolean isEmpty() {
        return backing.isEmpty();
    }

    @Override
    public void clear() {
        backing.clear();
        changed();
    }

    @Override
    public ObjectCollection<V> values() {
        return new ValuesView<>(backing.values(), this);
    }

    /** {@link ConcurrentHashMap#values()} 的弱一致视图（迭代安全）。 */
    private static final class ValuesView<V> extends AbstractObjectCollection<V> {
        private static final long serialVersionUID = 1L;

        private final Collection<V> backing;

        private final Int2ObjectConcurrentHashMap<V> owner;
        ValuesView(Collection<V> backing, Int2ObjectConcurrentHashMap<V> owner) {
            this.owner = owner;
            this.backing = backing;
        }

        @Override
        public ObjectIterator<V> iterator() {
            var source = backing.iterator();
            return new ObjectIterator<V>() {
                public boolean hasNext() { return source.hasNext(); }
                public V next() { return source.next(); }
                public void remove() { source.remove(); owner.changed(); }
            };
        }

        @Override
        public int size() {
            return backing.size();
        }
    }
}
