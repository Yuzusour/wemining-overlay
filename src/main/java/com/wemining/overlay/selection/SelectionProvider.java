package com.wemining.overlay.selection;

import java.util.ArrayList;
import java.util.List;

import com.wemining.overlay.WeMiningOverlay;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.selection.SelectionManager;
import fi.dy.masa.litematica.selection.SelectionMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 读取 litematica 当前选区并归一化成 {@link SelectionSnapshot}（PLAN §4.1 / §8.3 #7）。
 * <p>
 * 软依赖：litematica 缺失时 {@link #isAvailable()} 返回 false，调用方直接跳过（不抛异常）。
 * <p>
 * 以下签名均由 {@code javap} 对 {@code litematica-fabric-26.2-0.28.4.jar} 实测：
 * <ul>
 *   <li>{@code DataManager.getSelectionManager()} → {@code SelectionManager}</li>
 *   <li>{@code SelectionManager#hasNormalSelection()} / {@code #getCurrentSelection()}</li>
 *   <li>{@code AreaSelection#getAllSubRegionBoxes() : List<Box>}</li>
 *   <li>{@code Box#getPos1()} / {@code #getPos2()} : {@code BlockPos}（可能为 null）</li>
 * </ul>
 */
public final class SelectionProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/SelectionProvider");

    /** litematica 的 mod id（fabric.mod.json 里的 {@code id}）。 */
    public static final String LITEMATICA_MOD_ID = "litematica";

    /** -1 = 未探测；0 = 不可用；1 = 可用。缓存一次，避免每 tick 做 Class.forName。 */
    private static int available = -1;

    /** 上一次记录的日志内容，避免每 20 tick 刷屏；只在内容变化时打 info。 */
    private static String lastLoggedSummary = "";

    private SelectionProvider() {
        // 纯静态工具类
    }

    /**
     * litematica 是否可用。双重保护：FabricLoader 的 mod 列表 + 一次类加载探测
     * （类加载探测能挡住"mod 被禁用但类被别的 mod 带进来"之类的边缘情况）。
     */
    public static boolean isAvailable() {
        if (available == -1) {
            boolean loaded = false;

            try {
                loaded = FabricLoader.getInstance().isModLoaded(LITEMATICA_MOD_ID);
            } catch (Throwable ignored) {
                loaded = false;
            }

            if (loaded) {
                try {
                    Class.forName("fi.dy.masa.litematica.data.DataManager");
                    available = 1;
                } catch (Throwable t) {
                    LOGGER.warn("isAvailable(): litematica is loaded but DataManager is not resolvable: {}",
                            t.toString());
                    available = 0;
                }
            } else {
                available = 0;
            }

            if (available == 0) {
                LOGGER.info("isAvailable(): litematica not present, block overlay stays idle");
            }
        }

        return available == 1;
    }

    /**
     * 读一次选区。正常情况下返回 {@link SelectionSnapshot#EMPTY} 而不是 null。
     * <p>
     * 单个角（{@code getPos2() == null}）的子区域直接跳过并计数（PLAN §10 R9），
     * 其余按 min/max 归一化。整个方法包在 try/catch 里：litematica 内部任何异常都只会
     * 让本次读到空选区，绝不冒泡到 tick/render 线程。
     */
    public static SelectionSnapshot read() {
        if (!isAvailable()) {
            return SelectionSnapshot.EMPTY;
        }

        try {
            final SelectionManager manager = DataManager.getSelectionManager();

            if (manager == null) {
                logSummary("selection manager is null");
                return SelectionSnapshot.EMPTY;
            }

            // litematica 的选区有两种模式（litematica_<world>.json 里的 selections.mode）：
            //   NORMAL → getCurrentSelection()，多子区域，hasNormalSelection() 为 true
            //   SIMPLE → getSimpleSelection()，单盒子（AreaSelectionSimple，按世界存储），
            //            此时 hasNormalSelection() 恒为 false —— 早期版本只认 NORMAL，
            //            导致 SIMPLE 模式下永远读不到选区（实机 2026-12-01 复现：mode=SIMPLE）。
            final SelectionMode mode = manager.getSelectionMode();
            final boolean simple = mode == SelectionMode.SIMPLE;
            final AreaSelection selection = simple
                    ? manager.getSimpleSelection()
                    : (manager.hasNormalSelection() ? manager.getCurrentSelection() : null);

            if (selection == null) {
                logSummary("no selection (mode=" + mode + ", selectionId=" + manager.getCurrentSelectionId() + ')');
                return SelectionSnapshot.EMPTY;
            }

            final List<Box> rawBoxes = selection.getAllSubRegionBoxes();

            if (rawBoxes == null || rawBoxes.isEmpty()) {
                logSummary("selection has no sub-region boxes (selectionId=" + manager.getCurrentSelectionId() + ')');
                return SelectionSnapshot.EMPTY;
            }

            final List<SelectionSnapshot.BoxBounds> boxes = new ArrayList<>(rawBoxes.size());
            int skipped = 0;
            int degenerate = 0;

            for (Box box : rawBoxes) {
                if (box == null) {
                    skipped++;
                    continue;
                }

                final BlockPos pos1 = box.getPos1();
                final BlockPos pos2 = box.getPos2();

                if (pos1 == null || pos2 == null) {
                    // 只选了一个角，litematica 侧还没有完整盒子
                    skipped++;
                    continue;
                }

                if (simple && pos1.equals(pos2)) {
                    // SIMPLE 模式下两角相同 = 还没真正框选（litematica 会保留上一次/默认角，可能是别的服务器的残留坐标）
                    degenerate++;
                    continue;
                }

                boxes.add(SelectionSnapshot.BoxBounds.of(pos1.getX(), pos1.getY(), pos1.getZ(),
                        pos2.getX(), pos2.getY(), pos2.getZ()));
            }

            final long signature = computeSignature(boxes);

            if (boxes.isEmpty()) {
                if (degenerate > 0 && skipped == 0) {
                    logSummary("simple selection has identical corners (pos1 == pos2) — 用区域选择工具把两个角都框一遍"
                            + " (pos=(" + rawBoxes.get(0).getPos1().getX() + ", " + rawBoxes.get(0).getPos1().getY()
                            + ", " + rawBoxes.get(0).getPos1().getZ() + "), mode=" + mode + ')');
                } else {
                    logSummary("all " + rawBoxes.size() + " box(es) incomplete or degenerate (skipped="
                            + skipped + ", degenerate=" + degenerate + ", mode=" + mode + ')');
                }
                return SelectionSnapshot.EMPTY;
            }

            final SelectionSnapshot snapshot = new SelectionSnapshot(boxes, signature);
            logSummary("selection id=" + manager.getCurrentSelectionId() + ", mode=" + mode
                    + ", boxes=" + boxes.size() + ", skipped=" + skipped + ", bounds=" + boxes);
            return snapshot;
        } catch (Throwable t) {
            LOGGER.warn("read(): failed to read the litematica selection", t);
            return SelectionSnapshot.EMPTY;
        }
    }

    /** 只在摘要变化时打日志（选区每 20 tick 读一次，内容不变就不刷屏）。 */
    private static void logSummary(String summary) {
        if (!summary.equals(lastLoggedSummary)) {
            lastLoggedSummary = summary;
            LOGGER.info("read(): {}", summary);
        }
    }

    /** FNV-1a 64：box 数 + 每个 box 的 6 个边界值；空列表固定 0。 */
    private static long computeSignature(List<SelectionSnapshot.BoxBounds> boxes) {
        if (boxes.isEmpty()) {
            return 0L;
        }

        long hash = 0xcbf29ce484222325L;
        hash = mix(hash, boxes.size());

        for (SelectionSnapshot.BoxBounds b : boxes) {
            hash = mix(hash, b.minX());
            hash = mix(hash, b.minY());
            hash = mix(hash, b.minZ());
            hash = mix(hash, b.maxX());
            hash = mix(hash, b.maxY());
            hash = mix(hash, b.maxZ());
        }

        return hash;
    }

    private static long mix(long hash, int value) {
        long h = (hash ^ (value & 0xFFFFFFFFL)) * 0x100000001b3L;
        return h == 0L ? 1L : h;
    }
}
