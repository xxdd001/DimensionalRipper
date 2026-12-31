package dev.modzuozhi.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import dev.modzuozhi.ModZuozhi;
import dev.modzuozhi.core.dimthread.TickSample;
import net.minecraft.ChatFormatting;
import net.minecraft.server.level.ServerPlayer;
import dev.modzuozhi.core.dimthread.ChunkPrefetcher;
import dev.modzuozhi.core.dimthread.PerfStats;
import dev.modzuozhi.core.dimthread.DimThreadCore;
import dev.modzuozhi.core.dimthread.EntityTickParallel;
import dev.modzuozhi.core.dimthread.FaultGuard;
import dev.modzuozhi.core.dimthread.FineGrainScheduler;
import dev.modzuozhi.core.dimthread.ShardGate;
import dev.modzuozhi.core.dimthread.ChunkDriver;
import dev.modzuozhi.core.dimthread.ChunkMaintenance;
import dev.modzuozhi.core.dimthread.ChunkUnloadOffload;
import dev.modzuozhi.core.dimthread.FullChunkConversion;
import dev.modzuozhi.core.dimthread.TerrainCompute;
import dev.modzuozhi.core.dimthread.TerrainScheduler;
import dev.modzuozhi.core.dimthread.TpsTracker;
import dev.modzuozhi.core.filter.SerDesFilter;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import static net.minecraft.commands.Commands.literal;

/**
 * modzuozhi 管理命令。
 * <p>
 * 全局多线程优化<b>默认启用</b>，不提供全局开关（运行时切换全局并行风险高，容易引发
 * 状态不一致问题）。若触发自动降级（见 {@link FaultGuard}），默认退回原版串行，重启游戏
 * 即恢复启用，也可执行 {@code /dimensionalripper fine on} 手动复位。
 * <p>
 * /dimensionalripper fine on|off - 单独开关"细粒度并行"（维度内 TE/区块/实体并行，默认开启）。
 * /dimensionalripper nocollide on|off - 单独开关"禁用实体间碰撞"（Mob Collision Off 模式，默认开启）。
 * /dimensionalripper status - 查看当前运行状态、降级情况与故障原因。
 */
public final class MasterCommand {
    private MasterCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("drsample").requires(source -> source.hasPermission(2))
                .executes(MasterCommand::sample));
        dispatcher.register(
                literal("dimensionalripper")
                        .then(literal("status").executes(MasterCommand::status))
                        .then(literal("prefetch").requires(source -> source.hasPermission(2))
                                .then(literal("on").executes(ctx -> prefetch(ctx,true)))
                                .then(literal("off").executes(ctx -> prefetch(ctx,false))))
                        .then(literal("trackingcache").requires(source -> source.hasPermission(2))
                                .then(literal("on").executes(ctx -> tracking(ctx,true)))
                                .then(literal("off").executes(ctx -> tracking(ctx,false))))
                        .then(literal("perf").requires(source -> source.hasPermission(2))
                                .executes(ctx -> perf(ctx, "show"))
                                .then(literal("on").executes(ctx -> perf(ctx, "on")))
                                .then(literal("off").executes(ctx -> perf(ctx, "off")))
                                .then(literal("reset").executes(ctx -> perf(ctx, "reset"))))
                        .then(literal("fine").requires(source -> source.hasPermission(2))
                                .then(literal("on").executes(ctx -> setFine(ctx, true)))
                                .then(literal("off").executes(ctx -> setFine(ctx, false)))
                                .then(literal("sharded")
                                        .then(literal("on").executes(ctx -> setSharded(ctx, true)))
                                        .then(literal("off").executes(ctx -> setSharded(ctx, false)))))
                        .then(literal("nocollide").requires(source -> source.hasPermission(2))
                                .then(literal("on").executes(ctx -> setNoCollide(ctx, true)))
                                .then(literal("off").executes(ctx -> setNoCollide(ctx, false))))
                        .then(literal("tewhitelist").requires(source -> source.hasPermission(2))
                                .then(net.minecraft.commands.Commands.argument("type", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                                        .executes(MasterCommand::teWhitelist)))
                        .then(literal("teunwhitelist").requires(source -> source.hasPermission(2))
                                .then(net.minecraft.commands.Commands.argument("type", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                                        .executes(MasterCommand::teUnwhitelist)))
                        .then(literal("terrain").requires(source -> source.hasPermission(2))
                                .executes(MasterCommand::terrain)
                                .then(literal("reset").executes(MasterCommand::terrainReset))));
    }

    private static int tracking(CommandContext<CommandSourceStack> ctx, boolean value) {
        PerfStats.trackingCache = value;
        ctx.getSource().sendSuccess(() -> Component.literal("移动追踪快照已" + (value ? "开启" : "关闭")), false);
        return 1;
    }

    private static int prefetch(CommandContext<CommandSourceStack> ctx, boolean value) {
        ChunkPrefetcher.ENABLED = value;
        ctx.getSource().sendSuccess(() -> Component.literal("额外区块预取已" + (value ? "开启" : "关闭")), false);
        return 1;
    }

    private static int sample(CommandContext<CommandSourceStack> ctx) {
        var source = ctx.getSource();
        var server = source.getServer();
        var id = source.getEntity() instanceof ServerPlayer player ? player.getUUID() : null;
        var keys = new java.util.ArrayList<ResourceKey<Level>>();
        for (ServerLevel level : server.getAllLevels()) keys.add(level.dimension());
        String settings = "trackingCache " + (PerfStats.trackingCache ? "ON" : "OFF")
                + "    prefetch " + (ChunkPrefetcher.ENABLED ? "ON" : "OFF");
        String message = TickSample.start(keys, settings, report -> {
            ModZuozhi.LOGGER.info("Tick 采样报告 {} {}", report.folder(), report.warning());
            if (!server.isRunning()) return;
            server.execute(() -> {
                var recipient = id == null ? null : server.getPlayerList().getPlayer(id);
                if (id != null && recipient == null) return;
                java.util.function.Consumer<Component> send = line -> {
                    if (recipient != null) recipient.sendSystemMessage(line);
                    else server.sendSystemMessage(line);
                };
                send.accept(Component.literal(String.format(java.util.Locale.ROOT,
                        "全维度 %.1f 秒  |  TPS  ·  平均工作 ms/拍",report.seconds())).withStyle(ChatFormatting.GOLD));
                double max = Math.max(50,report.rows().stream().mapToDouble(TickSample.Row::ms).max().orElse(0));
                for (var row : report.rows()) {
                    if (row.ticks() == 0) {
                        send.accept(Component.literal(row.label()+"  暂无样本").withStyle(ChatFormatting.GRAY));
                        continue;
                    }
                    int bars = Math.max(1,(int)Math.round(14*row.ms()/max));
                    send.accept(Component.literal(row.label()+"  ")
                            .append(Component.literal("|".repeat(bars))
                                    .withStyle(row.ms()>50 ? ChatFormatting.RED : ChatFormatting.GREEN))
                            .append(String.format(java.util.Locale.ROOT,"  %.1f TPS  %.2f ms",row.tps(),row.ms())));
                }
                if (report.folder()!=null) send.accept(Component.literal("服务端目录 " + report.folder()));
                if (!report.warning().isEmpty()) send.accept(Component.literal("报告导出不完整，请查看服务端日志"));
            });
        });
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int perf(CommandContext<CommandSourceStack> ctx, String op) {
        String message = PerfStats.command(op) + "\n额外预取=" + (ChunkPrefetcher.ENABLED ? "开" : "关")
                + "，移动追踪快照=" + (PerfStats.trackingCache ? "开" : "关") + "，" + PerfStats.forWorld(ctx.getSource().getLevel().dimension());
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int setFine(CommandContext<CommandSourceStack> ctx, boolean enabled) {
        if (!ctx.getSource().getServer().isSameThread() || !DimThreadCore.MANAGER.freeze(5000L)) {
            ctx.getSource().sendFailure(Component.literal("维度尚未空闲，未切换并行模式"));
            return 0;
        }
        try {
            if (enabled && FaultGuard.pending()) {
                ctx.getSource().sendFailure(Component.literal("正在等待故障回退，暂不能重启"));
                return 0;
            }
            if (enabled) {
                FaultGuard.reset();
                ModZuozhi.ENABLED = true;
            }
            FineGrainScheduler.setEnabled(enabled);
        } finally {
            DimThreadCore.MANAGER.thaw();
        }
        ctx.getSource().sendSuccess(() ->
                Component.literal("细粒度并行已" + (enabled ? "开启" : "关闭")), false);
        return 1;
    }

    private static int setSharded(CommandContext<CommandSourceStack> ctx, boolean enabled) {
        EntityTickParallel.setSharded(enabled);
        ctx.getSource().sendSuccess(() ->
                Component.literal("分片并行（实体/TE/区块环境）已" + (enabled ? "开启" : "关闭")), false);
        return 1;
    }

    private static int setNoCollide(CommandContext<CommandSourceStack> ctx, boolean enabled) {
        ModZuozhi.MOB_COLLISION_OFF = enabled;
        ctx.getSource().sendSuccess(() ->
                Component.literal("实体间碰撞已" + (enabled ? "禁用" : "恢复")), false);
        ModZuozhi.LOGGER.info("[ModZuozhi] 实体间碰撞已切换为 {}", enabled ? "禁用" : "恢复");
        return 1;
    }

    /** 将指定 TE 注册名加入 modded 并行白名单（仅影响该 TE，不改全局 lockModded 保守策略）。 */
    private static int teWhitelist(CommandContext<CommandSourceStack> ctx) {
        String type = ResourceLocationArgument.getId(ctx, "type").toString();
        SerDesFilter.whitelistModded(type);
        ctx.getSource().sendSuccess(() ->
                Component.literal("TE 白名单已添加: " + type + "（清单: " + SerDesFilter.moddedWhitelist() + "）"), false);
        ModZuozhi.LOGGER.info("[ModZuozhi] TE 白名单新增 {}", type);
        return 1;
    }

    /** 将指定 TE 注册名移出 modded 并行白名单（恢复该 modded TE 默认的强制串行）。 */
    private static int teUnwhitelist(CommandContext<CommandSourceStack> ctx) {
        String type = ResourceLocationArgument.getId(ctx, "type").toString();
        boolean removed = SerDesFilter.unwhitelistModded(type);
        ctx.getSource().sendSuccess(() ->
                Component.literal("TE 白名单已" + (removed ? "移除" : "移除（原本不在白名单中）") + ": " + type
                        + "（清单: " + SerDesFilter.moddedWhitelist() + "）"), false);
        ModZuozhi.LOGGER.info("[ModZuozhi] TE 白名单移除 {}", type);
        return 1;
    }

    private static int terrain(CommandContext<CommandSourceStack> ctx) {
        String msg = ChunkDriver.report() + "\n" + TerrainScheduler.report() + "\n"
                + FullChunkConversion.report() + "\n" + ChunkUnloadOffload.report() + "\n"
                + ChunkMaintenance.report() + "\n" + TerrainCompute.report();
        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int terrainReset(CommandContext<CommandSourceStack> ctx) {
        ChunkDriver.reset();
        TerrainScheduler.reset();
        FullChunkConversion.reset();
        ChunkUnloadOffload.reset();
        ChunkMaintenance.reset();
        TerrainCompute.reset();
        ctx.getSource().sendSuccess(() -> Component.literal("地形调度与阶段并行统计已重置"), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        String fine = FineGrainScheduler.isEnabled() ? "开启" : "关闭";
        String noCollide = ModZuozhi.MOB_COLLISION_OFF ? "开启" : "关闭";
        String fineMark = FaultGuard.isFineDegraded() ? "（已自动降级）" : "";
        // 全局始终默认启用，不提供开关；FaultGuard 若触发全局降级，其信息已写入 reason。
        String reason = FaultGuard.getReason();

        ServerLevel level = ctx.getSource().getLevel();
        ResourceKey<Level> dimension = level.dimension();
        // 维度并行激活时：同时展示当前维度 loop 的完整工作耗时 TPS 与主线程 TPS；
        // 后者能捕获批量登录/命令、playerList 广播等主线程阻塞。
        // 全局被 FaultGuard 降级关闭（退回原版串行，维度 loop 已停、recordDimension 不再更新）时：
        // 用主线程 tick 间隔样本，它才是当前真实 tick 周期。
        boolean active = DimThreadCore.MANAGER.isActive(level.getServer());
        double mainTps = TpsTracker.tps();
        String tpsText = active
                ? String.format("TPS：%.1f（主线程 %.1f），工作 MSPT：%.2f，维度内并行：%s",
                        TpsTracker.tps(dimension), mainTps, TpsTracker.mspt(dimension),
                        FaultGuard.allows(dimension) && FineGrainScheduler.isEnabled() ? "开" : "关")
                : String.format("TPS：%.1f（原版串行）", mainTps);

        String msg = String.format(
                "modzuozhi 状态：细粒度=%s%s，分片并行=%s，禁碰撞=%s，故障原因：%s\n"
                        + "当前维度：%s，%s，掉拍分片累计：实体 %d / TE %d / 区块环境 %d\n进程累计完成子任务 %d，批处理实体成功 Tick %d，排队或执行中 %d",
                fine, fineMark,
                EntityTickParallel.isSharded() ? "开启" : "关闭",
                noCollide, reason,
                dimensionName(dimension), tpsText,
                EntityTickParallel.missedShards(), ShardGate.teMissed(), ShardGate.chunkMissed(),
                FineGrainScheduler.completed(), EntityTickParallel.ticked(), FineGrainScheduler.activeSubTasks());
        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    /** 把维度 key 映射成玩家可读的中文名。 */
    private static String dimensionName(ResourceKey<Level> dimension) {
        return switch (dimension.location().getPath()) {
            case "overworld" -> "主世界";
            case "the_nether" -> "下界";
            case "the_end" -> "末地";
            default -> dimension.location().toString();
        };
    }
}