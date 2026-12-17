package zongheng.modid.template;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Center of the last traversable cross section, at the rail or ice block Y. */
public record Port(BlockPos center, Direction outward) {
	public Port {
		if (!outward.getAxis().isHorizontal()) throw new IllegalArgumentException("接口必须朝向水平方向");
		center = center.toImmutable();
	}

	public BlockPos incoming() {
		return center.offset(outward.rotateYCounterclockwise());
	}

	public BlockPos outgoing() {
		return center.offset(outward.rotateYClockwise());
	}
}
