package com.wemining.overlay.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.wemining.overlay.WeMiningOverlay;

import net.minecraft.client.player.LocalPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Xaero 软依赖：在警报位置放一个**真实路径点**（名叫「WeMining 警报」）。
 * <p>
 * 为什么是"真实路径点"而不是临时路径点：
 * <ul>
 *   <li>Xaero 自己会在小地图/大地图上画标记；</li>
 *   <li><b>XaeroPlus 的光柱</b>（{@code WaypointBeaconRenderer}）遍历的是当前
 *       {@code WaypointSet} 里的真实 {@code Waypoint}，临时路径点不在里面 —— 所以想看到光束
 *       必须真的加一个 waypoint（前提是你开启了 XaeroPlus 的对应模块/设置）。</li>
 * </ul>
 * 每次警报先移除上一次我们加的那个，再按新位置加一个，避免路径点列表被刷屏。
 * <p>
 * 全部反射，Xaero 不在 / 版本对不上时静默跳过，不影响其他功能。
 * 链路（{@code javap} 实测于 xaerominimap 26.6.2）：
 * <pre>
 * XaeroMinimapSession.getForPlayer(player) → getMinimapProcessor() → minimapSession 字段
 *   → getWorldManager().getAutoWorld()       当前维度
 *   → getCurrentWaypointSet()                当前路径点集合
 *   → new Waypoint(x, y, z, name, initials, colorOrdinal)
 *   → WaypointSet#add(Waypoint) / remove(Waypoint)
 * </pre>
 */
public final class XaeroCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/XaeroCompat");

    /** 探测结果：0 = 未探测，1 = 可用，-1 = 不可用（不再尝试）。 */
    private static int state;

    /** 上一次由我们添加的路径点与它所在的集合（下次警报时先移除）。 */
    private static Object lastWaypoint;
    private static Object lastWaypointSet;

    private XaeroCompat() {
    }

    /** 把「WeMining 警报」路径点移动到给定坐标（并触发 XaeroPlus 的光束渲染）。 */
    public static void showAlarmWaypoint(LocalPlayer player, int x, int y, int z) {
        if (state < 0) {
            return;
        }

        try {
            final Object minimapSession = minimapSession(player);

            if (minimapSession == null) {
                // 还没进世界 —— 不算失败，下次再试
                return;
            }

            final Object worldManager = invoke(minimapSession, "getWorldManager");
            Object world = invoke(worldManager, "getAutoWorld");

            if (world == null) {
                world = invoke(worldManager, "getCurrentWorld");
            }

            if (world == null) {
                return;
            }

            final Object waypointSet = invoke(world, "getCurrentWaypointSet");

            if (waypointSet == null) {
                return;
            }

            removePrevious();

            final Class<?> waypointClass = Class.forName("xaero.common.minimap.waypoints.Waypoint");
            final Constructor<?> constructor = waypointClass.getConstructor(int.class, int.class, int.class,
                    String.class, String.class, int.class);
            final Object waypoint = constructor.newInstance(x, y, z, "WeMining 警报", "WM", colorOrdinal("RED"));

            waypointSet.getClass().getMethod("add", waypointClass).invoke(waypointSet, waypoint);
            lastWaypoint = waypoint;
            lastWaypointSet = waypointSet;
            state = 1;
        } catch (Throwable t) {
            unavailable(t.toString());
        }
    }

    /** 删除我们添加的「WeMining 警报」路径点（方块被破坏 / 警报关闭时调用）。 */
    public static void removeAlarmWaypoint() {
        removePrevious();
    }

    /** 移除上一次添加的路径点。 */
    private static void removePrevious() {
        if (lastWaypoint == null || lastWaypointSet == null) {
            return;
        }

        try {
            lastWaypointSet.getClass()
                    .getMethod("remove", Class.forName("xaero.common.minimap.waypoints.Waypoint"))
                    .invoke(lastWaypointSet, lastWaypoint);
        } catch (Throwable ignored) {
            // 集合可能已经切换/清空，忽略即可
        } finally {
            lastWaypoint = null;
            lastWaypointSet = null;
        }
    }

    /** 取 WaypointColor 枚举常量的序号（Waypoint 构造器吃的是 int）。 */
    private static int colorOrdinal(String name) throws ReflectiveOperationException {
        final Class<?> colorClass = Class.forName("xaero.hud.minimap.waypoint.WaypointColor");

        for (Object constant : colorClass.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return ((Enum<?>) constant).ordinal();
            }
        }

        return 0;
    }

    /** 走 {@code XaeroMinimapSession → getMinimapProcessor → minimapSession 字段}。 */
    private static Object minimapSession(LocalPlayer player) throws ReflectiveOperationException {
        final Class<?> sessionClass = Class.forName("xaero.common.XaeroMinimapSession");
        Object session = null;

        if (player != null) {
            session = sessionClass.getMethod("getForPlayer", LocalPlayer.class).invoke(null, player);
        }

        if (session == null) {
            session = sessionClass.getMethod("getCurrentSession").invoke(null);
        }

        if (session == null) {
            return null;
        }

        final Object processor = invoke(session, "getMinimapProcessor");

        if (processor == null) {
            return null;
        }

        for (Field field : processor.getClass().getDeclaredFields()) {
            if (field.getType().getName().equals("xaero.hud.minimap.module.MinimapSession")) {
                field.setAccessible(true);
                return field.get(processor);
            }
        }

        return null;
    }

    private static Object invoke(Object target, String method) throws ReflectiveOperationException {
        if (target == null) {
            return null;
        }

        final Method m = target.getClass().getMethod(method);
        return m.invoke(target);
    }

    /** 只记一次，避免每 30 秒刷屏。 */
    private static void unavailable(String reason) {
        state = -1;
        LOGGER.info("showAlarmWaypoint(): Xaero integration unavailable — {}", reason);
    }
}
