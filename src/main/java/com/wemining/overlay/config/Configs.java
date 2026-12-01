package com.wemining.overlay.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.wemining.overlay.WeMiningOverlay;

import fi.dy.masa.malilib.config.ConfigUtils;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.IConfigHandler;
import fi.dy.masa.malilib.config.IHotkeyTogglable;
import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigBooleanHotkeyed;
import fi.dy.masa.malilib.config.options.ConfigColor;
import fi.dy.masa.malilib.config.options.ConfigDouble;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import fi.dy.masa.malilib.config.options.ConfigStringList;
import fi.dy.masa.malilib.util.FileUtils;
import fi.dy.masa.malilib.util.data.json.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 全部配置项（PLAN §6.1）+ 配置文件读写（PLAN §8.2 #4）。
 * <p>
 * 构造器统一使用 {@code (name, defaultValue, comment)} 三参形态（第 4/5 个 String 参数含义
 * 见 PLAN TODO-verify #7，阶段 1 不用）；带范围的项使用已核实的
 * {@code (name, default, min, max, comment)} 形态。
 * <p>
 * 落盘格式与 litematica 完全同构（{@code javap -c} 反编译 litematica
 * {@code Configs.loadFromFile/saveToFile} 后照抄）：
 * {@code config/wemining-overlay.json} 里按 {@code Generic / Visuals / Performance / Hotkeys}
 * 四个 JsonObject 分组，读写走 {@code ConfigUtils.readConfigBase / writeConfigBase}。
 */
public class Configs implements IConfigHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/Configs");

    /** 配置文件名（位于 malilib 的 config 目录下）。 */
    public static final String CONFIG_FILE_NAME = WeMiningOverlay.MOD_ID + ".json";

    /** 分组名：与 {@link ConfigGui} 的页签一一对应，改这里要同步改 {@link ConfigGui}。 */
    public static final String GENERIC_KEY = "Generic";
    public static final String VISUALS_KEY = "Visuals";
    public static final String PERFORMANCE_KEY = "Performance";
    public static final String HOTKEYS_KEY = "Hotkeys";

    /**
     * 语言键前缀（{@code wemining-overlay.config.<tab>}）。分组的 <b>json</b> 键名与 <b>lang</b>
     * 前缀共用 {@code GENERIC_KEY/...} 这一处来源，避免两处各写一遍导致错位（PLAN R11 的做法延伸）。
     */
    public static final String LANG_PREFIX = WeMiningOverlay.MOD_ID + ".config";
    public static final String GENERIC_LANG = LANG_PREFIX + '.' + GENERIC_KEY.toLowerCase(Locale.ROOT);
    public static final String VISUALS_LANG = LANG_PREFIX + '.' + VISUALS_KEY.toLowerCase(Locale.ROOT);
    public static final String PERFORMANCE_LANG = LANG_PREFIX + '.' + PERFORMANCE_KEY.toLowerCase(Locale.ROOT);
    public static final String HOTKEYS_LANG = LANG_PREFIX + '.' + HOTKEYS_KEY.toLowerCase(Locale.ROOT);

    // ------------------------------------------------------------ 默认白名单数据
    /**
     * 默认白名单 = 爆炸抗性 (15, 1200] 的方块 + 两种钻石原矿（水按需求移除）。
     * <p>
     * 数据来源：中文 Minecraft Wiki「爆炸/爆炸抗性」表（该表按抗性降序排列，从 3,600,000
     * 一直到 6，因此 (15, 1200] 区间是完整的，没有遗漏项）：
     * 1200 —— 黑曜石/哭泣的黑曜石/远古残骸/附魔台/铁砧三态/沉重核心/下界合金块/重生锚/强化深板岩；
     * 600 —— 末影箱；50 —— 宝库/不祥宝库/试炼刷怪笼/不祥试炼刷怪笼。
     * （抗性 100 的水与熔岩均按需求排除。）
     */
    private static final ImmutableList<String> DEFAULT_BLOCK_LIST = ImmutableList.of(
            // 前四位按要求固定顺序
            "minecraft:diamond_ore",
            "minecraft:deepslate_diamond_ore",
            "minecraft:obsidian",
            "minecraft:ancient_debris",
            // 其余：爆炸抗性 (15, 1200] 的方块（水与熔岩已排除）
            "minecraft:crying_obsidian",
            "minecraft:enchanting_table",
            "minecraft:anvil",
            "minecraft:chipped_anvil",
            "minecraft:damaged_anvil",
            "minecraft:heavy_core",
            "minecraft:netherite_block",
            "minecraft:respawn_anchor",
            "minecraft:reinforced_deepslate",
            "minecraft:ender_chest",
            "minecraft:vault",
            "minecraft:ominous_vault",
            "minecraft:trial_spawner",
            "minecraft:ominous_trial_spawner",
            // 爆炸抗性 3,600,000（本不在区间内，按需求额外加入）
            "minecraft:end_portal_frame");

    /**
     * 警报黑名单默认值：默认白名单里**除两种钻石原矿之外**的全部方块
     * （含水方块的警报由 {@link #ALARM_INCLUDE_WATERLOGGED} 单独控制）。
     */
    private static final ImmutableList<String> DEFAULT_ALARM_LIST = buildDefaultAlarmList();

    private static ImmutableList<String> buildDefaultAlarmList() {
        final ImmutableList.Builder<String> builder = ImmutableList.builder();

        for (String id : DEFAULT_BLOCK_LIST) {
            if (!id.endsWith("diamond_ore")) {
                builder.add(id);
            }
        }

        return builder.build();
    }

    // -------------------------------------------------- 总开关（布尔开关 + 热键合并）
    /** 参考 tweaker / tweakeroo 的功能开关：布尔值与热键合并成一项，默认关闭。 */
    public static final ConfigBooleanHotkeyed ENABLE_OVERLAY =
            new ConfigBooleanHotkeyed("enableOverlay", false, "", "Master switch for the block overlay")
                    .apply(GENERIC_LANG);

    // ---------------------------------------------------------------- generic
    public static final ConfigStringList BLOCK_LIST =
            new ConfigStringList("blockList", DEFAULT_BLOCK_LIST, "Block IDs to highlight, one per line")
                    .apply(GENERIC_LANG);
    public static final ConfigBoolean ENABLE_WATERLOGGED =
            new ConfigBoolean("enableWaterlogged", true, "Also match blocks with the waterlogged property set")
                    .apply(GENERIC_LANG);
    public static final ConfigStringList WATERLOGGED_SKIP =
            new ConfigStringList("waterloggedSkip", ImmutableList.of("minecraft:glow_lichen"),
                    "Blocks ignored by the waterlogged rule")
                    .apply(GENERIC_LANG);
    /** 警报开关（布尔 + 热键合并，默认关闭）。 */
    public static final ConfigBooleanHotkeyed ENABLE_ALARM =
            new ConfigBooleanHotkeyed("enableAlarm", false, "", "Play a sound and send a chat alert on blacklisted blocks")
                    .apply(GENERIC_LANG);
    /** 触发警报的方块 ID（默认 = 白名单去掉两种钻石原矿）。 */
    public static final ConfigStringList ALARM_BLOCK_LIST =
            new ConfigStringList("alarmBlockList", DEFAULT_ALARM_LIST,
                    "Block IDs that trigger the alarm, one per line")
                    .apply(GENERIC_LANG);
    /** 含水方块是否也触发警报（会跳过「含水里忽略的方块」里的 ID）。 */
    public static final ConfigBoolean ALARM_INCLUDE_WATERLOGGED =
            new ConfigBoolean("alarmIncludeWaterlogged", true,
                    "Also alert for waterlogged blocks (waterlogged skip list is respected)")
                    .apply(GENERIC_LANG);
    /** 警报检查间隔（秒），ConfigInteger 在界面上自带滑块。 */
    public static final ConfigInteger ALARM_INTERVAL =
            new ConfigInteger("alarmIntervalSeconds", 30, 5, 600, "Alarm check interval, in seconds")
                    .apply(GENERIC_LANG);

    /** 警报时是否在 Xaero 小地图上标一个临时路径点（软依赖，找不到 Xaero 就跳过）。 */
    public static final ConfigBoolean ALARM_XAERO_WAYPOINT =
            new ConfigBoolean("alarmXaeroWaypoint", true,
                    "Add an alarm waypoint in Xaero (map marker + XaeroPlus beam)")
                    .apply(GENERIC_LANG);

    public static final ConfigBoolean EXPOSED_ONLY =
            new ConfigBoolean("exposedOnly", true,
                    "Only scan blocks that have at least one face exposed to air or water")
                    .apply(GENERIC_LANG);

    // ---------------------------------------------------------------- visuals
    public static final ConfigStringList BLOCK_COLORS =
            new ConfigStringList("blockColors",
                    ImmutableList.of(
                            "minecraft:diamond_ore=#39C5BB",
                            "minecraft:deepslate_diamond_ore=#39C5BB",
                            "minecraft:obsidian=#FF0000",
                            "minecraft:ancient_debris=#FF69B4"),
                    "Per-block-ID colors, one per line: minecraft:block_id=#RRGGBB")
                    .apply(VISUALS_LANG);
    public static final ConfigColor FILL_COLOR =
            new ConfigColor("fillColor", "#FFFF00", "Side/fill color of highlighted blocks")
                    .apply(VISUALS_LANG);
    public static final ConfigColor OUTLINE_COLOR =
            new ConfigColor("outlineColor", "#FFFF00", "Outline color of highlighted blocks")
                    .apply(VISUALS_LANG);
    public static final ConfigDouble FILL_ALPHA =
            new ConfigDouble("fillAlpha", 0.25, 0.0, 1.0, "Fill opacity, 0.0 - 1.0")
                    .apply(VISUALS_LANG);
    public static final ConfigDouble EXPAND =
            new ConfigDouble("expand", 0.002, 0.0, 0.05, "Block box expansion to avoid z-fighting")
                    .apply(VISUALS_LANG);
    public static final ConfigDouble LINE_WIDTH =
            new ConfigDouble("lineWidth", 1.0, 0.5, 8.0, "Outline line width")
                    .apply(VISUALS_LANG);
    public static final ConfigInteger RENDER_DISTANCE_CHUNKS =
            new ConfigInteger("renderDistanceChunks", 12, 2, 64, "Render distance culling, in chunks")
                    .apply(VISUALS_LANG);

    // ------------------------------------------------------------ performance
    public static final ConfigInteger REFRESH_INTERVAL =
            new ConfigInteger("refreshInterval", 20, 5, 600, "Full rescan interval, in ticks")
                    .apply(PERFORMANCE_LANG);

    // ---------------------------------------------------------------- hotkeys
    public static final ConfigHotkey OPEN_CONFIG_GUI =
            new ConfigHotkey("openConfigGui", "M,W", "Open the wemining-overlay config screen")
                    .apply(HOTKEYS_LANG);

    /** 页签分组（配置界面已取消分页，这里只用于 allOptions() 的排序）。 */
    public static final ImmutableList<IConfigBase> GENERIC_OPTIONS =
            ImmutableList.of(BLOCK_LIST, ENABLE_WATERLOGGED, WATERLOGGED_SKIP,
                    ENABLE_ALARM, ALARM_BLOCK_LIST, ALARM_INCLUDE_WATERLOGGED, ALARM_INTERVAL,
                    ALARM_XAERO_WAYPOINT, EXPOSED_ONLY);
    public static final ImmutableList<IConfigBase> VISUAL_OPTIONS =
            ImmutableList.of(BLOCK_COLORS, FILL_COLOR, OUTLINE_COLOR, FILL_ALPHA, EXPAND, LINE_WIDTH,
                    RENDER_DISTANCE_CHUNKS);
    public static final ImmutableList<IConfigBase> PERFORMANCE_OPTIONS = ImmutableList.of(REFRESH_INTERVAL);
    public static final ImmutableList<ConfigHotkey> HOTKEY_OPTIONS = ImmutableList.of(OPEN_CONFIG_GUI);

    /** 布尔 + 热键合并的开关（持久化用 read/writeHotkeyToggleOptions）。 */
    public static final ImmutableList<IHotkeyTogglable> TOGGLE_OPTIONS =
            ImmutableList.of(ENABLE_OVERLAY, ENABLE_ALARM);

    /**
     * 单页配置列表（取消分页）。顺序：打开配置界面 → 叠加层开关 → 白名单 → 视觉 → 性能。
     */
    public static ImmutableList<IConfigBase> allOptions() {
        return ImmutableList.<IConfigBase>builder()
                .add(OPEN_CONFIG_GUI)
                .add(ENABLE_OVERLAY)
                .addAll(GENERIC_OPTIONS)
                .addAll(VISUAL_OPTIONS)
                .addAll(PERFORMANCE_OPTIONS)
                .build();
    }

    /** 配置文件绝对路径（config/wemining-overlay.json）。 */
    public static Path configFilePath() {
        return FileUtils.getConfigDirectory().resolve(CONFIG_FILE_NAME);
    }

    /** 从磁盘加载配置；文件不存在时静默保留默认值（与 litematica 一致）。 */
    public static void loadFromFile() {
        try {
            final Path file = configFilePath();

            if (Files.exists(file) && Files.isReadable(file)) {
                final JsonElement root = JsonUtils.parseJsonFile(file);

                if (root != null && root.isJsonObject()) {
                    final JsonObject obj = root.getAsJsonObject();
                    // 布尔+热键合并项与普通配置一样走 readConfigBase（litematica 同款）：
                    // ConfigBooleanHotkeyed 的 JSON 自带 {enabled, hotkey}，自己就能往返。
                    ConfigUtils.readConfigBase(obj, GENERIC_KEY, TOGGLE_OPTIONS);
                    ConfigUtils.readConfigBase(obj, GENERIC_KEY, GENERIC_OPTIONS);
                    ConfigUtils.readConfigBase(obj, VISUALS_KEY, VISUAL_OPTIONS);
                    ConfigUtils.readConfigBase(obj, PERFORMANCE_KEY, PERFORMANCE_OPTIONS);
                    ConfigUtils.readHotkeys(obj, HOTKEYS_KEY, HOTKEY_OPTIONS);
                    LOGGER.info("loadFromFile(): loaded config file '{}'", file.toAbsolutePath());
                } else {
                    LOGGER.error("loadFromFile(): failed to parse config file '{}'", file.toAbsolutePath());
                }
            } else {
                LOGGER.info("loadFromFile(): config file '{}' does not exist yet, using defaults",
                        file.toAbsolutePath());
            }
        } catch (Exception e) {
            LOGGER.error("loadFromFile(): exception while loading config", e);
        }
    }

    /** 写回磁盘（配置界面改值 / 热键改绑后由 {@link ConfigGui#onSettingsChanged()} 调用）。 */
    public static void saveToFile() {
        try {
            final Path dir = FileUtils.getConfigDirectory();

            if (!Files.exists(dir)) {
                FileUtils.createDirectoriesIfMissing(dir);
            }

            if (!Files.isDirectory(dir)) {
                LOGGER.error("saveToFile(): config directory '{}' does not exist", dir.toAbsolutePath());
                return;
            }

            final JsonObject root = new JsonObject();
            ConfigUtils.writeConfigBase(root, GENERIC_KEY, TOGGLE_OPTIONS);
            ConfigUtils.writeConfigBase(root, GENERIC_KEY, GENERIC_OPTIONS);
            ConfigUtils.writeConfigBase(root, VISUALS_KEY, VISUAL_OPTIONS);
            ConfigUtils.writeConfigBase(root, PERFORMANCE_KEY, PERFORMANCE_OPTIONS);
            ConfigUtils.writeHotkeys(root, HOTKEYS_KEY, HOTKEY_OPTIONS);

            final Path file = dir.resolve(CONFIG_FILE_NAME);

            if (JsonUtils.writeJsonToFile(root, file)) {
                LOGGER.debug("saveToFile(): saved config file '{}'", file.toAbsolutePath());
            } else {
                LOGGER.error("saveToFile(): failed to write config file '{}'", file.toAbsolutePath());
            }
        } catch (Exception e) {
            LOGGER.error("saveToFile(): exception while saving config", e);
        }
    }

    /** malilib 的 {@code ConfigManager.loadAllConfigs()} 会回调这里。 */
    @Override
    public void load() {
        loadFromFile();
    }

    /** malilib 的 {@code ConfigManager.saveAllConfigs()} 会回调这里。 */
    @Override
    public void save() {
        saveToFile();
    }
}
