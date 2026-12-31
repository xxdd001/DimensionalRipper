package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.modzuozhi.core.dimthread.BulkKillGuard;
import java.util.Collection;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.commands.KillCommand;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(KillCommand.class)
public abstract class KillCommandMixin {
    @WrapMethod(method = "kill(Lnet/minecraft/commands/CommandSourceStack;Ljava/util/Collection;)I")
    private static int modzuozhi_bulkKill(CommandSourceStack source, Collection<? extends Entity> targets,
                                            Operation<Integer> original) {
        return BulkKillGuard.run(source, targets, original);
    }
}
