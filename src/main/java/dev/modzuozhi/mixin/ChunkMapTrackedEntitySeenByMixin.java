package dev.modzuozhi.mixin;

import net.minecraft.server.network.ServerPlayerConnection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 实体追踪可见玩家集合 {@code ChunkMap$TrackedEntity.seenBy} 并发化。
 * <p>
 * 原版使用 {@code Sets.newIdentityHashSet()}（IdentityHashMap 支撑）。主线程执行跨维度传送/玩家退出
 * 时会在旧维度追踪表上 {@code removePlayer/updatePlayer} 修改 seenBy，而旧维度 worker 同时在
 * {@code ChunkMap.tick → ServerEntity.sendChanges → TrackedEntity.broadcast} 遍历 seenBy 发包，
 * 并发会抛 {@code ConcurrentModificationException}（实体数据/移除包广播失败）。
 * <p>
 * 改用 {@link ConcurrentHashMap#newKeySet()}：{@code ServerPlayerConnection} 未重写 equals/hashCode，
 * 仍为对象身份语义；弱一致迭代令广播与增删可安全并行，不引入锁串行化。
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class ChunkMapTrackedEntitySeenByMixin {
    @Shadow
    @Final
    @Mutable
    private Set<ServerPlayerConnection> seenBy = ConcurrentHashMap.newKeySet();
}
