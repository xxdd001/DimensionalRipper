package dev.modzuozhi.mixin;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundLevelChunkPacketData.class)
public abstract class HeightCopyMixin {
    @Shadow @Mutable @Final private CompoundTag heightmaps;
    @Inject(method="<init>(Lnet/minecraft/world/level/chunk/LevelChunk;)V",at=@At("RETURN"))
    private void modzuozhi$freezeHeight(CallbackInfo ci){heightmaps=heightmaps.copy();}
}
