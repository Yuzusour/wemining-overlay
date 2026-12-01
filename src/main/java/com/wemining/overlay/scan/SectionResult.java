package com.wemining.overlay.scan;

import java.util.Arrays;

/**
 * 一个 16x16x16 section 的命中结果，用紧凑数组存放（PLAN §4.4 / §8.4 #11）。
 * <p>
 * 只存「局部索引」{@code 0..4095}（{@code x | y<<4 | z<<8}）与「颜色槽」{@code byte}，
 * 不存 {@code BlockPos} 对象：4M 个方块的场景下这是避免 GC 压力的关键。
 * <p>
 * 颜色槽由扫描期按 {@link ColorTable} 写入（见 README「不同的方块 id 用不同颜色」），
 * 渲染时直接拿去查表，逐方块零分配。
 */
public final class SectionResult {
    /** 6 个面全画（{@code faceMask} 的「不裁剪」语义）。 */
    public static final int ALL_FACES = 0x3F;

    /** mask 的第 6 位：该方块命中警报黑名单（bit 0..5 是暴露面）。 */
    public static final int ALARM_BIT = 0x40;

    /** 空结果单例（未命中 / 未扫描 / 未加载 都返回它）。 */
    public static final SectionResult EMPTY = new SectionResult(new short[0], null, null);

    private final short[] indices;
    private final byte[] colorSlots;
    private final byte[] faceMask;

    public SectionResult(short[] indices, byte[] colorSlots, byte[] faceMask) {
        this.indices = indices == null ? new short[0] : indices;
        this.colorSlots = colorSlots;
        this.faceMask = faceMask;
    }

    /** 命中方块的局部索引数组，长度即 {@link #count()}。 */
    public short[] indices() {
        return this.indices;
    }

    /**
     * 与 {@link #indices()} 下标一一对应的颜色槽；{@code null} 表示全部用默认色。
     */
    public byte[] colorSlots() {
        return this.colorSlots;
    }

    /**
     * 每方块 1 字节的掩码：bit 0..5 = 要画的暴露面（-X,+X,-Y,+Y,-Z,+Z），
     * bit 6 = 命中警报黑名单（见 {@link #ALARM_BIT}）。{@code null} 表示不裁剪、也不报警。
     * 与 {@link #indices()} 下标一一对应。
     */
    public byte[] faceMask() {
        return this.faceMask;
    }

    public int count() {
        return this.indices.length;
    }

    public boolean isEmpty() {
        return this.indices.length == 0;
    }

    /** 截断到前 {@code count} 项并冻结成结果（避免把超长的临时数组留在缓存里）。 */
    public static SectionResult of(short[] buffer, int count, byte[] slotBuffer, byte[] maskBuffer) {
        if (count <= 0) {
            return EMPTY;
        }

        final short[] indices = (count == buffer.length) ? buffer : Arrays.copyOf(buffer, count);
        final byte[] slots = slotBuffer == null
                ? null
                : ((count == slotBuffer.length) ? slotBuffer : Arrays.copyOf(slotBuffer, count));
        final byte[] mask = maskBuffer == null
                ? null
                : ((count == maskBuffer.length) ? maskBuffer : Arrays.copyOf(maskBuffer, count));
        return new SectionResult(indices, slots, mask);
    }

    /** 把局部索引还原成局部坐标（各 0..15）。 */
    public static int localX(int index) {
        return index & 15;
    }

    public static int localY(int index) {
        return (index >> 4) & 15;
    }

    public static int localZ(int index) {
        return (index >> 8) & 15;
    }

    /** 局部坐标 → 局部索引（与 {@link #localX}/{@link #localY}/{@link #localZ} 互逆）。 */
    public static int toIndex(int x, int y, int z) {
        return (x & 15) | ((y & 15) << 4) | ((z & 15) << 8);
    }

    @Override
    public String toString() {
        return "SectionResult{count=" + this.indices.length + ", colorSlots=" + (this.colorSlots != null)
                + ", faceMask=" + (this.faceMask != null) + '}';
    }
}
