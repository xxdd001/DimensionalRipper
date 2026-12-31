package dev.modzuozhi.core.dimthread;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.chunk.LevelChunk;
import java.util.ArrayList;
import java.util.List;

/** One buffer per cache. Reuse slots only after all shard readers have finished. */
public final class ChunkBatch {
    private static final ThreadLocal<RandomSource> RANDOM = ThreadLocal.withInitial(RandomSource::create);
    private final List<Entry> slots = new ArrayList<>();
    private final List<Entry>[] parts = new List[ShardGate.SHARDS];
    private int size;

    public static RandomSource random() { return RANDOM.get(); }
    public static net.minecraft.core.BlockPos sample(int x, int y, int z, RandomSource random) {
        return new net.minecraft.core.BlockPos(x + random.nextInt(16),
                y + random.nextInt(16), z + random.nextInt(16));
    }

    public static final class Entry {
        public LevelChunk chunk;
        public int speed;
    }

    public int size() { return size; }
    public Entry get(int index) { return slots.get(index); }

    public void add(LevelChunk chunk, int speed) {
        if (size == slots.size()) slots.add(new Entry());
        Entry entry = slots.get(size++);
        entry.chunk = chunk;
        entry.speed = speed;
    }

    public List<Entry> part(int i) { return parts[i]; }

    public void split(int groups) {
        for (int i = 0; i < size; i++) {
            Entry entry = slots.get(i);
            int index = ShardGate.shardOf(entry.chunk.getPos().toLong()) & (groups - 1);
            if (parts[index] == null) parts[index] = new ArrayList<>();
            parts[index].add(entry);
        }
    }

    public void clear() {
        for (int i = 0; i < size; i++) slots.get(i).chunk = null;
        size = 0;
        for (List<Entry> part : parts) if (part != null) part.clear();
    }
}
