package com.wemining.overlay.mixin;

import com.wemining.overlay.scan.ScanHooks;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 注入客户端区块的方块写入，让高亮"即时"跟上方块变化（≤ 1 tick）。
 * <p>
 * 选 {@code LevelChunk#setBlockState(BlockPos, BlockState, int)} 的 RETURN 而不是包处理器
 * （{@code ClientPacketListener#handleBlockUpdate}）的原因：这条路径覆盖**所有**来源 ——
 * 服务端包、单人游戏的区块更新、以及客户端自己的预测写入（放置/破坏），
 * 而且能直接从 chunk 拿到区块坐标，不用碰包类 API。
 * <p>
 * 签名由 {@code javap} 对 26.2 实测：
 * {@code public BlockState setBlockState(BlockPos, BlockState, int)}。
 */
@Mixin(LevelChunk.class)
public abstract class MixinLevelChunk {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void wemining$onBlockChanged(BlockPos pos, BlockState state, int flags,
                                         CallbackInfoReturnable<BlockState> cir) {
        ScanHooks.onBlockChanged((LevelChunk) (Object) this, pos);
    }
}
