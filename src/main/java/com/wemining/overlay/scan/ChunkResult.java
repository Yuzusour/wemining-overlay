package com.wemining.overlay.scan;

/**
 * 一个**整区块**（16 × 世界高度 × 16）的扫描结果。
 * <p>
 * 缓存单位从 16³ section 改成整区块（需求：一次性扫整个区块），因此结果里按 section
 * 竖着排一列：{@link #sections()} 的下标 {@code i} 对应 section Y = {@code minSectionY + i}，
 * 空 section 是 {@link SectionResult#EMPTY}（共享单例，不占额外内存）。
 * <p>
 * 仍然只存紧凑数组（局部索引 + 颜色槽），不存 {@code BlockPos} 对象。
 */
public final class ChunkResult {
    /** 空结果单例（未加载 / 无命中 都返回它）。 */
    public static final ChunkResult EMPTY = new ChunkResult(0, new SectionResult[0], 0);

    private final int minSectionY;
    private final SectionResult[] sections;
    private final int count;

    private ChunkResult(int minSectionY, SectionResult[] sections, int count) {
        this.minSectionY = minSectionY;
        this.sections = sections;
        this.count = count;
    }

    /**
     * @param minSectionY 第一个 section 的 Y（区块坐标）
     * @param sections    按 Y 递增排列的 section 结果（可为空单例）
     */
    public static ChunkResult of(int minSectionY, SectionResult[] sections) {
        if (sections == null || sections.length == 0) {
            return EMPTY;
        }

        int total = 0;

        for (SectionResult section : sections) {
            if (section != null) {
                total += section.count();
            }
        }

        return total == 0 ? EMPTY : new ChunkResult(minSectionY, sections, total);
    }

    /** 第一个 section 的 Y（区块坐标）。 */
    public int minSectionY() {
        return this.minSectionY;
    }

    /** 按 Y 递增排列的 section 结果数组（下标 i ↔ section Y = minSectionY + i）。 */
    public SectionResult[] sections() {
        return this.sections;
    }

    /** 该区块命中方块总数。 */
    public int count() {
        return this.count;
    }

    public boolean isEmpty() {
        return this.count == 0;
    }

    @Override
    public String toString() {
        return "ChunkResult{minSectionY=" + this.minSectionY + ", sections=" + this.sections.length
                + ", count=" + this.count + '}';
    }
}
