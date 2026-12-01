package com.wemining.overlay.config;

import java.util.List;

import com.wemining.overlay.WeMiningOverlay;

import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.util.StringUtils;

/**
 * masa 风格配置界面（单页，已取消分页）。
 * <p>
 * 顶部「模组切换下拉框」是白送的：{@code GuiConfigsBase.buildConfigSwitcher()} 内部会自己
 * 调 {@code Registry.CONFIG_SCREEN.registerConfigScreenFactory(...)} 并自行创建
 * {@code modSwitchWidget}（已反编译 malilib 0.29.3 确认），只要这里给对 modId 即可。
 * <p>
 * 取消分页后，列表直接按 {@link Configs#allOptions()} 的顺序平铺：
 * 打开配置界面热键 → 叠加层开关（布尔+热键合并，tweakeroo 风格）→ 白名单 → 视觉 → 性能。
 */
public class ConfigGui extends GuiConfigsBase {
    /** 与 {@code super(...)} 的 titleKey 参数保持同一常量，避免界面标题漏翻。 */
    private static final String TITLE_KEY = WeMiningOverlay.MOD_ID + ".gui.title.configs";

    public ConfigGui() {
        // (int listX, int listY, String titleKey, Screen parent, String modId, Object... args)
        // 没有页签按钮了，listY 从 50 收到 30。
        super(10, 30, TITLE_KEY, null, WeMiningOverlay.MOD_ID);
    }

    @Override
    public void initGui() {
        super.initGui();

        // 左下角「使用指南」按钮 → 打开内置指南页（文案在语言文件里）
        final ButtonGeneric guide = new ButtonGeneric(10, this.getScreenHeight() - 26, 120, 20,
                StringUtils.translate(WeMiningOverlay.MOD_ID + ".gui.guide.button"));
        this.addButton(guide, new GuideButtonListener());
    }

    @Override
    public void removed() {
        // 关闭界面时兜底落盘一次。
        super.removed();
        Configs.saveToFile();
    }

    @Override
    protected void onSettingsChanged() {
        super.onSettingsChanged();
        Configs.saveToFile();
    }

    @Override
    protected int getConfigWidth() {
        return 200;
    }

    /** 「使用指南」按钮回调。 */
    private class GuideButtonListener implements IButtonActionListener {
        @Override
        public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
            GuiConfigsBase.openGui(new GuiUsageGuide(ConfigGui.this));
        }
    }

    /** 由 {@code WidgetListConfigOptions.getAllEntries()} 回调（{@code IConfigGui#getConfigs}）。 */
    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        return ConfigOptionWrapper.createFor(Configs.allOptions());
    }
}
