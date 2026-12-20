package zongheng.modid.client.mixin;

import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import zongheng.modid.client.ZonghengClient;

@Mixin(ClientWorld.class)
abstract class ClientWorldMixin {
	@Inject(method="scheduleBlockRerenderIfNeeded",at=@At("TAIL"))
	private void zongheng$refreshSurface(BlockPos pos,BlockState before,BlockState after,CallbackInfo ci) {
		ZonghengClient.surfaceChanged(pos);
	}
}
