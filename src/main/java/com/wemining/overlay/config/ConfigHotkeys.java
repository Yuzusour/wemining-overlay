package com.wemining.overlay.config;

import java.util.List;

import com.wemining.overlay.WeMiningOverlay;

import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.hotkeys.IHotkeyCallback;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.hotkeys.KeyCallbackToggleBooleanConfigWithMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 热键列表与回调装配（PLAN §8.2 #6）。
 * <p>
 * 热键：
 * <ul>
 *   <li>{@code enableOverlay}（布尔+热键合并项）—— 总开关，直接复用 malilib 的
 *       {@link KeyCallbackToggleBooleanConfigWithMessage}（自带一条聊天栏提示）；</li>
 *   <li>{@code openConfigGui}（默认 {@code M,W}）—— 打开本模组配置界面。界面顶部的
 *       masa 模组下拉可切到 litematica / minihud / tweaker 等其它 masa 系模组，
 *       这一点由 {@code GuiConfigsBase#buildConfigSwitcher()} 白送。</li>
 * </ul>
 */
public final class ConfigHotkeys {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeMiningOverlay.MOD_NAME + "/ConfigHotkeys");

    /** 本模组全部热键，顺序即 GUI 中的显示顺序。 */
    public static final List<ConfigHotkey> HOTKEY_LIST = Configs.HOTKEY_OPTIONS;

    private static boolean initialized;

    private ConfigHotkeys() {
        // 纯静态工具类
    }

    /** 由 InitHandler 在 registerModHandlers() 内调用一次（重复调用是幂等的）。 */
    public static void init() {
        if (initialized) {
            return;
        }

        initialized = true;

        // 总开关：布尔值与热键合并成一项（ConfigBooleanHotkeyed），回调直接绑在它自己的 keybind 上。
        Configs.ENABLE_OVERLAY.getKeybind()
                .setCallback(new KeyCallbackToggleBooleanConfigWithMessage(Configs.ENABLE_OVERLAY));

        // 打开配置界面：GuiBase.openGui(Screen) 是静态入口（已核实）。
        Configs.OPEN_CONFIG_GUI.getKeybind().setCallback(new IHotkeyCallback() {
            @Override
            public boolean onKeyAction(KeyAction action, IKeybind keybind) {
                if (action == KeyAction.PRESS) {
                    GuiBase.openGui(new ConfigGui());
                }

                return true;
            }
        });

        // 可配置性诊断：把实际生效的按键串打出来，方便排查"M,W 不起作用"。
        LOGGER.info("init(): hotkeys bound: {} -> '{}', {} -> '{}'",
                Configs.ENABLE_OVERLAY.getName(), Configs.ENABLE_OVERLAY.getKeybind().getKeysDisplayString(),
                Configs.OPEN_CONFIG_GUI.getName(), Configs.OPEN_CONFIG_GUI.getKeybind().getKeysDisplayString());
    }
}
