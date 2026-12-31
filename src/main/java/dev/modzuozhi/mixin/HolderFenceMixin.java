package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.HolderLife;
import net.minecraft.server.level.ChunkHolder;
import org.spongepowered.asm.mixin.*;
import java.util.concurrent.CompletableFuture;

@Mixin(ChunkHolder.class)
public abstract class HolderFenceMixin {
    @Shadow private CompletableFuture<?> saveSync;
    @Shadow private CompletableFuture<?> sendSync;
    @Unique private final Object modzuozhi$fenceLock=new Object();

    @WrapMethod(method="isReadyForSaving")
    private boolean modzuozhi$canSave(Operation<Boolean> original){
        synchronized(modzuozhi$fenceLock){
            return saveSync.isDone() && ((ChunkHolder)(Object)this).getGenerationRefCount()==0;
        }
    }
    @WrapMethod(method="addSaveDependency")
    private void modzuozhi$addSave(CompletableFuture<?> f,Operation<Void> original){
        synchronized(modzuozhi$fenceLock){saveSync=HolderLife.fence(saveSync,f);}
    }
    @WrapMethod(method="addSendDependency")
    private void modzuozhi$addSend(CompletableFuture<?> f,Operation<Void> original){
        synchronized(modzuozhi$fenceLock){sendSync=HolderLife.fence(sendSync,f);}
    }
    @WrapMethod(method="getSaveSyncFuture")
    private CompletableFuture<?> modzuozhi$saveFence(Operation<CompletableFuture<?>> original){
        synchronized(modzuozhi$fenceLock){return saveSync;}
    }
    @WrapMethod(method="getSendSyncFuture")
    private CompletableFuture<?> modzuozhi$sendFence(Operation<CompletableFuture<?>> original){
        synchronized(modzuozhi$fenceLock){return sendSync;}
    }
}
