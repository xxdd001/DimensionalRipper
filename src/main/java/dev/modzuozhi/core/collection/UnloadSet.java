package dev.modzuozhi.core.collection;

import it.unimi.dsi.fastutil.longs.AbstractLongSet;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Weakly consistent traversal for PersistentEntitySectionManager.removeIf.
 * A ticket removed and re-added while its predicate runs is a new registration. */
public final class UnloadSet extends AbstractLongSet {
    private final ConcurrentHashMap<Long,Object> entries = new ConcurrentHashMap<>();
    @Override public int size() { return entries.size(); }
    @Override public boolean isEmpty() { return entries.isEmpty(); }
    @Override public boolean contains(long pos) { return entries.containsKey(pos); }
    @Override public boolean add(long pos) { return entries.putIfAbsent(pos,new Object()) == null; }
    @Override public boolean remove(long pos) { return entries.remove(pos) != null; }
    @Override public void clear() { entries.clear(); }

    @Override public LongIterator iterator() {
        var cursor = entries.entrySet().iterator();
        return new LongIterator() {
            private Map.Entry<Long,Object> current;
            @Override public boolean hasNext() { return cursor.hasNext(); }
            @Override public long nextLong() {
                current = cursor.next();
                return current.getKey();
            }
            @Override public void remove() {
                if (current == null) throw new IllegalStateException();
                entries.remove(current.getKey(), current.getValue());
                current = null;
            }
        };
    }
}
