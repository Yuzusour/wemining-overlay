package com.wemining.overlay.config;

import java.util.List;

import com.wemining.overlay.WeMiningOverlay;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.IButtonActionListener;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.client.gui.screens.Screen;

/**
 * 内置使用指南页（从配置界面左下角的「使用指南」按钮进入）。
 * <p>
 * 文案走语言文件：{@code wemining-overlay.gui.guide.text} 一整段文本，用 {@code \n} 分行，
 * {@link StringUtils#translateAndLineSplit(String)} 会按行切开，这里逐行绘制。
 * 这样中英文各自维护一份，不需要在代码里硬编码字符串。
 */
public class GuiUsageGuide extends GuiBase {
    private static final String TITLE_KEY = WeMiningOverlay.MOD_ID + ".gui.guide.title";
    private static final String TEXT_KEY = WeMiningOverlay.MOD_ID + ".gui.guide.text";
    private static final String BACK_KEY = WeMiningOverlay.MOD_ID + ".gui.guide.back";

    /** 文本起始位置与行距。 */
    private static final int TEXT_X = 20;
    private static final int TEXT_Y = 40;
    private static final int LINE_GAP = 3;

    private final Screen parent;

    public GuiUsageGuide(Screen parent) {
        this.parent = parent;
        this.setTitle(StringUtils.translate(TITLE_KEY));
    }

    @Override
    public void initGui() {
        super.initGui();

        final int buttonY = this.getScreenHeight() - 30;
        final ButtonGeneric back = new ButtonGeneric(TEXT_X, buttonY, 120, 20, StringUtils.translate(BACK_KEY));
        this.addButton(back, new ButtonListener());
    }

    @Override
    protected void drawContents(GuiContext guiContext, int mouseX, int mouseY, float partialTicks) {
        super.drawContents(guiContext, mouseX, mouseY, partialTicks);

        final List<String> lines = StringUtils.translateAndLineSplit(TEXT_KEY);
        int y = TEXT_Y;

        for (String line : lines) {
            this.drawString(guiContext, line, TEXT_X, y, 0xFFFFFFFF);
            y += this.fontHeight + LINE_GAP;
        }
    }

    private class ButtonListener implements IButtonActionListener {
        @Override
        public void actionPerformedWithButton(ButtonBase button, int mouseButton) {
            GuiBase.openGui(GuiUsageGuide.this.parent);
        }
    }
}
