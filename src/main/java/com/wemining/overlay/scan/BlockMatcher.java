package com.wemining.overlay.scan;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.config.Configs;

import fi.dy.masa.malilib.config.options.ConfigStringList;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 白名单并集判定 + 暴露面判定（PLAN §5.2 / §8.4 #9）。
 * <p>
 * 命中 = 方块 ID 在白名单内 **或** {@code WATERLOGGED == true} 且开关打开（并集）。
 * 单次判定必须是 O(1)（渲染与扫描都是热路径）。
 * <p>
 * 已核实（javap MC 26.2）：
 * <ul>
 *   <li>{@code StateHolder#hasProperty(Property<?>)}</li>
 *   <li>{@code StateHolder#getValueOrElse(Property<T>, T)}</li>
 *   <li>{@code BlockStateProperties.WATERLOGGED} 为 {@code public static final BooleanProperty}</li>
 *   <li>{@code BuiltInRegistries.BLOCK} 为 {@code DefaultedRegistry<Block>}；
 *       解析用 {@code Registry#getOptional(Identifier)} 而不是 {@code getValue(...)}，
 *       因为 DefaultedRegistry 对未知 id 会返回默认值（air）而不是 null，
 *       用 getValue 无法识别"白名单里写错 id"</li>
 * </ul>
 */
public final class BlockMatcher {
    /** 全局单例：扫描器、警报、方块变化钩子共用同一份解析结果。 */
    public static final BlockMatcher INSTANCE = new BlockMatcher();

    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/BlockMatcher");

    /** 解析后的方块集合。 */
    private final Set<Block> idSet = new LinkedHashSet<>();

    /** 白名单里解析失败的条目，用于在 GUI/HUD 一次性告警（不抛异常，PLAN §5.1）。 */
    private final Set<String> invalidEntries = new LinkedHashSet<>();

    /** 上次重建时字符串列表的 hashCode；配置内容不变就不重建（PLAN §5.1）。 */
    private int lastListHash = Integer.MIN_VALUE;

    /** WATERLOGGED 白名单开关的快照（每 tick 从配置同步，避免判定时反复读配置对象）。 */
    private boolean waterloggedEnabled = true;

    /**
     * 「含水但不算」的黑名单（需求：略过发光地衣）。
     * <p>
     * 发光地衣（{@code minecraft:glow_lichen}）带 {@code waterlogged} 属性，洞穴里到处都是，
     * 一开含水白名单就会整墙点亮；默认把它排除，用户可以在配置里继续添加别的方块。
     */
    private final Set<Block> waterloggedSkip = new LinkedHashSet<>();

    /** 黑名单字符串列表的 hashCode（内容不变不重建）。 */
    private int lastSkipHash = Integer.MIN_VALUE;

    /** 警报方块集合（默认 = 白名单去掉两种钻石原矿）。 */
    private final Set<Block> alarmIds = new LinkedHashSet<>();

    /** 含水方块是否也触发警报。 */
    private boolean alarmIncludeWaterlogged = true;

    private int lastAlarmHash = Integer.MIN_VALUE;

    /**
     * 单次命中判定：ID 集合与 waterlogged 的并集。
     * 注意 {@code BlockState} 自身只声明 {@code asState()}，{@code getValue/hasProperty} 来自父类
     * {@code BlockBehaviour$BlockStateBase implements StateHolder}，编译期可直接调用，无需强转。
     */
    public boolean matches(BlockState state) {
        if (state == null) {
            return false;
        }

        if (!this.idSet.isEmpty() && this.idSet.contains(state.getBlock())) {
            return true;
        }

        if (this.waterloggedSkip.contains(state.getBlock())) {
            return false;
        }

        return this.waterloggedEnabled
                && state.hasProperty(BlockStateProperties.WATERLOGGED)
                && Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE));
    }

    /**
     * 从配置重建 ID 集合；解析用 {@code Identifier.tryParse} + {@code BuiltInRegistries.BLOCK.getOptional(...)}。
     * 解析失败的条目只记录不抛异常。
     */
    public void updateWhitelist(ConfigStringList list) {
        this.idSet.clear();
        this.invalidEntries.clear();

        if (list == null) {
            this.lastListHash = 0;
            return;
        }

        final List<String> strings = list.getStrings();
        this.lastListHash = strings.hashCode();

        for (String raw : strings) {
            if (raw == null) {
                continue;
            }

            final String entry = raw.trim();

            if (entry.isEmpty() || entry.startsWith("//") || entry.startsWith("#")) {
                continue;
            }

            final Identifier id = Identifier.tryParse(entry);

            if (id == null) {
                this.invalidEntries.add(entry);
                continue;
            }

            final var block = BuiltInRegistries.BLOCK.getOptional(id);

            if (block.isEmpty()) {
                this.invalidEntries.add(entry);
            } else {
                this.idSet.add(block.get());
            }
        }

        if (!this.invalidEntries.isEmpty()) {
            LOGGER.warn("updateWhitelist(): {} invalid entry/entries in blockList: {}",
                    this.invalidEntries.size(), this.invalidEntries);
        }

        LOGGER.info("updateWhitelist(): {} block id(s) resolved, {} invalid, waterlogged={}",
                this.idSet.size(), this.invalidEntries.size(), this.waterloggedEnabled);
    }

    /**
     * 该方块是否应该触发警报：ID 在警报黑名单里，或者（开启时）是含水方块且不在忽略表里。
     * <p>
     * 扫描命中时顺手把结果写进 {@code SectionResult} 的 mask 第 6 位，
     * 警报检查只按几何找最近方块，不再逐块查表。
     */
    public boolean isAlarmBlock(BlockState state) {
        if (state == null) {
            return false;
        }

        final Block block = state.getBlock();

        if (this.alarmIds.contains(block)) {
            return true;
        }

        if (!this.alarmIncludeWaterlogged || this.waterloggedSkip.contains(block)) {
            return false;
        }

        return state.hasProperty(BlockStateProperties.WATERLOGGED)
                && Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE));
    }

    /** 解析警报黑名单。 */
    public void updateAlarmList(ConfigStringList list) {
        this.alarmIds.clear();

        if (list == null) {
            this.lastAlarmHash = 0;
            return;
        }

        final List<String> strings = list.getStrings();
        this.lastAlarmHash = strings.hashCode();

        for (String raw : strings) {
            if (raw == null) {
                continue;
            }

            final String entry = raw.trim();

            if (entry.isEmpty() || entry.startsWith("//")) {
                continue;
            }

            final Identifier id = Identifier.tryParse(entry);

            if (id == null) {
                continue;
            }

            BuiltInRegistries.BLOCK.getOptional(id).ifPresent(this.alarmIds::add);
        }

        LOGGER.info("updateAlarmList(): {} alarm block(s) resolved", this.alarmIds.size());
    }

    /**
     * 每 tick/每批扫描前调用：内容变了才重建，同时同步 waterlogged 开关。
     * 这样配置界面里改完立刻生效，又不用每帧比对逐条字符串。
     */
    public void ensureUpToDate() {
        this.waterloggedEnabled = Configs.ENABLE_WATERLOGGED.getBooleanValue();

        final int hash = Configs.BLOCK_LIST.getStrings().hashCode();

        if (hash != this.lastListHash) {
            this.updateWhitelist(Configs.BLOCK_LIST);
        }

        final int skipHash = Configs.WATERLOGGED_SKIP.getStrings().hashCode();

        if (skipHash != this.lastSkipHash) {
            this.updateWaterloggedSkip(Configs.WATERLOGGED_SKIP);
        }

        this.alarmIncludeWaterlogged = Configs.ALARM_INCLUDE_WATERLOGGED.getBooleanValue();

        final int alarmHash = Configs.ALARM_BLOCK_LIST.getStrings().hashCode();

        if (alarmHash != this.lastAlarmHash) {
            this.updateAlarmList(Configs.ALARM_BLOCK_LIST);
        }
    }

    /** 解析「含水但不算」黑名单（默认 {@code minecraft:glow_lichen}）。 */
    public void updateWaterloggedSkip(ConfigStringList list) {
        this.waterloggedSkip.clear();

        if (list == null) {
            this.lastSkipHash = 0;
            return;
        }

        final List<String> strings = list.getStrings();
        this.lastSkipHash = strings.hashCode();

        for (String raw : strings) {
            if (raw == null) {
                continue;
            }

            final String entry = raw.trim();

            if (entry.isEmpty() || entry.startsWith("//")) {
                continue;
            }

            final Identifier id = Identifier.tryParse(entry);

            if (id == null) {
                continue;
            }

            BuiltInRegistries.BLOCK.getOptional(id).ifPresent(this.waterloggedSkip::add);
        }

        LOGGER.info("updateWaterloggedSkip(): {} block(s) excluded from the waterlogged rule: {}",
                this.waterloggedSkip.size(),
                this.waterloggedSkip.stream().map(Block::toString).toList());
    }

    /** 解析失败、需要在界面上提示的条目。 */
    public Set<String> invalidEntries() {
        return this.invalidEntries;
    }

    /** 当前解析出的方块数量（日志/调试用）。 */
    public int whitelistSize() {
        return this.idSet.size();
    }

    /**
     * 该方块的第 {@code face} 个面是否暴露（邻居不是完整不透明方块）—— 只有
     * {@code onlyExposedFaces = true} 时渲染才会用到。
     * <p>
     * 面编号约定：0 = -X, 1 = +X, 2 = -Y, 3 = +Y, 4 = -Z, 5 = +Z。
     * <p>
     * PLAN TODO-verify #6 的结论：用 {@code BlockState#isSolidRender()}（javap 实测存在，
     * 返回 {@code BlockBehaviour$BlockStateBase.solidRender} 预计算字段，语义就是
     * "完整不透明实心方块，会遮挡邻居的面"），比 {@code blocksMotion()} 准确
     * （楼梯/半砖 blocksMotion 为 true 但仍会露出侧面）。
     */
    public boolean isFaceExposed(ClientLevel level, BlockPos pos, int face) {
        final BlockState neighbour = level.getBlockState(pos.relative(faceToDirection(face)));
        return !isOpaqueFullCube(neighbour);
    }

    /** 面编号 → {@link Direction}（0..5 顺序固定为 -X,+X,-Y,+Y,-Z,+Z）。 */
    public static Direction faceToDirection(int face) {
        return switch (face & 7) {
            case 0 -> Direction.WEST;
            case 1 -> Direction.EAST;
            case 2 -> Direction.DOWN;
            case 3 -> Direction.UP;
            case 4 -> Direction.NORTH;
            default -> Direction.SOUTH;
        };
    }

    /** 「完整不透明方块」判定（TODO-verify #6）。 */
    public static boolean isOpaqueFullCube(BlockState state) {
        return state != null && state.isSolidRender();
    }
}
