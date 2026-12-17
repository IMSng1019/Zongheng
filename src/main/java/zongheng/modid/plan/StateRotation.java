package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.util.BlockRotation;

public final class StateRotation {
	private StateRotation() {}

	/** Minecraft 1.20.4's half-turn switch falls through for flat powered rails. */
	public static BlockState rotate(BlockState state, BlockRotation turn) {
		return turn == BlockRotation.CLOCKWISE_180
				? state.rotate(BlockRotation.CLOCKWISE_90).rotate(BlockRotation.CLOCKWISE_90)
				: state.rotate(turn);
	}
}
