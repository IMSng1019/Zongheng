package zongheng.modid.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import net.minecraft.world.biome.ColorResolver;
import net.minecraft.world.chunk.light.LightingProvider;
import zongheng.modid.Model.Cell;

/** Only submitted models can hide a neighbor's face. Cutaways expose the real world again. */
record GhostView(BlockRenderView world,Long2ObjectMap<Cell> models) implements BlockRenderView {
	@Override public BlockState getBlockState(BlockPos pos) {
		var cell=models.get(pos.asLong());
		return cell==null?world.getBlockState(pos):cell.state();
	}

	@Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
	@Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
	@Override public int getHeight() { return world.getHeight(); }
	@Override public int getBottomY() { return world.getBottomY(); }
	@Override public LightingProvider getLightingProvider() { return world.getLightingProvider(); }
	@Override public int getLightLevel(LightType type,BlockPos pos) { return 15; }
	@Override public int getColor(BlockPos pos,ColorResolver resolver) { return world.getColor(pos,resolver); }
	@Override public float getBrightness(Direction face,boolean shade) { return world.getBrightness(face,shade); }
}
