package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.RelativeMovement;
import org.spongepowered.asm.mixin.Mixin;

import java.util.Set;

/**
 * 原版假设玩家移动包与传送命令都在主线程串行执行，{@code awaitingPositionFromClient}
 * / {@code awaitingTeleport} 没有任何同步。维度线程模型下：
 * - 传送命令（/tp）在服务端主线程执行并调用 {@link ServerGamePacketListenerImpl#teleport}；
 * - 客户端确认传送包（AcceptTeleportation）和移动包在维度线程执行。
 * 两个线程并发读写上述字段会出现：
 * 1. 旧传送的确认包被新传送更新到一半的状态误接受，清空 awaitingPositionFromClient；
 * 2. 新传送随后发送 id，客户端确认时看到 awaitingPositionFromClient == null，
 *    直接以“收到了包含非法移动的数据包”断开玩家。
 * 这里用连接实例锁把传送状态变更、确认包处理和移动包处理串行化，保持原版语义。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerTeleportSyncMixin {

    @WrapMethod(method = "teleport(DDDFFLjava/util/Set;)V")
    private void modzuozhi_syncTeleport(double x, double y, double z, float yRot, float xRot,
                                        Set<RelativeMovement> relatives, Operation<Void> original) {
        synchronized (this) {
            original.call(x, y, z, yRot, xRot, relatives);
        }
    }

    @WrapMethod(method = "handleAcceptTeleportPacket")
    private void modzuozhi_syncAcceptTeleport(ServerboundAcceptTeleportationPacket packet, Operation<Void> original) {
        synchronized (this) {
            original.call(packet);
        }
    }

    @WrapMethod(method = "handleMovePlayer")
    private void modzuozhi_syncMovePlayer(ServerboundMovePlayerPacket packet, Operation<Void> original) {
        synchronized (this) {
            original.call(packet);
        }
    }
}
