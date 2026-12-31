package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.DistanceManagerLock;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 从回调所属的 ServerLevel 解析管理器。迁移时 entity.level() 可能已经改变。
 * 用同一把可重入锁代替原先的 manager → callbacks 两级锁，避免反向取锁。
 */
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks")
public abstract class ServerLevelEntityCallbacksMixin {
    @Unique private ServerLevel modzuozhi_owner;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void modzuozhi_bindLevel(ServerLevel owner, CallbackInfo ci) {
        modzuozhi_owner = owner;
    }

    @Unique
    private void modzuozhi_withOwner(Entity entity, Operation<Void> original) {
        // 世界构造期间 chunkSource 可能尚未赋值，只在实际回调时解析。
        DistanceManagerLock lock = DistanceManagerLock.of(modzuozhi_owner.getChunkSource());
        lock.lock();
        try {
            original.call(entity);
        } finally {
            lock.unlock();
        }
    }

    @WrapMethod(method = "onTrackingStart")
    private void modzuozhi_syncTrackingStart(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }

    @WrapMethod(method = "onTrackingEnd")
    private void modzuozhi_syncTrackingEnd(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }

    @WrapMethod(method = "onDestroyed")
    private void modzuozhi_syncDestroyed(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }

    @WrapMethod(method = "onSectionChange")
    private void modzuozhi_syncSectionChange(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }

    @WrapMethod(method = "onTickingStart")
    private void modzuozhi_syncTickingStart(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }

    @WrapMethod(method = "onTickingEnd")
    private void modzuozhi_syncTickingEnd(Entity entity, Operation<Void> original) {
        modzuozhi_withOwner(entity, original);
    }
}
