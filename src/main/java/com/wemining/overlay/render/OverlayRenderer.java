package com.wemining.overlay.render;

import java.util.Locale;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.config.Configs;
import com.wemining.overlay.scan.ChunkResult;
import com.wemining.overlay.scan.ChunkScanner;
import com.wemining.overlay.scan.ColorTable;
import com.wemining.overlay.scan.MatchCache;
import com.wemining.overlay.scan.ScanCoordinator;
import com.wemining.overlay.scan.SectionResult;

import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.MaLiLibPipelines;
import fi.dy.masa.malilib.render.RenderContext;
import fi.dy.masa.malilib.render.RenderUtils;
import fi.dy.masa.malilib.util.data.Color4f;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 世界后渲染：把选区里命中的方块画成半透明立方体 + 边框。
 * <p>
 * 缓存与裁剪单位都是**整区块**（需求：一次性扫一整个区块、渲染距离按区块算）。
 * <p>
 * 已实机验证的实现要点（2026-12-01，MC 26.2 + Sodium 0.9.2 + malilib 0.29.3）：
 * <ul>
 *   <li><b>顶点必须是相机相对坐标</b>：用 {@code RenderUtils} 的 {@code (BlockPos, Vec3 camPos, …)}
 *       重载。只传 {@code BlockPos} 的重载写的是绝对世界坐标，会被整体平移一个相机位置
 *       （实测偏移 73 格），表现是"drawn=N 但屏幕零像素变化"。</li>
 *   <li><b>管线每帧现取</b>：{@code MaLiLibPipelines} 的字段是 non-final static，由 malilib 的
 *       {@code MixinRenderPipelines} 在启动后段写入，静态快照会拿到 null。</li>
 *   <li><b>穿透</b>靠 {@code *_NO_DEPTH_NO_CULL} 管线，不改全局 GL 状态。</li>
 *   <li><b>颜色按方块 ID 取</b>：{@link ColorTable} 提供逐槽缓存，逐方块零分配。</li>
 * </ul>
 */
public final class OverlayRenderer implements IRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/OverlayRenderer");

    private static final String FILL_CONTEXT_NAME = "wemining_overlay_fill";
    private static final String OUTLINE_CONTEXT_NAME = "wemining_overlay_outline";

    /** 单帧单 pass 的方块软上限：防止超大选区把一帧拖成几百毫秒。 */
    private static final int MAX_BLOCKS_PER_PASS = 300_000;

    private final MatchCache cache = MatchCache.INSTANCE;
    private final RenderStats stats = new RenderStats();

    private RenderContext fillContext;
    private RenderContext outlineContext;

    private final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

    /** 每帧通过距离/视锥裁剪的区块（复用数组，避免每帧分配）。 */
    private long[] visibleKeys = new long[64];
    private int visibleCount;

    private boolean firstFrameLogged;
    private boolean renderErrorLogged;
    private boolean capWarningLogged;

    private long lastFrameLogNanos;
    private long lastCullWarnNanos;

    /** 诊断用：上次渲染帧的相机位置（日志里打印）。 */
    private Vec3 lastCamPos = Vec3.ZERO;

    /** 填充管线（必须每帧现取，见类注释）。 */
    private static RenderPipeline fillPipeline() {
        return MaLiLibPipelines.POSITION_COLOR_TRANSLUCENT_NO_DEPTH_NO_CULL;
    }

    /** 边框线用的管线（同上，必须每次现取）。 */
    private static RenderPipeline outlinePipeline() {
        return MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL;
    }

    /**
     * 已核实的 IRenderer 签名（8 个参数，顺序不能错）：
     * {@code (RenderTarget, Matrix4fc, CameraRenderState, Frustum, RenderBuffers,
     * GpuBufferSlice, Vector4f, ProfilerFiller)}。
     */
    @Override
    public void onRenderWorldLast(RenderTarget renderTarget, Matrix4fc pose, CameraRenderState cameraState,
                                  Frustum frustum, RenderBuffers buffers, GpuBufferSlice terrainFog,
                                  Vector4f fogColor, ProfilerFiller profiler) {
        if (!Configs.ENABLE_OVERLAY.getBooleanValue()) {
            return;
        }

        final Minecraft mc = Minecraft.getInstance();

        if (mc == null || mc.level == null) {
            return;
        }

        try {
            this.renderFrame(mc, cameraState, frustum);
        } catch (Throwable t) {
            if (!this.renderErrorLogged) {
                this.renderErrorLogged = true;
                LOGGER.error("onRenderWorldLast(): render pass failed, overlay suspended", t);
            }
        }
    }

    private void renderFrame(Minecraft mc, CameraRenderState cameraState, Frustum frustum) {
        final long startNanos = System.nanoTime();

        final RenderPipeline fillPipeline = fillPipeline();
        final RenderPipeline outlinePipeline = outlinePipeline();

        if (fillPipeline == null || outlinePipeline == null) {
            if (!this.renderErrorLogged) {
                this.renderErrorLogged = true;
                LOGGER.warn("onRenderWorldLast(): MaLiLibPipelines not initialised yet, overlay skipped");
            }

            return;
        }

        this.ensureContexts(fillPipeline, outlinePipeline);

        final Vec3 camPos = cameraState != null && cameraState.pos != null ? cameraState.pos : Vec3.ZERO;
        this.lastCamPos = camPos;

        final int levelMinY = mc.level.getMinY();
        final int levelMaxY = mc.level.getMaxY();
        this.collectVisibleChunks(camPos, frustum, levelMinY, levelMaxY);

        // 诊断：命中数 > 0 但可见区块为 0 → 全被距离/视锥裁掉。
        if (this.visibleCount == 0 && this.cache.totalMatches() > 0
                && System.nanoTime() - this.lastCullWarnNanos > 5_000_000_000L) {
            this.lastCullWarnNanos = System.nanoTime();
            LOGGER.warn("renderFrame(): {} match(es) cached but 0 chunk(s) passed the frustum/distance cull (cam={})",
                    this.cache.totalMatches(), camPos);
        }

        final Color4f fillBase = Configs.FILL_COLOR.getColor();
        final Color4f outlineBase = Configs.OUTLINE_COLOR.getColor();
        final float alpha = (float) Configs.FILL_ALPHA.getDoubleValue();
        final double expand = Configs.EXPAND.getDoubleValue();
        final float lineWidth = (float) Configs.LINE_WIDTH.getDoubleValue();

        // 逐方块颜色：每帧准备一次缓存，之后就是数组下标
        final ColorTable colors = ColorTable.INSTANCE;
        colors.ensureUpToDate();
        colors.beginFrame(fillBase, outlineBase, alpha);

        final int blocks = this.drawFill(fillPipeline, expand, camPos);
        this.drawOutlines(outlinePipeline, expand, lineWidth, camPos);

        final long elapsed = System.nanoTime() - startNanos;
        this.stats.finishFrame(this.visibleCount, blocks, this.cache.size(),
                ScanCoordinator.pendingHint(), elapsed);

        if (!this.firstFrameLogged) {
            this.firstFrameLogged = true;
            LOGGER.info("onRenderWorldLast(): first overlay frame rendered ({} chunk(s), {} block(s))",
                    this.visibleCount, blocks);
        }

        this.maybeLogFrame(elapsed, blocks);
    }

    /** 每 2 秒最多一条渲染规模日志（debug 级）。 */
    private void maybeLogFrame(long elapsedNanos, int blocks) {
        final long now = System.nanoTime();

        if (now - this.lastFrameLogNanos < 2_000_000_000L) {
            return;
        }

        this.lastFrameLogNanos = now;

        final Minecraft mc = Minecraft.getInstance();
        final String rot = mc != null && mc.player != null
                ? String.format(Locale.ROOT, "yaw=%.1f pitch=%.1f", mc.player.getYRot(), mc.player.getXRot())
                : "yaw=?";

        LOGGER.debug("frame: visible={} chunk(s), drawn={} block(s), cached={}, cam=({}, {}, {}), {}, {} ms",
                this.visibleCount, blocks, this.cache.size(),
                String.format(Locale.ROOT, "%.1f", this.lastCamPos.x),
                String.format(Locale.ROOT, "%.1f", this.lastCamPos.y),
                String.format(Locale.ROOT, "%.1f", this.lastCamPos.z),
                rot,
                String.format(Locale.ROOT, "%.2f", elapsedNanos / 1_000_000.0));
    }

    /** 创建（一次）两个复用的 {@link RenderContext}（字段复用，避免每帧 new）。 */
    private void ensureContexts(RenderPipeline fillPipeline, RenderPipeline outlinePipeline) {
        if (this.fillContext == null) {
            this.fillContext = new RenderContext(() -> FILL_CONTEXT_NAME, fillPipeline, 0);
        }

        if (this.outlineContext == null) {
            this.outlineContext = new RenderContext(() -> OUTLINE_CONTEXT_NAME, outlinePipeline, 0);
        }
    }

    /**
     * 区块级裁剪：<b>按区块</b>的水平距离（渲染距离配置单位是区块）+ 整列 AABB 的视锥判定。
     * <p>
     * 裁剪粒度就是区块（16 格），对 12~64 区块的渲染距离来说足够精确，且比逐 section 判定便宜。
     */
    private void collectVisibleChunks(Vec3 camPos, Frustum frustum, int levelMinY, int levelMaxY) {
        this.visibleCount = 0;

        if (this.cache.size() == 0) {
            return;
        }

        final int distanceChunks = Math.max(1, Configs.RENDER_DISTANCE_CHUNKS.getIntegerValue());
        final double maxDistance = distanceChunks * 16.0;
        final double maxDistSq = maxDistance * maxDistance;

        for (long key : this.cache.keyArray()) {
            final int chunkX = ChunkScanner.unpackChunkX(key);
            final int chunkZ = ChunkScanner.unpackChunkZ(key);

            final double dx = (chunkX << 4) + 8.0 - camPos.x;
            final double dz = (chunkZ << 4) + 8.0 - camPos.z;

            if (dx * dx + dz * dz > maxDistSq) {
                continue;
            }

            if (frustum != null) {
                final double minX = chunkX << 4;
                final double minZ = chunkZ << 4;
                final AABB box = new AABB(minX, levelMinY, minZ, minX + 16.0, levelMaxY, minZ + 16.0);

                if (!frustum.isVisible(box)) {
                    continue;
                }
            }

            if (this.visibleCount == this.visibleKeys.length) {
                this.visibleKeys = java.util.Arrays.copyOf(this.visibleKeys, this.visibleKeys.length << 1);
            }

            this.visibleKeys[this.visibleCount++] = key;
        }
    }

    /**
     * Pass A：半透明填充。
     *
     * @return 本帧实际写进缓冲的方块数
     */
    private int drawFill(RenderPipeline pipeline, double expand, Vec3 cam) {
        if (this.visibleCount == 0) {
            return 0;
        }

        final BufferBuilder builder;

        try {
            builder = this.fillContext.start(() -> FILL_CONTEXT_NAME, pipeline, 0);
        } catch (RuntimeException e) {
            throw new IllegalStateException("failed to start the fill render context", e);
        }

        final ColorTable colors = ColorTable.INSTANCE;
        int blocks = 0;

        outer:
        for (int i = 0; i < this.visibleCount; i++) {
            final long key = this.visibleKeys[i];
            final ChunkResult chunk = this.cache.get(key);

            if (chunk.isEmpty()) {
                continue;
            }

            final int chunkX = ChunkScanner.unpackChunkX(key) << 4;
            final int chunkZ = ChunkScanner.unpackChunkZ(key) << 4;
            final SectionResult[] sections = chunk.sections();
            final int minSectionY = chunk.minSectionY();

            for (int s = 0; s < sections.length; s++) {
                final SectionResult result = sections[s];

                if (result == null || result.isEmpty()) {
                    continue;
                }

                final int originY = (minSectionY + s) << 4;
                final short[] indices = result.indices();
                final byte[] slots = result.colorSlots();
                final byte[] masks = result.faceMask();

                for (int n = 0; n < indices.length; n++) {
                    final int index = indices[n];
                    this.mutablePos.set(chunkX + SectionResult.localX(index),
                            originY + SectionResult.localY(index),
                            chunkZ + SectionResult.localZ(index));

                    final Color4f color = colors.fillColor(slots == null ? ColorTable.DEFAULT_SLOT : slots[n]);

                    if (masks != null) {
                        // 只画暴露面（最多省 5/6 的顶点）；坐标同样是相机相对
                        drawFaceQuads(builder, this.mutablePos, cam, color, (float) expand,
                                masks[n] & SectionResult.ALL_FACES);
                    } else {
                        // 相机相对坐标（Vec3 重载会减去 cam）——BlockPos 重载是绝对坐标，会整体偏移
                        RenderUtils.drawBlockBoundingBoxSidesBatchedQuads(this.mutablePos, cam, color, expand, builder);
                    }

                    blocks++;

                    if (blocks >= MAX_BLOCKS_PER_PASS) {
                        this.warnBlockCap(blocks);
                        break outer;
                    }
                }
            }
        }

        this.finishPass(this.fillContext, builder, FILL_CONTEXT_NAME, false);
        return blocks;
    }

    /**
     * 逐面绘制（mask bit 0..5 = -X,+X,-Y,+Y,-Z,+Z）。
     * <p>
     * 顶点写法与 malilib 的 batched 助手一致（{@code addVertex(x,y,z).setColor(r,g,b,a)}），
     * 区别只有两点：坐标要自己减去相机位置（相机相对），以及只写需要的面。
     * 管线是 NO_CULL，所以绕序无所谓。
     */
    private static void drawFaceQuads(BufferBuilder builder, BlockPos.MutableBlockPos pos, Vec3 cam,
                                      Color4f color, float expand, int mask) {
        if (mask == 0 || mask == SectionResult.ALL_FACES) {
            // 全暴露时走 malilib 的批量助手（更快，且已被实机验证）
            RenderUtils.drawBlockBoundingBoxSidesBatchedQuads(pos, cam, color, expand, builder);
            return;
        }

        final float x1 = (float) (pos.getX() - cam.x) - expand;
        final float y1 = (float) (pos.getY() - cam.y) - expand;
        final float z1 = (float) (pos.getZ() - cam.z) - expand;
        final float x2 = x1 + 1.0f + expand + expand;
        final float y2 = y1 + 1.0f + expand + expand;
        final float z2 = z1 + 1.0f + expand + expand;

        if ((mask & 1) != 0) {          // -X
            quad(builder, color, x1, y1, z1, x1, y1, z2, x1, y2, z2, x1, y2, z1);
        }
        if ((mask & 2) != 0) {          // +X
            quad(builder, color, x2, y1, z2, x2, y1, z1, x2, y2, z1, x2, y2, z2);
        }
        if ((mask & 4) != 0) {          // -Y
            quad(builder, color, x1, y1, z1, x2, y1, z1, x2, y1, z2, x1, y1, z2);
        }
        if ((mask & 8) != 0) {          // +Y
            quad(builder, color, x1, y2, z2, x2, y2, z2, x2, y2, z1, x1, y2, z1);
        }
        if ((mask & 16) != 0) {         // -Z
            quad(builder, color, x2, y1, z1, x1, y1, z1, x1, y2, z1, x2, y2, z1);
        }
        if ((mask & 32) != 0) {         // +Z
            quad(builder, color, x1, y1, z2, x2, y1, z2, x2, y2, z2, x1, y2, z2);
        }
    }

    private static void quad(BufferBuilder builder, Color4f color,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz) {
        builder.addVertex(ax, ay, az).setColor(color.r, color.g, color.b, color.a);
        builder.addVertex(bx, by, bz).setColor(color.r, color.g, color.b, color.a);
        builder.addVertex(cx, cy, cz).setColor(color.r, color.g, color.b, color.a);
        builder.addVertex(dx, dy, dz).setColor(color.r, color.g, color.b, color.a);
    }

    /** 达到单帧软上限时打一次告警。 */
    private void warnBlockCap(int blocks) {
        if (!this.capWarningLogged) {
            this.capWarningLogged = true;
            LOGGER.warn("drawFill(): per-frame block cap ({}) reached at {} block(s); "
                            + "lower 'renderDistanceChunks' or shrink the litematica selection",
                    MAX_BLOCKS_PER_PASS, blocks);
        }
    }

    /** Pass B：方块边框线。 */
    private void drawOutlines(RenderPipeline pipeline, double expand, float lineWidth, Vec3 cam) {
        if (this.visibleCount == 0) {
            return;
        }

        final BufferBuilder builder;

        try {
            builder = this.outlineContext.start(() -> OUTLINE_CONTEXT_NAME, pipeline, 0);
        } catch (RuntimeException e) {
            throw new IllegalStateException("failed to start the outline render context", e);
        }

        final ColorTable colors = ColorTable.INSTANCE;
        int blocks = 0;

        outer:
        for (int i = 0; i < this.visibleCount; i++) {
            final long key = this.visibleKeys[i];
            final ChunkResult chunk = this.cache.get(key);

            if (chunk.isEmpty()) {
                continue;
            }

            final int chunkX = ChunkScanner.unpackChunkX(key) << 4;
            final int chunkZ = ChunkScanner.unpackChunkZ(key) << 4;
            final SectionResult[] sections = chunk.sections();
            final int minSectionY = chunk.minSectionY();

            for (int s = 0; s < sections.length; s++) {
                final SectionResult result = sections[s];

                if (result == null || result.isEmpty()) {
                    continue;
                }

                final int originY = (minSectionY + s) << 4;
                final short[] indices = result.indices();
                final byte[] slots = result.colorSlots();

                for (int n = 0; n < indices.length; n++) {
                    final int index = indices[n];
                    this.mutablePos.set(chunkX + SectionResult.localX(index),
                            originY + SectionResult.localY(index),
                            chunkZ + SectionResult.localZ(index));

                    final Color4f color = colors.outlineColor(slots == null ? ColorTable.DEFAULT_SLOT : slots[n]);

                    RenderUtils.drawBlockBoundingBoxOutlinesBatchedLines(
                            this.mutablePos, cam, color, expand, lineWidth, builder);
                    blocks++;

                    if (blocks >= MAX_BLOCKS_PER_PASS) {
                        this.warnBlockCap(blocks);
                        break outer;
                    }
                }
            }
        }

        this.finishPass(this.outlineContext, builder, OUTLINE_CONTEXT_NAME, true);
    }

    /**
     * 统一的 pass 收尾：{@code build() → draw(mesh, false, applyOffset) → mesh.close() → reset()}。
     * 第二个 bool 是"是否施加 {@code ctx.offset()}"（反编译 {@code RenderContext#drawInternal} 确认），
     * 取值与 litematica 实测一致：线框 pass true、填充 pass false。
     */
    private void finishPass(RenderContext context, BufferBuilder builder, String name, boolean applyOffset) {
        try {
            final MeshData mesh = builder.build();

            if (mesh != null) {
                try {
                    context.draw(mesh, false, applyOffset);
                } finally {
                    mesh.close();
                }
            }
        } catch (RuntimeException e) {
            if (!this.renderErrorLogged) {
                this.renderErrorLogged = true;
                LOGGER.error("finishPass(): draw failed for pass '{}'", name, e);
            }
        } finally {
            context.reset();
        }
    }
}
