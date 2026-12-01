package com.wemining.overlay.input;

import java.util.ArrayList;
import java.util.List;

import com.wemining.overlay.WeMiningOverlay;
import com.wemining.overlay.config.ConfigHotkeys;
import com.wemining.overlay.config.Configs;

import fi.dy.masa.malilib.config.IHotkeyTogglable;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;

/**
 * 把本模组的热键注册给 malilib（PLAN §8.6 #16）。
 * <p>
 * 两个方法都必须实现：{@code addKeysToMap} 负责按键占用/冲突检测，
 * {@code addHotkeys} 负责在「热键设置」界面里分组显示。
 * <p>
 * <b>关键</b>：{@code ConfigBooleanHotkeyed}（布尔+热键合并项，如「启用叠加层」）的热键挂在
 * 它自己的 {@code getKeybind()} 上，<b>不在</b> {@link ConfigHotkeys#HOTKEY_LIST} 里。
 * 如果只注册 HOTKEY_LIST，合并开关的按键永远不会进 malilib 的按键表，表现为
 * 「设了快捷键但按下去没反应」——这里必须把 {@link Configs#TOGGLE_OPTIONS} 也一并注册。
 */
public class WeminingKeybindProvider implements IKeybindProvider {
    @Override
    public void addKeysToMap(IKeybindManager manager) {
        for (ConfigHotkey hotkey : ConfigHotkeys.HOTKEY_LIST) {
            manager.addKeybindToMap(hotkey.getKeybind());
        }

        for (IHotkeyTogglable toggle : Configs.TOGGLE_OPTIONS) {
            manager.addKeybindToMap(toggle.getKeybind());
        }
    }

    @Override
    public void addHotkeys(IKeybindManager manager) {
        final List<IHotkey> all = new ArrayList<>(
                ConfigHotkeys.HOTKEY_LIST.size() + Configs.TOGGLE_OPTIONS.size());
        all.addAll(ConfigHotkeys.HOTKEY_LIST);
        all.addAll(Configs.TOGGLE_OPTIONS);

        // 分类名走 lang 里的 wemining-overlay.hotkeys.category.generic_hotkeys
        manager.addHotkeysForCategory(WeMiningOverlay.MOD_NAME,
                WeMiningOverlay.MOD_ID + ".hotkeys.category.generic_hotkeys",
                all);
    }
}
