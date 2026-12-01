package com.wemining.overlay;

import java.nio.file.Path;

import com.wemining.overlay.config.ConfigGui;
import com.wemining.overlay.config.ConfigHotkeys;
import com.wemining.overlay.config.Configs;
import com.wemining.overlay.input.WeminingKeybindProvider;
import com.wemining.overlay.render.OverlayRenderer;
import com.wemining.overlay.scan.ScanCoordinator;

import fi.dy.masa.malilib.config.ConfigManager;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.event.RenderEventHandler;
import fi.dy.masa.malilib.event.TickHandler;
import fi.dy.masa.malilib.event.WorldLoadHandler;
import fi.dy.masa.malilib.interfaces.IInitializationHandler;
import fi.dy.masa.malilib.interfaces.IWorldLoadListener;
import fi.dy.masa.malilib.registry.Registry;
import fi.dy.masa.malilib.util.data.ModInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * 全模组唯一的集中注册点（PLAN §6.2 / §8.2 #2）。
 * <p>
 * 阶段 B：7 个 register 调用全部写实（不是空壳），被注册的对象本身是空实现；
 * 注册顺序与 PLAN §6.2 一致（配置最先行，热键最后）。
 */
public class InitHandler implements IInitializationHandler {
    /**
     * 注意：这些字段在 {@link #registerModHandlers()} 里被注册，回调可能在任意时刻被 malilib 调用，
     * 因此必须是稳定实例（不能在回调里 new）。
     */
    /** malilib 在 preGameInit 给出的配置目录（当前不强制使用，仅记录）。 */
    private Path configDirectory;

    private final OverlayRenderer overlayRenderer = new OverlayRenderer();
    private final ScanCoordinator scanCoordinator = new ScanCoordinator();

    @Override
    public void registerModHandlers() {
        // 0) 先把配置读进来再装配热键。
        //    malilib 的 preGameInit(Path) 是在 registerModHandlers() **之后**才调用的，
        //    如果在 registerModHandlers 里就装配热键/注册 keybind provider，读到的还是默认值
        //    （实测日志：init(): hotkeys bound: enableOverlay -> ''，而磁盘上其实存着 C,V）。
        Configs.loadFromFile();

        // 1) 配置持久化：modId 必须与 ConfigGui / fabric.mod.json 完全一致，否则会出现两个下拉项（R11）。
        ConfigManager.getInstance().registerConfigHandler(WeMiningOverlay.MOD_ID, new Configs());

        // 2) 配置界面：显式注册一次到 malilib 的 ConfigScreenRegistry。
        //    GuiConfigsBase.buildConfigSwitcher() 自己也会注册（首次打开本模组配置界面时），
        //    但那意味着"本模组必须先被打开过一次"才会出现在 litematica / minihud / tweaker 的
        //    模组下拉里。已用 javap 反编译 malilib 0.29.3 确认
        //    ConfigScreenRegistry#registerConfigScreenFactory(ModInfo) 内部就是
        //    modsMap.put(modInfo.modId(), modInfo) —— 以 modId 为键，重复注册幂等，
        //    与随后 GuiConfigsBase 的自注册（同 modId）不会产生重复下拉项（PLAN R11）。
        Registry.CONFIG_SCREEN.registerConfigScreenFactory(
                new ModInfo(WeMiningOverlay.MOD_ID, WeMiningOverlay.MOD_NAME, ConfigGui::new));

        // 3) 热键回调装配。
        ConfigHotkeys.init();

        // 4) 世界最后渲染 pass（填充 + 边框，见 PLAN §3）。
        RenderEventHandler.getInstance().registerWorldLastRenderer(this.overlayRenderer);

        // 5) 客户端 tick：扫描分帧调度（PLAN §4.4）。
        TickHandler.getInstance().registerClientTickHandler(this.scanCoordinator);

        // 6) 世界加载/卸载：清空扫描缓存（PLAN §4.5 增量更新）。
        WorldLoadHandler.getInstance().registerWorldLoadPostHandler(new IWorldLoadListener() {
            @Override
            public void onWorldLoadPost(ClientLevel oldLevel, ClientLevel newLevel, Minecraft mc) {
                InitHandler.this.scanCoordinator.onWorldLoadChange();
            }
        });

        // 7) 热键注册（必须最后：此时 Configs 静态字段已初始化完毕）。
        InputEventHandler.getKeybindManager().registerKeybindProvider(new WeminingKeybindProvider());
    }

    @Override
    public void preGameInit(Path configDir) {
        // 配置已在 registerModHandlers() 开头读过（那时才能保证热键 provider 拿到的是磁盘值）。
        // 这里只记录目录，供将来需要固定配置路径时使用。
        this.configDirectory = configDir;
    }
}
