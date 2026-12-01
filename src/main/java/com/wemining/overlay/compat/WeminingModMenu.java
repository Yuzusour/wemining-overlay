package com.wemining.overlay.compat;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import com.wemining.overlay.config.ConfigGui;

/**
 * modmenu 集成（PLAN §8.1 #3）：把配置界面挂到 Mod Menu 里。
 * <p>
 * 未安装 modmenu 时本 entrypoint 不会被调用，因此是安全的软依赖；
 * 编译期只靠 {@code compileOnly files('libs/modmenu-20.0.1.jar')}。
 */
public class WeminingModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        // 忽略传入的 parent：ConfigGui 的构造器按 PLAN §6.3 固定为 (0, 0, titleKey, null, modId)。
        return parent -> new ConfigGui();
    }
}
