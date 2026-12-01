package com.wemining.overlay.alarm;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.compat.XaeroCompat;
import com.wemining.overlay.config.Configs;
import com.wemining.overlay.scan.ChunkResult;
import com.wemining.overlay.scan.ChunkScanner;
import com.wemining.overlay.scan.MatchCache;
import com.wemining.overlay.scan.SectionResult;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import com.wemining.overlay.scan.BlockMatcher;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 警报组件：按固定间隔检查「已高亮且命中警报黑名单」的方块，找到离玩家最近的一个，
 * 播一次提示音并在聊天栏给出可点击复制的坐标。
 * <p>
 * 判定在扫描期完成（{@link SectionResult#ALARM_BIT}），所以这里只做几何比较，
 * 不查方块状态、不查表 —— 每隔 N 秒扫一遍缓存即可，开销与命中数线性相关。
 * <p>
 * 注意：警报依赖扫描结果，所以「启用叠加层」关闭时不会有数据（也就不会响）。
 */
public final class AlarmManager {
    /** 全局单例：方块变化钩子（{@code ScanHooks}）需要直接通知它。 */
    public static final AlarmManager INSTANCE = new AlarmManager();

    /** 方块变化钩子：如果正好是警报路径点所在方块，立刻判断要不要删掉路径点。 */
    public void onBlockChanged(LevelChunk chunk, BlockPos pos) {
        if (this.waypointPos == null || pos == null || !this.waypointPos.equals(pos)) {
            return;
        }

        try {
            if (!BlockMatcher.INSTANCE.isAlarmBlock(chunk.getBlockState(pos))) {
                LOGGER.info("onBlockChanged(): alarm block at {} is gone, removing the Xaero waypoint", pos);
                this.clearWaypoint();
            }
        } catch (Throwable t) {
            LOGGER.warn("onBlockChanged(): failed to verify the alarm block", t);
        }
    }

    /** 每 tick 兜底校验一次（覆盖钩子没覆盖到的情形）。 */
    private void verifyWaypoint(Minecraft mc) {
        if (this.waypointPos == null || mc.level == null) {
            return;
        }

        try {
            if (!BlockMatcher.INSTANCE.isAlarmBlock(mc.level.getBlockState(this.waypointPos))) {
                this.clearWaypoint();
            }
        } catch (Throwable ignored) {
            // 世界切换瞬间可能抛，忽略
        }
    }

    /** 删掉 Xaero 路径点并清空记录。 */
    private void clearWaypoint() {
        this.waypointPos = null;
        XaeroCompat.removeAlarmWaypoint();
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/AlarmManager");

    private static final String MSG_FOUND = WeMiningOverlay.MOD_ID + ".alarm.found";
    private static final String MSG_DISTANCE = WeMiningOverlay.MOD_ID + ".alarm.distance";
    private static final String MSG_HOVER = WeMiningOverlay.MOD_ID + ".alarm.hover";

    /** 下一次允许检查的时间点（System.nanoTime）。 */
    private long nextCheckNanos;

    /** 当前「WeMining 警报」路径点所在的方块坐标（没有则为 null）。 */
    private BlockPos waypointPos;

    /** 每 tick 调用；内部自己按「秒」节流，同时负责清理过期路径点。 */
    public void tick(Minecraft mc) {
        final boolean alarmEnabled = Configs.ENABLE_ALARM.getBooleanValue();
        final boolean xaeroEnabled = Configs.ALARM_XAERO_WAYPOINT.getBooleanValue();

        // 警报关闭 / Xaero 标记关闭 → 立刻删掉我们加的路径点
        if (!alarmEnabled || !xaeroEnabled) {
            if (this.waypointPos != null) {
                this.clearWaypoint();
            }

            this.nextCheckNanos = 0L;
            return;
        }

        if (mc == null || mc.level == null || mc.player == null) {
            return;
        }

        // 兜底检查：警报路径点所在的方块已经不再是警报方块（被挖掉/替换）→ 删掉路径点
        this.verifyWaypoint(mc);

        if (!Configs.ENABLE_OVERLAY.getBooleanValue()) {
            return;
        }

        final long now = System.nanoTime();

        if (now < this.nextCheckNanos) {
            return;
        }

        final int seconds = Math.max(1, Configs.ALARM_INTERVAL.getIntegerValue());
        this.nextCheckNanos = now + seconds * 1_000_000_000L;

        try {
            this.check(mc.player);
        } catch (Throwable t) {
            LOGGER.warn("tick(): alarm check failed", t);
        }
    }

    /** 在缓存里找离玩家最近的警报方块；找到就响铃 + 发坐标。 */
    private void check(LocalPlayer player) {
        final MatchCache cache = MatchCache.INSTANCE;

        if (cache.size() == 0) {
            return;
        }

        boolean found = false;
        int bestX = 0;
        int bestY = 0;
        int bestZ = 0;
        double bestDistSq = Double.MAX_VALUE;

        final double px = player.getX();
        final double py = player.getY();
        final double pz = player.getZ();

        for (long key : cache.keyArray()) {
            final ChunkResult chunk = cache.get(key);

            if (chunk.isEmpty()) {
                continue;
            }

            final int chunkX = ChunkScanner.unpackChunkX(key) << 4;
            final int chunkZ = ChunkScanner.unpackChunkZ(key) << 4;
            final int minSectionY = chunk.minSectionY();
            final SectionResult[] sections = chunk.sections();

            for (int i = 0; i < sections.length; i++) {
                final SectionResult result = sections[i];

                if (result == null || result.isEmpty()) {
                    continue;
                }

                final byte[] masks = result.faceMask();

                if (masks == null) {
                    continue;
                }

                final int originY = (minSectionY + i) << 4;
                final short[] indices = result.indices();

                for (int n = 0; n < indices.length; n++) {
                    if ((masks[n] & SectionResult.ALARM_BIT) == 0) {
                        continue;
                    }

                    final int index = indices[n];
                    final int x = chunkX + SectionResult.localX(index);
                    final int y = originY + SectionResult.localY(index);
                    final int z = chunkZ + SectionResult.localZ(index);

                    final double dx = x + 0.5 - px;
                    final double dy = y + 0.5 - py;
                    final double dz = z + 0.5 - pz;
                    final double distSq = dx * dx + dy * dy + dz * dz;

                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestX = x;
                        bestY = y;
                        bestZ = z;
                        found = true;
                    }
                }
            }
        }

        if (!found) {
            // 缓存里已经没有任何警报方块 → 路径点也没有意义了
            if (this.waypointPos != null) {
                this.clearWaypoint();
            }

            return;
        }

        this.alert(player, bestX, bestY, bestZ, Math.round(Math.sqrt(bestDistSq)));
    }

    /** 提示音 + 聊天栏提醒（坐标可点击复制成 {@code x y z}，方便直接贴在 /tp 后面）。 */
    private void alert(LocalPlayer player, int x, int y, int z, long distance) {
        player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);

        // Xaero 集成：维护一个「WeMining 警报」路径点（Xaero 地图标记 + XaeroPlus 光柱）
        if (Configs.ALARM_XAERO_WAYPOINT.getBooleanValue()) {
            XaeroCompat.showAlarmWaypoint(player, x, y, z);
        }

        // 坐标格式：64,62,86（用户指定，不加空格、不加轴标）
        final String plain = x + "," + y + "," + z;
        final String display = plain;

        // 坐标保持白色普通文本（不加颜色/加粗），只保留"点击复制"与悬浮提示
        final Component coords = Component.literal(display)
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent.CopyToClipboard(plain))
                        .withHoverEvent(new HoverEvent.ShowText(Component.translatable(MSG_HOVER))));

        player.sendSystemMessage(Component.translatable(MSG_FOUND)
                .withStyle(ChatFormatting.GOLD)
                .append(coords)
                .append(Component.translatable(MSG_DISTANCE, distance).withStyle(ChatFormatting.GRAY)));

        this.waypointPos = new BlockPos(x, y, z);
        LOGGER.info("alert(): nearest alarm block at ({}, {}, {}), distance {}", x, y, z, distance);
    }
}
