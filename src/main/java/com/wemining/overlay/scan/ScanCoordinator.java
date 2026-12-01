package com.wemining.overlay.scan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.alarm.AlarmManager;
import com.wemining.overlay.config.Configs;
import com.wemining.overlay.selection.SelectionProvider;
import com.wemining.overlay.selection.SelectionSnapshot;

import fi.dy.masa.malilib.interfaces.IClientTickHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分帧调度 + 选区变更检测 + 增量轮转。**扫描单位是整区块**（需求：直接一次性扫描一整个区块）。
 * <p>
 * 每 tick 都被 malilib 的 {@code TickHandler} 调用，因此 {@link #onClientTick(Minecraft)}
 * <b>绝不能抛异常</b>，整体包在 try/catch 里。
 * <p>
 * 调度模型（三条队列统一成一条 {@code pending} 双端队列，元素是 chunkKey）：
 * <ol>
 *   <li><b>初次扫描</b>：选区签名变化时按「离玩家距离」排序整批入队，最近的最先扫；</li>
 *   <li><b>增量重扫</b>：每 {@code refreshInterval} tick 从轮转游标处取 {@code chunksPerTick}
 *       个区块重新入队；</li>
 *   <li><b>脏标记</b>：{@link MatchCache#drainDirty()} 里的区块立即重新入队。</li>
 * </ol>
 * 每 tick 最多扫 {@code chunksPerTick} 个**整区块**（默认 2）。单区块内部仍用
 * {@code hasOnlyAir()} + {@code maybeHas(...)} 做调色板级短路，所以"一次扫一整块"并不等于
 * "一次扫 16×384 个方块"。
 */
public class ScanCoordinator implements IClientTickHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/ScanCoordinator");

    /** 选区轮询间隔（tick）。 */
    private static final int SELECTION_POLL_INTERVAL = 20;

    /** 队列长度硬上限，防止异常配置（超大选区）把内存吃光。 */
    private static final int MAX_CHUNKS = 8192;

    /** 单 tick 最多扫多少个区块（硬上限，防极端情况把一帧拖爆）。 */
    private static final int MAX_CHUNKS_PER_TICK = 4096;

    /** 每轮增量轮转重新入队的区块数。 */
    private static final int REQUEUE_BATCH = 16;

    /**
     * 待扫队列长度的全局只读提示：渲染侧通过它展示"还在补数据"。
     */
    private static volatile int pendingHint;

    /** 扫描完成时的日志最小间隔（纳秒）。 */
    private static final long LOG_INTERVAL_NANOS = 5_000_000_000L;

    private final MatchCache cache = MatchCache.INSTANCE;
    private final ChunkScanner scanner = new ChunkScanner();
    private final BlockMatcher matcher = BlockMatcher.INSTANCE;
    private final AlarmManager alarmManager = AlarmManager.INSTANCE;

    /** 待扫描区块（最近的在队首优先处理）。 */
    private final ArrayDeque<Long> pending = new ArrayDeque<>();

    /** 当前选区的全部区块，按离玩家距离排序；供轮转重扫使用。 */
    private final List<Long> rotationKeys = new ArrayList<>();

    private SelectionSnapshot selection = SelectionSnapshot.EMPTY;

    /** 上一次选区签名；{@code Long.MIN_VALUE} 保证登录后第一次一定触发一次重建。 */
    private long lastSelectionSignature = Long.MIN_VALUE;

    /** 上一次打印过的命中数，用于"命中变化才打坐标"的诊断日志。 */
    private int lastLoggedMatchCount = -1;

    private ClientLevel lastLevel;

    private int rotationIndex;
    private int ticksSinceSelectionPoll;
    private int ticksSinceRotation;
    private int scannedThisTick;
    private int scannedTotal;

    private long lastLogNanos;

    /** 首轮扫描标记：选区变化后为 true，队列清空时置回 false。 */
    private boolean firstPass = true;

    /** 首轮开始时间（纳秒），用于统计"整片选区扫完花了多久"。 */
    private long firstPassStartNanos;

    /** 本 tick 扫描耗时（纳秒）。 */
    private long scanNanosThisTick;

    @Override
    public void onClientTick(Minecraft mc) {
        this.scannedThisTick = 0;

        try {
            this.tick(mc);
        } catch (Throwable t) {
            LOGGER.error("onClientTick(): unexpected error, clearing scan state", t);
            this.resetAll();
        }
    }

    private void tick(Minecraft mc) {
        final ClientLevel level = mc == null ? null : mc.level;

        if (level == null) {
            if (this.lastLevel != null || !this.selection.isEmpty()) {
                this.resetAll();
                this.lastLevel = null;
            }

            return;
        }

        // 世界切换兜底（WorldLoadHandler 也会回调 onWorldLoadChange，这里双保险）
        if (level != this.lastLevel) {
            this.lastLevel = level;
            this.resetAll();
            LOGGER.info("onClientTick(): level changed, scan cache cleared");
        }

        // 白名单/waterlogged 黑名单/颜色表每 tick 同步一次（内容不变时零成本）
        this.matcher.ensureUpToDate();
        ColorTable.INSTANCE.ensureUpToDate();

        // 选区轮询：每 SELECTION_POLL_INTERVAL tick 读一次 litematica 选区
        if (this.ticksSinceSelectionPoll++ >= SELECTION_POLL_INTERVAL) {
            this.ticksSinceSelectionPoll = 0;
            final SelectionSnapshot snapshot = SelectionProvider.read();

            if (snapshot.signature() != this.lastSelectionSignature) {
                this.lastSelectionSignature = snapshot.signature();
                this.rebuildQueue(level, snapshot, mc);
            }
        }

        // 警报每 tick 调一次：内部自己节流，并负责在"警报关闭/方块被破坏"时清理路径点
        this.alarmManager.tick(mc);

        if (!Configs.ENABLE_OVERLAY.getBooleanValue()) {
            return;
        }

        // 增量轮转：必须放在"队列是否为空"的判断之前，否则初次扫描结束后队列一空，
        // 轮转就永远不再触发，方块变化永远看不到。
        if (++this.ticksSinceRotation >= Configs.REFRESH_INTERVAL.getIntegerValue()) {
            this.ticksSinceRotation = 0;
            this.requeueRotation();
        }

        final List<Long> dirty = this.cache.drainDirty();

        for (Long key : dirty) {
            this.pending.offerFirst(key);
        }

        this.processQueue(level);
        pendingHint = this.pending.size();
        this.logProgress(level);
        this.logMatchesIfChanged();
    }

    /**
     * 诊断用：命中数变化时打印前 5 个命中坐标（info 级，只在数量变化时打一次）。
     */
    private void logMatchesIfChanged() {
        final int total = this.cache.totalMatches();

        if (total == this.lastLoggedMatchCount) {
            return;
        }

        this.lastLoggedMatchCount = total;

        if (total == 0) {
            LOGGER.debug("matches: 0 block(s) — 选区里没有匹配白名单的方块");
            return;
        }

        final StringBuilder sb = new StringBuilder();
        int shown = 0;

        outer:
        for (long key : this.cache.keyArray()) {
            final ChunkResult chunk = this.cache.get(key);

            if (chunk.isEmpty()) {
                continue;
            }

            final int chunkX = ChunkScanner.unpackChunkX(key) << 4;
            final int chunkZ = ChunkScanner.unpackChunkZ(key) << 4;
            final SectionResult[] sections = chunk.sections();
            final int minSectionY = chunk.minSectionY();

            for (int i = 0; i < sections.length; i++) {
                final SectionResult result = sections[i];

                if (result == null || result.isEmpty()) {
                    continue;
                }

                final int originY = (minSectionY + i) << 4;
                final short[] indices = result.indices();

                for (int n = 0; n < indices.length && shown < 5; n++) {
                    final int index = indices[n];

                    sb.append("\n  (").append(chunkX + SectionResult.localX(index))
                            .append(", ").append(originY + SectionResult.localY(index))
                            .append(", ").append(chunkZ + SectionResult.localZ(index)).append(')');
                    shown++;

                    if (shown >= 5) {
                        break outer;
                    }
                }
            }
        }

        LOGGER.debug("matches: {} block(s), showing first {}:{}", total, shown, sb);
    }

    /**
     * 一次性扫完队列里的全部区块（需求：取消分帧，直接一次扫完整个区域）。
     * <p>
     * 实测单区块成本只有零点几毫秒（含 {@code hasOnlyAir()} + {@code maybeHas()} 短路），
     * 所以 17×17 = 289 个区块在一个 tick 内扫完是可接受的。仍保留 {@link #MAX_CHUNKS_PER_TICK}
     * 作为极端情况下的保险丝（例如有人框了整个世界的选区）。
     * 未加载的区块排到队尾，等它加载好再扫。
     */
    private void processQueue(ClientLevel level) {
        if (this.pending.isEmpty()) {
            return;
        }

        final long start = System.nanoTime();
        final int minY = level.getMinY();
        final int maxY = level.getMaxY();
        int deferred = 0;
        int chunksThisTick = 0;

        while (!this.pending.isEmpty() && chunksThisTick < MAX_CHUNKS_PER_TICK) {
            final Long key = this.pending.poll();

            if (key == null) {
                break;
            }

            final int chunkX = ChunkScanner.unpackChunkX(key);
            final int chunkZ = ChunkScanner.unpackChunkZ(key);

            // load = false 的探测：未加载的区块本次跳过，不重排队
            // （重排队会让 pending 永远清不空 ⇒ 首轮完成日志不触发、每 tick 空转；
            //   这些区块由兜底轮转在后续周期里重新入队，玩家走近后自然会补上）
            if (!this.scanner.isChunkLoaded(level, chunkX, chunkZ)) {
                deferred++;
                continue;
            }

            this.cache.put(key, this.scanner.scan(level, chunkX, chunkZ, minY, maxY, this.matcher));
            this.scannedThisTick++;
            this.scannedTotal++;
            chunksThisTick++;
        }

        this.scanNanosThisTick = System.nanoTime() - start;

        // 首轮跑完 → 记一次总耗时（"整片选区扫完要多久"的实测答案）
        if (this.firstPass && this.pending.isEmpty()) {
            this.firstPass = false;
            final long elapsed = Math.max(0L, System.nanoTime() - this.firstPassStartNanos) / 1_000_000L;

            LOGGER.info("first pass complete: {} chunk(s) cached, {} match(es) in {} ms"
                            + " (last tick: {} chunk(s) scanned in {} ms, {} unloaded chunk(s) deferred)",
                    this.cache.size(), this.cache.totalMatches(), elapsed,
                    chunksThisTick,
                    String.format(java.util.Locale.ROOT, "%.2f", this.scanNanosThisTick / 1_000_000.0),
                    deferred);
        }
    }

    /** 轮转重扫：从游标处取一批区块重新入队。 */
    private void requeueRotation() {
        final int size = this.rotationKeys.size();

        if (size == 0) {
            return;
        }

        final int batch = REQUEUE_BATCH;

        for (int i = 0; i < batch; i++) {
            if (this.rotationIndex >= size) {
                this.rotationIndex = 0;
            }

            this.pending.offerLast(this.rotationKeys.get(this.rotationIndex++));
        }
    }

    /**
     * 选区变化：清缓存 + 重建待扫队列（元素是整区块）。
     * <p>
     * 队列按「区块中心到玩家的水平距离」升序，保证身边先出结果。
     */
    private void rebuildQueue(ClientLevel level, SelectionSnapshot snapshot, Minecraft mc) {
        this.selection = snapshot;
        this.pending.clear();
        this.rotationKeys.clear();
        this.rotationIndex = 0;
        this.ticksSinceRotation = 0;
        this.cache.clear();
        this.scanner.setClipBoxes(snapshot.boxes());
        this.firstPass = true;
        this.firstPassStartNanos = System.nanoTime();

        if (snapshot.isEmpty()) {
            LOGGER.info("rebuildQueue(): selection is empty, nothing to scan");
            return;
        }

        final Set<Long> keys = new LinkedHashSet<>();

        for (SelectionSnapshot.BoxBounds box : snapshot.boxes()) {
            for (int cz = ChunkScanner.blockToChunkCoord(box.minZ());
                 cz <= ChunkScanner.blockToChunkCoord(box.maxZ()); cz++) {
                for (int cx = ChunkScanner.blockToChunkCoord(box.minX());
                     cx <= ChunkScanner.blockToChunkCoord(box.maxX()); cx++) {
                    keys.add(ChunkScanner.chunkKey(cx, cz));

                    if (keys.size() >= MAX_CHUNKS) {
                        LOGGER.warn("rebuildQueue(): chunk count hit the hard limit {}, truncating", MAX_CHUNKS);
                        break;
                    }
                }
            }
        }

        final double px = mc != null && mc.player != null ? mc.player.getX() : 0.0;
        final double pz = mc != null && mc.player != null ? mc.player.getZ() : 0.0;

        final List<Long> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator.comparingDouble(key -> {
            final double dx = (ChunkScanner.unpackChunkX(key) << 4) + 8.0 - px;
            final double dz = (ChunkScanner.unpackChunkZ(key) << 4) + 8.0 - pz;
            return dx * dx + dz * dz;
        }));

        this.rotationKeys.addAll(sorted);
        this.pending.addAll(sorted);

        long nominalVolume = 0L;

        for (SelectionSnapshot.BoxBounds box : snapshot.boxes()) {
            nominalVolume += box.volume();
        }

        LOGGER.info("rebuildQueue(): {} box(es), {} chunk(s) queued ({} block(s) nominal volume)",
                snapshot.boxes().size(), sorted.size(), nominalVolume);
    }

    private void logProgress(ClientLevel level) {
        final long now = System.nanoTime();

        if (now - this.lastLogNanos < LOG_INTERVAL_NANOS) {
            return;
        }

        this.lastLogNanos = now;
        LOGGER.debug("scan progress: {} chunk(s) cached, {} match(es), {} scanned this tick ({} ms), {} pending, level={}",
                this.cache.size(), this.cache.totalMatches(), this.scannedThisTick,
                String.format(java.util.Locale.ROOT, "%.2f", this.scanNanosThisTick / 1_000_000.0),
                this.pending.size(), level.dimension().identifier());
    }

    /** 由世界加载/卸载回调转发而来。 */
    public void onWorldLoadChange() {
        this.resetAll();
        this.lastLevel = null;
        LOGGER.info("onWorldLoadChange(): scan cache and queues cleared");
    }

    private void resetAll() {
        this.pending.clear();
        this.rotationKeys.clear();
        this.rotationIndex = 0;
        this.ticksSinceRotation = 0;
        this.ticksSinceSelectionPoll = 0;
        this.scannedThisTick = 0;
        this.cache.clear();
        this.selection = SelectionSnapshot.EMPTY;
        this.firstPass = true;
        this.firstPassStartNanos = System.nanoTime();
        pendingHint = 0;
    }

    /** 渲染侧读取：还有多少区块没扫完。 */
    public static int pendingHint() {
        return pendingHint;
    }

    /** 已扫描区块总数（日志/调试用）。 */
    public int scannedTotal() {
        return this.scannedTotal;
    }
}
