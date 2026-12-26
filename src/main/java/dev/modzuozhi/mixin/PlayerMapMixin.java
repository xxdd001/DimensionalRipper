package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.PlayerMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 线程安全化 {@link PlayerMap}：主线程跨维度传送/上下线会增删玩家，而维度 worker 在区块 tick
 * 中会遍历 {@code getAllPlayers()} 做刷怪/玩家距离判定。原版 {@code Object2BooleanOpenHashMap}
 * 并发读写会结构损坏（fastutil 迭代器 NPE/无限循环）。
 * <p>
 * 改用 {@link ConcurrentHashMap} 与弱一致 keyset 视图：读遍历无锁且无需复制快照，保持区块并行
 * 优化力度；仅在极端并发下可能短暂看到/看不到刚增删的玩家，正是刷怪过滤可容忍的语义。
 */
@Mixin(PlayerMap.class)
public abstract class PlayerMapMixin {
    @Unique
    private final ConcurrentHashMap<ServerPlayer, Boolean> modzuozhi_players = new ConcurrentHashMap<>();

    @WrapMethod(method = "getAllPlayers")
    private Set<ServerPlayer> modzuozhi_getAllPlayers(Operation<Set<ServerPlayer>> original) {
        return this.modzuozhi_players.keySet();
    }

    @WrapMethod(method = "addPlayer")
    private void modzuozhi_addPlayer(ServerPlayer player, boolean ignored, Operation<Void> original) {
        this.modzuozhi_players.put(player, ignored);
    }

    @WrapMethod(method = "removePlayer")
    private void modzuozhi_removePlayer(ServerPlayer player, Operation<Void> original) {
        this.modzuozhi_players.remove(player);
    }

    @WrapMethod(method = "ignorePlayer")
    private void modzuozhi_ignorePlayer(ServerPlayer player, Operation<Void> original) {
        this.modzuozhi_players.replace(player, Boolean.TRUE);
    }

    @WrapMethod(method = "unIgnorePlayer")
    private void modzuozhi_unIgnorePlayer(ServerPlayer player, Operation<Void> original) {
        this.modzuozhi_players.replace(player, Boolean.FALSE);
    }

    @WrapMethod(method = "ignoredOrUnknown")
    private boolean modzuozhi_ignoredOrUnknown(ServerPlayer player, Operation<Boolean> original) {
        return this.modzuozhi_players.getOrDefault(player, Boolean.TRUE);
    }

    @WrapMethod(method = "ignored")
    private boolean modzuozhi_ignored(ServerPlayer player, Operation<Boolean> original) {
        return this.modzuozhi_players.getOrDefault(player, Boolean.FALSE);
    }
}
