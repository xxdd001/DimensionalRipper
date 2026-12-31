package dev.modzuozhi.mixin;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.network.PlayerChunkSender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 读取待发送区块集合，维护切片只对确实有待发送区块的连接推进发送。 */
@Mixin(PlayerChunkSender.class)
public interface PlayerChunkSenderAccessor {
    @Accessor("pendingChunks")
    LongSet modzuozhi$pendingChunks();
}
