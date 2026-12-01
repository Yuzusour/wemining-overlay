package com.wemining.overlay;

import fi.dy.masa.malilib.event.InitializationHandler;
import net.fabricmc.api.ModInitializer;

/**
 * Fabric 入口点（fabric.mod.json 的 {@code entrypoints.main}）。
 * <p>
 * 阶段 B：本类只做转发，不含任何业务逻辑。真正的注册集中在 {@link InitHandler}。
 * <p>
 * 26.x 说明：{@code environment} 为 {@code client}，因此 {@code main} entrypoint
 * 只在客户端执行；这里不再额外实现 {@code ClientModInitializer}（避免重复初始化）。
 */
public class WeMiningOverlay implements ModInitializer {
    /** 全项目唯一的模组 id，配置 / 界面 / 热键 / 资源命名一律引用它（PLAN §10 R11）。 */
    public static final String MOD_ID = "wemining-overlay";
    /** 显示名，用于热键分类标题等。 */
    public static final String MOD_NAME = "WeMining Overlay";

    @Override
    public void onInitialize() {
        // 交给 malilib 的初始化分发器：它会在 pre-game / game-init-done 两个时机回调 InitHandler。
        InitializationHandler.getInstance().registerInitializationHandler(new InitHandler());
    }
}
