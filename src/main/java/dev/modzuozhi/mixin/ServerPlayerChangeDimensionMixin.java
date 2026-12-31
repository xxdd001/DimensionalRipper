package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import dev.modzuozhi.core.dimthread.DimensionChangeQueue;
import dev.modzuozhi.core.dimthread.ServerManager;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 维度循环模型：玩家跨维度传送收口到主线程，并与连接 tick / 路由迁移互斥。
 * <p>
 * 旧的「有界屏障」模型里，玩家实体 tick 只在主线程（{@code EntityTickParallelMixin} 跳过维度
 * worker 上的玩家），因此下界门触发的 {@code ServerPlayer.changeDimension} 也在主线程执行，天然安全。
 * 切到维度循环后，玩家 {@code doTick()} 由本维度 loop 的 {@code tickConnections()} 在 worker 上触发，
 * 于是 {@code changeDimension} 会在 worker 上直接 {@code removePlayerImmediately} 旧维度 +
 * {@code addDuringTeleport} 新维度，与新维度 worker 并发改写实体容器 → 竞态崩溃。
 * <p>
 * 因此这里与 {@code EntityChangeDimensionMixin}（针对 {@code Entity.changeDimension}，非玩家实体）
 * 平行：当调用线程是维度 worker 时，把真正的变更登记到 {@link DimensionChangeQueue}，由主线程在维度
 * tick 收口后（{@code MinecraftServerDimMixin} 的 {@code DimensionChangeQueue.flush()}）统一执行。
 * <p>
 * 主线程执行（命令 {@code /execute in}、{@code /tp}、队列 flush、下界门委托）时：
 * 同一玩家的连接可能正被子线程/维度 loop 在 {@code tickConnections} 或 {@code sendNextChunks} 中处理，
 * 若并发切换维度会同时改写 {@code playerMap}、区块追踪与 {@code chunkSender}，甚至让旧 loop 与新 loop
 * 同时序列化同一区块（PalettedContainer 多线程异常并泄漏锁）。因此在 {@code changeDimension} 全程持有
 * 该连接的 {@link ServerManager.ConnectionRoute#gate}，完成后立即把连接迁移到新维度 loop。
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerChangeDimensionMixin {

    @WrapMethod(method = "changeDimension")
    private Entity modzuozhi_deferOrSerializePlayerDimChange(DimensionTransition transition, Operation<Entity> original) {
        MinecraftServer server = transition.newLevel().getServer();
        if (!DimThreadCore.MANAGER.isActive(server)) {
            return original.call(transition);
        }
        if (DimThreadCore.owns(Thread.currentThread()) || FineGrainScheduler.inSubTask()
                || DistanceManagerLock.held()) {
            DimensionChangeQueue.schedule((Entity) (Object) this, transition);
            return null;
        }

        ServerPlayer self = (ServerPlayer) (Object) this;
        Connection connection = self.connection != null ? self.connection.getConnection() : null;
        if (connection == null) {
            return original.call(transition);
        }

        ServerManager.ConnectionRoute route = DimThreadCore.MANAGER.getOrCreateConnectionRoute(connection);
        route.gate.lock();
        boolean chunkWaitTracked = false;
        try {
            // changeDimension 内部（同维度 teleport → setPosRaw → Level.getChunk）会同步等待
            // 目标维度区块 Future；登记主线程区块等待，防止 FaultGuard 降级在本窗口 kill 掉目标 loop
            DimThreadCore.MANAGER.beginMainThreadChunkWait();
            chunkWaitTracked = true;
            Entity result = original.call(transition);
            // 维度切换完成后立刻迁移连接归属，避免旧 loop 继续用新维度的 player 发包/序列化区块
            DimThreadCore.MANAGER.routeConnection(connection, self.serverLevel());
            return result;
        } finally {
            if (chunkWaitTracked) {
                DimThreadCore.MANAGER.endMainThreadChunkWait();
            }
            route.gate.unlock();
        }
    }
}
