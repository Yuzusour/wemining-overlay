package com.wemining.overlay.scan;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.alarm.AlarmManager;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 方块变化 → 只把受影响的区块标脏，让调度器在下一个 tick 立刻重扫那几块。
 * <p>
 * 需求背景：周期性全区域重扫（{@code refreshInterval}）天然有最多一个周期的延迟，
 * 挖掉方块后高亮不会马上消失。OMOM 的做法是不扫描、直接在区块 mesher 里画（零延迟），
 * 但那必须注入 Sodium 内部类、而且网格面走地形深度、**做不到穿透**。
 * 这里换成"事件驱动"：注入 {@code LevelChunk#setBlockState} 的 TAIL，
 * 变化发生的下一个 tick 就重扫该区块 —— 延迟 ≤ 50ms，成本只是重扫一个区块。
 * <p>
 * 暴露面判定会跨区块，所以贴着区块边界的方块变化要连带标记相邻区块。
 */
public final class ScanHooks {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/ScanHooks");

    private ScanHooks() {
    }

    /**
     * 由 {@code MixinLevelChunk} 在 {@code LevelChunk#setBlockState} 返回后调用。
     * <p>
     * 必须便宜：每次方块变化都会走这里（包括流体更新），所以只做几次位移与哈希。
     */
    public static void onBlockChanged(LevelChunk chunk, BlockPos pos) {
        try {
            if (chunk == null || pos == null) {
                return;
            }

            final ChunkPos chunkPos = chunk.getPos();
            final int cx = chunkPos.x();
            final int cz = chunkPos.z();

            markChunk(cx, cz);

            // 如果变化的位置正好是警报路径点所在方块，交给警报组件判断要不要删掉路径点
            AlarmManager.INSTANCE.onBlockChanged(chunk, pos);

            // 跨区块的暴露面：边界方块的邻居判定在相邻区块里，必须一起重扫
            final int localX = pos.getX() & 15;
            final int localZ = pos.getZ() & 15;
            final boolean west = localX == 0;
            final boolean east = localX == 15;
            final boolean north = localZ == 0;
            final boolean south = localZ == 15;

            if (west) {
                markChunk(cx - 1, cz);
            }
            if (east) {
                markChunk(cx + 1, cz);
            }
            if (north) {
                markChunk(cx, cz - 1);
            }
            if (south) {
                markChunk(cx, cz + 1);
            }
            if (west && north) {
                markChunk(cx - 1, cz - 1);
            }
            if (west && south) {
                markChunk(cx - 1, cz + 1);
            }
            if (east && north) {
                markChunk(cx + 1, cz - 1);
            }
            if (east && south) {
                markChunk(cx + 1, cz + 1);
            }
        } catch (Throwable t) {
            // 注入点绝不能因为我们的逻辑把游戏搞崩：只记一次
            if (!warned) {
                warned = true;
                LOGGER.warn("onBlockChanged(): failed to mark chunk dirty, instant updates disabled", t);
            }
        }
    }

    private static boolean warned;

    private static void markChunk(int chunkX, int chunkZ) {
        MatchCache.INSTANCE.markDirty(ChunkScanner.chunkKey(chunkX, chunkZ));
    }
}
