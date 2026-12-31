package dev.modzuozhi.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.context.CommandContext;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.DimThreadCore;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** 可选兼容 FakePlayerTester 1.0.0，维持原命令的同步返回值、位置和玩家数据语义。 */
@Pseudo
@Mixin(targets = "dev.modzuozhi.fakeplayertester.FakePlayerCommands", remap = false)
public abstract class FakePlayerBatchMixin {
    @WrapMethod(method = "batchSpawn(Lcom/mojang/brigadier/context/CommandContext;D)I", require = 0)
    private static int modzuozhi_batch(CommandContext<CommandSourceStack> context, double radius,
                                        Operation<Integer> original) {
        var source = context.getSource();
        var server = source.getServer();
        var manager = DimThreadCore.MANAGER;
        if (!server.isSameThread() || !manager.isActive(server)
                || Boolean.getBoolean("dimensionalripper.disableBatchCompat")) {
            return original.call(context, radius);
        }
        long start = System.nanoTime();
        if (!manager.beginLoginBatch(server.overworld(), source.getLevel(), 5000)) {
            source.sendFailure(Component.literal("维度正在保存、暂停或仍在执行任务，本批未开始，请稍后重试"));
            return 0;
        }
        long acquired = System.nanoTime();
        try {
            return original.call(context, radius);
        } finally {
            manager.endLoginBatch();
            ModZuozhi.LOGGER.info("[BatchLogin] 维度 {} 等待 {} ms，批量登录 {} ms",
                    source.getLevel().dimension(), (acquired - start) / 1_000_000L,
                    (System.nanoTime() - acquired) / 1_000_000L);
        }
    }
}
