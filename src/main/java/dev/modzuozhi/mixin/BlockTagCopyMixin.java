package dev.modzuozhi.mixin;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets="net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData$BlockEntityInfo")
public abstract class BlockTagCopyMixin {
    @Shadow @Mutable @Final private CompoundTag tag;
    @Inject(method="<init>(IILnet/minecraft/world/level/block/entity/BlockEntityType;Lnet/minecraft/nbt/CompoundTag;)V",at=@At("RETURN"))
    private void modzuozhi$freezeTag(CallbackInfo ci){if(tag!=null)tag=tag.copy();}
}
