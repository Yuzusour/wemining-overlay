package com.wemining.overlay.render;

/**
 * 可选的调试计数（PLAN §8.5 #15）：给 HUD / 日志展示渲染规模与耗时。
 * <p>
 * 写入点是 {@link OverlayRenderer}（每帧一次），读取方可以跨线程读 int 字段
 * （单个 int/long 的写入是原子的，读到的可能是上一帧的值，这对计数展示完全够用）。
 */
public class RenderStats {
    /** 本帧实际参与绘制的 section 数。 */
    public int visibleSections;
    /** 本帧实际参与绘制的方块数。 */
    public int visibleBlocks;
    /** 缓存中已有的 section 总数。 */
    public int cachedSections;
    /** 本帧渲染耗时（纳秒），用于诊断。 */
    public long lastRenderNanos;
    /** 本帧扫描侧记录的待扫队列长度（诊断"还在补数据"的情况）。 */
    public int pendingSections;
    /** 累计渲染帧数（诊断用：确认 onRenderWorldLast 真的每帧都被调用）。 */
    public long totalFrames;

    /** 每帧开始时清零累计量。 */
    public void resetFrame() {
        this.visibleSections = 0;
        this.visibleBlocks = 0;
        this.lastRenderNanos = 0L;
    }

    /** 一帧结束时整批写入（避免渲染循环里逐个字段写多次）。 */
    public void finishFrame(int visibleSections, int visibleBlocks, int cachedSections,
                            int pendingSections, long renderNanos) {
        this.visibleSections = visibleSections;
        this.visibleBlocks = visibleBlocks;
        this.cachedSections = cachedSections;
        this.pendingSections = pendingSections;
        this.lastRenderNanos = renderNanos;
        this.totalFrames++;
    }

    @Override
    public String toString() {
        return "RenderStats{sections=" + this.visibleSections + ", blocks=" + this.visibleBlocks
                + ", cached=" + this.cachedSections + ", pending=" + this.pendingSections
                + ", frame=" + (this.lastRenderNanos / 1_000_000.0) + "ms, frames=" + this.totalFrames + '}';
    }
}
