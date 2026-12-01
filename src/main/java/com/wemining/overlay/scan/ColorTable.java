package com.wemining.overlay.scan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.config.Configs;

import fi.dy.masa.malilib.config.options.ConfigStringList;
import fi.dy.masa.malilib.util.data.Color4f;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 方块 ID → 颜色槽（slot）的映射表。
 * <p>
 * 需求：「为不同的方块 id 提供不同的颜色选择」。配置是一行一个
 * {@code namespace:path=#RRGGBB}（也接受 {@code #AARRGGBB}，前两位当作 alpha 丢弃，与
 * {@code ConfigColor} 存盘格式一致）。
 * <p>
 * 为什么不在渲染时按 block 查表：
 * <ul>
 *   <li>渲染热路径每帧要处理成千上万个方块，{@code Block → Color4f} 的 Map 查找 + 每次新建
 *       {@link Color4f} 会带来明显的分配压力；</li>
 *   <li>扫描时已经知道 {@code BlockState}，顺手把「颜色槽」写进 {@link SectionResult}
 *       （1 字节/方块），渲染时就是一次数组下标。</li>
 * </ul>
 * 槽 0 固定表示「默认色」（配置里的 fillColor / outlineColor）；自定义 ID 从 1 开始，
 * 上限 {@link #MAX_SLOTS}（受 {@link SectionResult} 的 byte 存储限制）。
 */
public final class ColorTable {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/ColorTable");

    public static final ColorTable INSTANCE = new ColorTable();

    /** 默认色槽。 */
    public static final byte DEFAULT_SLOT = 0;

    /** 最多支持的自定义颜色条数（0 是默认槽，byte 上限 127，留余量）。 */
    public static final int MAX_SLOTS = 120;

    /** 方块 → 槽（扫描期使用）。 */
    private Map<Block, Byte> slots = Map.of();

    /** 槽 → 0xRRGGBB；-1 表示该槽没有自定义色。 */
    private int[] slotRgb = new int[]{-1};

    /** 上次解析时的字符串列表 hashCode。 */
    private int lastListHash = Integer.MIN_VALUE;

    /** 解析失败的条目（界面提示用）。 */
    private String invalidSummary = "";

    // ---- 每帧颜色缓存：只在输入变化时重建，避免逐方块 new Color4f ----
    private Color4f[] fillCache = new Color4f[]{Color4f.WHITE};
    private Color4f[] outlineCache = new Color4f[]{Color4f.WHITE};
    private float cacheAlpha = Float.NaN;
    private int cacheFillRgb = -1;
    private int cacheOutlineRgb = -1;
    private int cacheVersion = -1;
    private int version;

    private ColorTable() {
    }

    /** 扫描期：该方块用哪个颜色槽（没有配置则 {@link #DEFAULT_SLOT}）。 */
    public byte slotFor(Block block) {
        final Byte slot = this.slots.get(block);
        return slot == null ? DEFAULT_SLOT : slot;
    }

    /**
     * 每 tick 同步一次配置：内容变了才重新解析。
     * <p>
     * 解析顺序决定槽号；同一个方块写两次只保留第一次。
     */
    public void ensureUpToDate() {
        final ConfigStringList config = Configs.BLOCK_COLORS;

        if (config == null) {
            return;
        }

        final List<String> strings = config.getStrings();
        final int hash = strings.hashCode();

        if (hash == this.lastListHash) {
            return;
        }

        this.lastListHash = hash;

        final Map<Block, Byte> newSlots = new LinkedHashMap<>();
        final java.util.List<Integer> rgbList = new java.util.ArrayList<>();
        rgbList.add(-1); // 槽 0 = 默认色

        final StringBuilder invalid = new StringBuilder();
        int slot = 1;

        for (String raw : strings) {
            if (raw == null) {
                continue;
            }

            final String line = raw.trim();

            // 空行、// 注释、以及不含 '=' 的 # 开头行视为注释
            // （颜色值本身带 '#'，所以只有不含 '=' 的 '#' 行才是注释）
            if (line.isEmpty() || line.startsWith("//") || (line.startsWith("#") && !line.contains("="))) {
                continue;
            }

            final int eq = line.indexOf('=');

            if (eq <= 0) {
                if (!invalid.isEmpty()) {
                    invalid.append(", ");
                }
                invalid.append(line);
                continue;
            }

            final String idText = line.substring(0, eq).trim();
            final String colorText = line.substring(eq + 1).trim();
            final Identifier id = Identifier.tryParse(idText);

            if (id == null) {
                if (!invalid.isEmpty()) {
                    invalid.append(", ");
                }
                invalid.append(idText);
                continue;
            }

            final var block = BuiltInRegistries.BLOCK.getOptional(id);

            if (block.isEmpty()) {
                if (!invalid.isEmpty()) {
                    invalid.append(", ");
                }
                invalid.append(idText);
                continue;
            }

            final int rgb = parseRgb(colorText);

            if (rgb < 0) {
                if (!invalid.isEmpty()) {
                    invalid.append(", ");
                }
                invalid.append(colorText);
                continue;
            }

            if (newSlots.containsKey(block.get())) {
                continue;
            }

            if (slot > MAX_SLOTS) {
                LOGGER.warn("ensureUpToDate(): more than {} color entries, ignoring the rest", MAX_SLOTS);
                break;
            }

            newSlots.put(block.get(), (byte) slot);
            rgbList.add(rgb);
            slot++;
        }

        final int[] newRgb = new int[rgbList.size()];

        for (int i = 0; i < newRgb.length; i++) {
            newRgb[i] = rgbList.get(i);
        }

        this.slots = newSlots;
        this.slotRgb = newRgb;
        this.version++;
        this.invalidSummary = invalid.toString();

        if (!this.invalidSummary.isEmpty()) {
            LOGGER.warn("ensureUpToDate(): {} invalid color entry/entries: [{}]", newSlots.size(), this.invalidSummary);
        }

        LOGGER.info("ensureUpToDate(): {} custom block color(s) loaded", newSlots.size());
    }

    /** 解析 {@code #RRGGBB} / {@code #AARRGGBB} / {@code RRGGBB} / {@code 0xRRGGBB}；失败返回 -1。 */
    public static int parseRgb(String text) {
        if (text == null) {
            return -1;
        }

        String hex = text.trim();

        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        } else if (hex.startsWith("#")) {
            hex = hex.substring(1);
        }

        if (hex.length() == 8) {
            hex = hex.substring(2); // 丢掉 alpha，与 ConfigColor 的 #AARRGGBB 对齐
        }

        if (hex.length() != 6) {
            return -1;
        }

        try {
            return Integer.parseInt(hex, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 每帧调一次：把「槽 → 绘制用 Color4f」的缓存准备好（内容没变就只做几次整数比较）。
     * <p>
     * 默认槽用配置里的 fillColor/outlineColor；自定义槽用配置的 RGB，填充 alpha 沿用
     * {@code fillAlpha}，边框固定不透明（{@code ConfigColor} 存回来的 a 不可靠）。
     */
    public void beginFrame(Color4f fillBase, Color4f outlineBase, float fillAlpha) {
        final int fillRgb = toRgb(fillBase);
        final int outlineRgb = toRgb(outlineBase);

        if (this.fillCache.length == this.slotRgb.length
                && this.cacheAlpha == fillAlpha
                && this.cacheFillRgb == fillRgb
                && this.cacheOutlineRgb == outlineRgb
                && this.cacheVersion == this.version) {
            return;
        }

        final int n = this.slotRgb.length;
        final Color4f[] fills = new Color4f[n];
        final Color4f[] outlines = new Color4f[n];

        for (int i = 0; i < n; i++) {
            final int rgb = this.slotRgb[i];

            if (i == 0 || rgb < 0) {
                fills[i] = new Color4f(fillBase.r, fillBase.g, fillBase.b, fillAlpha);
                outlines[i] = new Color4f(outlineBase.r, outlineBase.g, outlineBase.b, 1.0f);
            } else {
                final float r = ((rgb >> 16) & 0xFF) / 255.0f;
                final float g = ((rgb >> 8) & 0xFF) / 255.0f;
                final float b = (rgb & 0xFF) / 255.0f;
                fills[i] = new Color4f(r, g, b, fillAlpha);
                outlines[i] = new Color4f(r, g, b, 1.0f);
            }
        }

        this.fillCache = fills;
        this.outlineCache = outlines;
        this.cacheAlpha = fillAlpha;
        this.cacheFillRgb = fillRgb;
        this.cacheOutlineRgb = outlineRgb;
        this.cacheVersion = this.version;
    }

    /** 填充色（{@link #beginFrame} 之后才有效）。 */
    public Color4f fillColor(byte slot) {
        final int i = slot & 0xFF;
        return i < this.fillCache.length ? this.fillCache[i] : this.fillCache[0];
    }

    /** 边框色（{@link #beginFrame} 之后才有效）。 */
    public Color4f outlineColor(byte slot) {
        final int i = slot & 0xFF;
        return i < this.outlineCache.length ? this.outlineCache[i] : this.outlineCache[0];
    }

    /** 已配置的自定义颜色条数。 */
    public int customColorCount() {
        return this.slots.size();
    }

    private static int toRgb(Color4f color) {
        if (color == null) {
            return 0;
        }

        final int r = Math.round(color.r * 255.0f);
        final int g = Math.round(color.g * 255.0f);
        final int b = Math.round(color.b * 255.0f);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }
}
