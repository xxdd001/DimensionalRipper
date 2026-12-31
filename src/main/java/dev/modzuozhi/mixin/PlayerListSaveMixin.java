package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.FaultGuard;
import dev.modzuozhi.core.dimthread.SaveBatch;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 按维度并行保存玩家，整个批次共享暂停保护，提交失败时也等待已派发的任务。 */
@Mixin(PlayerList.class)
public abstract class PlayerListSaveMixin {

    // 天气广播由维度线程触发。沿用原版筛选与发包，避免迭代正在登录/退出的全服列表。
    @org.spongepowered.asm.mixin.injection.Redirect(
            method = "broadcastAll(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/resources/ResourceKey;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private java.util.Iterator<ServerPlayer> modzuozhi_dimensionRecipients(
            List<ServerPlayer> all, net.minecraft.network.protocol.Packet<?> packet,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> key) {
        MinecraftServer server = ((PlayerList) (Object) this).getServer();
        if (!DimThreadCore.MANAGER.isActive(server)) return all.iterator();
        ServerLevel level = server.getLevel(key);
        return level == null ? java.util.Collections.emptyIterator() : level.players().iterator();
    }

    @Shadow
    protected abstract void save(ServerPlayer player);

    @Inject(method = "saveAll", at = @At("HEAD"), cancellable = true)
    private void modzuozhi_parallelSaveAll(CallbackInfo ci) {
        PlayerList self = (PlayerList) (Object) this;
        MinecraftServer server = self.getServer();
        if (!DimThreadCore.MANAGER.isActive(server)) {
            return; // 未开启 / 关服收尾：走原版串行
        }

        if (!server.isSameThread() || !DimThreadCore.MANAGER.freeze(FaultGuard.AWAIT_TIMEOUT_MS)) {
            throw new SaveBatch.Failure(new IllegalStateException("Cannot pause for player save"));
        }
        try {
            Map<ServerLevel, List<ServerPlayer>> byDimension = new LinkedHashMap<>();
            for (ServerPlayer player : self.getPlayers()) {
                if (player.connection != null)
                    byDimension.computeIfAbsent(player.serverLevel(), key -> new ArrayList<>()).add(player);
            }
            if (!byDimension.isEmpty()) {
                try (SaveBatch batch = new SaveBatch(DimThreadCore.getThreadPool(server)::execute)) {
                    byDimension.forEach((level, players) -> batch.submit(level.dimension(), () -> {
                        DimThreadCore.attach(Thread.currentThread(), level);
                        DimThreadCore.swapThreadsAndRun(() -> {
                            for (ServerPlayer player : players) this.save(player);
                        }, level);
                    }));
                }
            }
            ci.cancel();
        } finally {
            DimThreadCore.MANAGER.thaw();
        }
    }
}
