package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.DimThreadCore;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** 客户端主动 halt(true) 也会移除非房主玩家。保留原 executeBlocking 和 join 语义。 */
@Mixin(IntegratedServer.class)
public abstract class IntegratedServerHaltMixin {
    @ModifyArg(method = "halt", index = 0, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/server/IntegratedServer;executeBlocking(Ljava/lang/Runnable;)V"))
    private Runnable modzuozhi_beforeRemovePlayers(Runnable removePlayers) {
        IntegratedServer server = (IntegratedServer) (Object) this;
        return () -> {
            DimThreadCore.MANAGER.prepareOwnerStop(server);
            removePlayers.run();
        };
    }
}
