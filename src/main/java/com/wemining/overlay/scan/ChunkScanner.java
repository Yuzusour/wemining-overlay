package com.wemining.overlay.scan;

import java.util.List;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.config.Configs;
import com.wemining.overlay.selection.SelectionSnapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 扫描**一整个区块**（16 × 世界高度 × 16），一次性扫完所有 section（需求：直接一次性扫描一整个区块）。
 * <p>
 * 只在客户端主线程调用（{@code getBlockState} 非线程安全），分帧预算由
 * {@link ScanCoordinator} 按「区块/每 tick」控制。
 * <p>
 * 单区块的代价为什么可以接受：每个 section 先做 {@code hasOnlyAir()} 与
 * {@code maybeHas(matcher)} 两道调色板级短路，绝大多数 section 直接跳过；真正逐方块循环的
 * 只有确实含白名单方块的 section。
 */
public final class ChunkScanner {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/ChunkScanner");

    /** 区块边长（方块数）。 */
    public static final int SIZE = 16;

    /**
     * 选区裁剪盒。扫描粒度是整区块，但结果只在选区内的方块上生成；
     * 同时用它在纵向收窄要扫的 section 范围（只扫选区覆盖的那几段）。
     */
    private List<SelectionSnapshot.BoxBounds> clipBoxes = List.of();

    /** 由 {@link ScanCoordinator} 在选区变化时设置。 */
    public void setClipBoxes(List<SelectionSnapshot.BoxBounds> boxes) {
        this.clipBoxes = (boxes == null || boxes.isEmpty()) ? List.of() : List.copyOf(boxes);
    }

    private boolean isInsideClip(int x, int y, int z) {
        if (this.clipBoxes.isEmpty()) {
            return true;
        }

        for (SelectionSnapshot.BoxBounds box : this.clipBoxes) {
            if (x >= box.minX() && x <= box.maxX()
                    && y >= box.minY() && y <= box.maxY()
                    && z >= box.minZ() && z <= box.maxZ()) {
                return true;
            }
        }

        return false;
    }

    /**
     * 该区块是否已加载（{@code load = false} 保证不生成区块）。
     * <p>
     * PLAN 风险 R7 的规避点：绝不用 {@code getChunk(..., true)} / {@code getChunkAt}，
     * 否则会强制加载/生成区块导致卡顿。
     */
    public boolean isChunkLoaded(ClientLevel level, int chunkX, int chunkZ) {
        if (level == null) {
            return false;
        }

        return level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) != null;
    }

    /**
     * 扫一个整区块。
     *
     * @param level   客户端世界
     * @param chunkX  区块 X
     * @param chunkZ  区块 Z
     * @param minY    世界最低 y（{@code Level#getMinY()}）
     * @param maxY    世界最高 y（不含，{@code Level#getMaxY()}）
     * @param matcher 白名单判定器
     * @return 该区块的结果；未加载/无命中返回 {@link ChunkResult#EMPTY}
     */
    public ChunkResult scan(ClientLevel level, int chunkX, int chunkZ, int minY, int maxY, BlockMatcher matcher) {
        if (level == null || matcher == null) {
            return ChunkResult.EMPTY;
        }

        // load = false：只取已加载的区块，绝不触发加载/生成（PLAN §4.3 / R7）
        final LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);

        if (chunk == null) {
            return ChunkResult.EMPTY;
        }

        // 纵向范围：先按选区收窄（选区通常只覆盖十几~几十格），再夹到世界高度内
        final int blockMinX = chunkX << 4;
        final int blockMinZ = chunkZ << 4;
        int y1 = maxY - 1;
        int y2 = minY;

        if (this.clipBoxes.isEmpty()) {
            y1 = maxY - 1;
            y2 = minY;
        } else {
            boolean any = false;

            for (SelectionSnapshot.BoxBounds box : this.clipBoxes) {
                if (box.maxX() < blockMinX || box.minX() > blockMinX + 15
                        || box.maxZ() < blockMinZ || box.minZ() > blockMinZ + 15) {
                    continue;
                }

                any = true;
                y1 = Math.min(y1, Math.max(box.minY(), minY));
                y2 = Math.max(y2, Math.min(box.maxY(), maxY - 1));
                break;
            }

            if (!any) {
                return ChunkResult.EMPTY;
            }
        }

        final int firstSectionY = Math.max(minY >> 4, y1 >> 4);
        final int lastSectionY = Math.min((maxY - 1) >> 4, y2 >> 4);

        if (firstSectionY > lastSectionY) {
            return ChunkResult.EMPTY;
        }

        final LevelChunkSection[] sections = chunk.getSections();
        final int minSectionIndex = minY >> 4;
        final SectionResult[] results = new SectionResult[lastSectionY - firstSectionY + 1];
        boolean anyHit = false;

        for (int sy = firstSectionY; sy <= lastSectionY; sy++) {
            final SectionResult result = this.scanSection(level, sections, minSectionIndex, sy, blockMinX, blockMinZ,
                    matcher);
            results[sy - firstSectionY] = result;

            if (!result.isEmpty()) {
                anyHit = true;
            }
        }

        if (!anyHit) {
            return ChunkResult.EMPTY;
        }

        return ChunkResult.of(firstSectionY, results);
    }

    /** 扫区块里的一个 section（区块对象已经拿到，不重复取）。 */
    private SectionResult scanSection(ClientLevel level, LevelChunkSection[] sections, int minSectionIndex,
                                      int sectionY, int chunkBlockX, int chunkBlockZ, BlockMatcher matcher) {
        final int sectionIndex = sectionY - minSectionIndex;

        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            return SectionResult.EMPTY;
        }

        final LevelChunkSection section = sections[sectionIndex];

        if (section == null || section.hasOnlyAir()) {
            return SectionResult.EMPTY;
        }

        // 调色板级短路：段内不可能有匹配方块时直接跳过（保守判据，不会漏检）
        if (!section.maybeHas(matcher::matches)) {
            return SectionResult.EMPTY;
        }

        // 新扫描策略：只保留「客户端至少会渲染一个面」的方块（暴露过滤）。
        // isSolidRender() 为 false 的邻居（空气/水/岩浆/发光地衣/藤蔓…）不遮挡，所以
        // 「发光地衣盖住的矿」依然算暴露。
        final boolean exposedOnly = Configs.EXPOSED_ONLY.getBooleanValue();
        final int originY = sectionY << 4;

        short[] buffer = new short[64];
        byte[] slotBuffer = new byte[64];
        // mask 始终分配：bit 0..5 是暴露面（不裁剪时全置 1），bit 6 是警报标记
        byte[] maskBuffer = new byte[64];
        int count = 0;

        for (int y = 0; y < SIZE; y++) {
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    final BlockState state = section.getBlockState(x, y, z);

                    if (!matcher.matches(state)) {
                        continue;
                    }

                    final int worldX = chunkBlockX + x;
                    final int worldY = originY + y;
                    final int worldZ = chunkBlockZ + z;

                    if (!this.isInsideClip(worldX, worldY, worldZ)) {
                        continue;
                    }

                    int mask = SectionResult.ALL_FACES;

                    if (exposedOnly) {
                        mask = faceMask(level, section, chunkBlockX, originY, chunkBlockZ, x, y, z);

                        // 6 个面全被不透明方块挡住 → 客户端根本不会渲染它，直接跳过
                        if (mask == 0) {
                            continue;
                        }
                    }

                    // 命中警报黑名单时打上 bit 6（警报检查只看这一位，不再逐块查表）
                    if (matcher.isAlarmBlock(state)) {
                        mask |= SectionResult.ALARM_BIT;
                    }

                    if (count == buffer.length) {
                        final int grown = buffer.length << 1;
                        buffer = java.util.Arrays.copyOf(buffer, grown);
                        slotBuffer = java.util.Arrays.copyOf(slotBuffer, grown);
                        maskBuffer = java.util.Arrays.copyOf(maskBuffer, grown);
                    }

                    buffer[count] = (short) SectionResult.toIndex(x, y, z);
                    slotBuffer[count] = ColorTable.INSTANCE.slotFor(state.getBlock());

                    maskBuffer[count] = (byte) mask;

                    count++;
                }
            }
        }

        if (count == 0) {
            return SectionResult.EMPTY;
        }

        return SectionResult.of(buffer, count, slotBuffer, maskBuffer);
    }

    /**
     * 计算 6 个面的暴露掩码（bit 0..5 = -X,+X,-Y,+Y,-Z,+Z；1 = 暴露 = 要画）。
     * <p>
     * 段内邻居走 {@code LevelChunkSection#getBlockState}（零成本），跨段/跨区块才回落
     * {@code level.getBlockState}。返回值 0 表示这块被完全埋住、客户端不会渲染它。
     * 掩码同时用于"整个跳过"和"只画暴露面"，一次算完两用。
     */
    private int faceMask(ClientLevel level, LevelChunkSection section,
                         int originX, int originY, int originZ, int x, int y, int z) {
        int mask = 0;

        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x - 1, y, z))) {
            mask |= 1 << 0;
        }
        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x + 1, y, z))) {
            mask |= 1 << 1;
        }
        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x, y - 1, z))) {
            mask |= 1 << 2;
        }
        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x, y + 1, z))) {
            mask |= 1 << 3;
        }
        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x, y, z - 1))) {
            mask |= 1 << 4;
        }
        if (!BlockMatcher.isOpaqueFullCube(neighbour(level, section, originX, originY, originZ, x, y, z + 1))) {
            mask |= 1 << 5;
        }

        return mask;
    }

    private BlockState neighbour(ClientLevel level, LevelChunkSection section,
                                 int originX, int originY, int originZ, int lx, int ly, int lz) {
        if (lx >= 0 && lx < SIZE && ly >= 0 && ly < SIZE && lz >= 0 && lz < SIZE) {
            return section.getBlockState(lx, ly, lz);
        }

        return level.getBlockState(new BlockPos(originX + lx, originY + ly, originZ + lz));
    }

    // ---------------------------------------------------------------- 区块键打包

    /** 区块坐标 → long 键（x 高 32 位，z 低 32 位）。 */
    public static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    public static int unpackChunkX(long chunkKey) {
        return (int) (chunkKey >> 32);
    }

    public static int unpackChunkZ(long chunkKey) {
        return (int) chunkKey;
    }

    /** 方块坐标 → 区块坐标（算术右移即向下取整）。 */
    public static int blockToChunkCoord(int blockCoord) {
        return blockCoord >> 4;
    }
}
