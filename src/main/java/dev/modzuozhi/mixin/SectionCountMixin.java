package dev.modzuozhi.mixin;
import dev.modzuozhi.core.dimthread.PacketWork;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(LevelChunkSection.class)
public abstract class SectionCountMixin implements PacketWork.Section {
    @Shadow private short nonEmptyBlockCount;
    @Override public short modzuozhi$count(){return nonEmptyBlockCount;}
}
