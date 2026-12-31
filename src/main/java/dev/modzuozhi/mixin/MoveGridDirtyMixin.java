package dev.modzuozhi.mixin;

import dev.modzuozhi.core.dimthread.MoveGrid;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class MoveGridDirtyMixin {
    @Inject(method="setPosRaw",at=@At("HEAD"))
    private void modzuozhi$crossCell(double x,double y,double z,CallbackInfo ci){
        if((Object)this instanceof ServerPlayer p && MoveGrid.crossed(p.getX(),p.getZ(),x,z))
            MoveGrid.changed(p);
    }
    @Inject(method={"addPassenger","removePassenger"},at=@At("HEAD"))
    private void modzuozhi$passengerChange(Entity passenger,CallbackInfo ci){
        if((Object)this instanceof ServerPlayer p)MoveGrid.changed(p);
    }
}
