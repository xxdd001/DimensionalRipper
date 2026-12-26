package dev.modzuozhi.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 维度内玩家列表并发化（修复实体并行下的玩家列表 CME）。
 * <p>
 * 原版 {@code ServerLevel.players} 为普通 {@code ArrayList}，在单线程 tick 下无碍；但本模组
 * 维度循环模型下：
 * <ul>
 *     <li>主线程在 {@code MinecraftServerDimMixin.tickChildren} 中通过 {@code DimensionChangeQueue.flush()}
 *         执行跨维度传送，玩家进入/离开维度会在 {@code EntityCallbacks.onTrackingStart/onTrackingEnd}
 *         中对各维度的 {@code players} 执行 add/remove；玩家登录/退出同理；</li>
 *     <li>同时各维度 {@code LevelTickLoop} 独立自排程，其实体并行子任务线程正在执行生物 AI，
 *         例如炽足兽 {@code TemptGoal.canUse → EntityGetter.getNearestPlayer → getNearestEntity}
 *         直接遍历本维度 {@code players}。写线程修改 {@code ArrayList} 的 modCount 时，读线程迭代中
 *         即抛 {@code ConcurrentModificationException}（实测日志：主世界传送进下界后 93ms，
 *         下界实体子任务抛 CME，导致该实体本 tick AI 中断并累计 FaultGuard 失败计数）。</li>
 * </ul>
 * <p>
 * 修复：替换为 {@link CopyOnWriteArrayList}。读/遍历无锁读取数组快照（不复制数组、不阻塞并行
 * 实体 tick），写操作（玩家加入/离开维度/退出，频率极低且玩家数很少）复制数组，开销可忽略；
 * 迭代期间并发增删不会抛 CME，也不需要引入额外的全局锁，不影响现有分片并行与掉拍模型。
 * 采用与 {@code EntityLookupMixin}/{@code SectionStorageMixin} 一致的 {@code @Shadow} 初始值替换模式。
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelPlayersMixin {

    /** 维度内玩家列表：并发读安全、迭代快照化的 {@code List}。 */
    @Shadow
    @Final
    @Mutable
    final List<ServerPlayer> players = new CopyOnWriteArrayList<>();
}
