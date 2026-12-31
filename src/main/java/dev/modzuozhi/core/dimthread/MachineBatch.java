package dev.modzuozhi.core.dimthread;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.entity.TickingBlockEntity;

/** 单维度、单生产者。屏障结束前只读，数组里不保存世界对象。 */
public final class MachineBatch {
    private int[] table, first, last, count, next, link;
    private long[] keys;
    private final int[] head = new int[ShardGate.SHARDS];
    private final int[] tail = new int[ShardGate.SHARDS];
    private final int[] weight = new int[ShardGate.SHARDS];

    private void ensure(int n) {
        if (next != null && next.length >= n) return;
        int cap = Math.max(2, Integer.highestOneBit(n - 1) << 1);
        table = new int[2 * cap];
        keys = new long[cap];
        first = new int[cap];
        last = new int[cap];
        count = new int[cap];
        link = new int[cap];
        next = new int[cap];
    }

    // 完整坐标判等。开放寻址表用 0 表示空，表中存的是组号 + 1。
    public int split(List<TickingBlockEntity> pending, int limit) {
        int n = pending.size();
        ensure(n);
        int size = Math.max(4, Integer.highestOneBit(n - 1) << 2);
        Arrays.fill(table, 0, size, 0);
        int groups = 0, largest = 0, g = -1;
        for (int i = 0; i < n; i++) {
            long key = ChunkLock.key(pending.get(i).getPos());
            if (g < 0 || keys[g] != key) {
                int slot = ChunkLock.mix(key) & (size - 1);
                while (table[slot] != 0 && keys[table[slot] - 1] != key) slot = (slot + 1) & (size - 1);
                g = table[slot] - 1;
                if (g < 0) {
                    g = groups++;
                    table[slot] = g + 1;
                    keys[g] = key;
                    count[g] = 0;
                    first[g] = i;
                }
            }
            if (count[g]++ > 0) next[last[g]] = i;
            last[g] = i;
            next[i] = -1;
            if (count[g] > count[largest]) largest = g;
        }
        int lanes = Math.min(limit, groups);
        Arrays.fill(weight, 0, lanes, 0);
        // 最大区块先发，其余按当前机器数量均衡。每区块一台时直接轮转。
        for (int i = 0; i < groups; i++) {
            int group = i == 0 ? largest : i == largest ? 0 : i;
            int lane = i % lanes;
            if (i >= lanes && count[largest] > 1) {
                for (int j = 0; j < lanes; j++) if (weight[j] < weight[lane]) lane = j;
            }
            if (weight[lane] == 0) head[lane] = group;
            else link[tail[lane]] = group;
            tail[lane] = group;
            link[group] = -1;
            weight[lane] += count[group];
        }
        PerfStats p = PerfStats.current();
        if (p != null) {
            p.machines.add(n);
            p.chunks.add(groups);
            p.lanes.add(lanes);
        }
        return lanes;
    }

    public int head(int lane) { return head[lane]; }
    public int following(int group) { return link[group]; }
    public long key(int group) { return keys[group]; }
    public int first(int group) { return first[group]; }
    public int next(int index) { return next[index]; }
}
