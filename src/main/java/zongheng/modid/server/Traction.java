package zongheng.modid.server;

import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.plan.TrackSafety;

/** Shared by commissioning and live audits. Never load chunks to chase a power source. */
enum Traction {
	ON, OFF, UNKNOWN;

	static Traction check(ServerWorld world, BlockPos pos, BlockState rail) {
		boolean powered = rail.get(Properties.POWERED);
		boolean unknown = !canReadPower(world, pos);
		if (!unknown && powered && world.isReceivingRedstonePower(pos)) return ON;

		for (Direction d : Direction.Type.HORIZONTAL) {
			if (!TrackSafety.onAxis(rail, d)) continue;
			BlockPos at = pos;
			BlockState state = rail;
			boolean live = powered;
			// Follow each slope transition up to vanilla's eight-rail propagation
			// limit. A forced POWERED flag without a real source is insufficient.
			for (int step = 0; step < 8; step++) {
				BlockPos next = at.offset(d);
				if (TrackSafety.uphill(state) == d) next = next.up();
				if (!Site.loaded(world, next)) {
					unknown = true;
					break;
				}
				state = world.getBlockState(next);
				if (!TrackSafety.onAxis(state, d) || TrackSafety.uphill(state) == d.getOpposite()) {
					next = next.down();
					state = world.getBlockState(next);
					if (!TrackSafety.onAxis(state, d) || TrackSafety.uphill(state) != d.getOpposite()) break;
				}
				live &= state.get(Properties.POWERED);
				if (!canReadPower(world, next)) unknown = true;
				else if (live && world.isReceivingRedstonePower(next)) return ON;
				at = next;
			}
		}
		return unknown ? UNKNOWN : OFF;
	}

	// Vanilla may also query the neighbours of a conducting block.
	private static boolean canReadPower(ServerWorld world, BlockPos pos) {
		int x = pos.getX() & 15, z = pos.getZ() & 15;
		int dx = x < 2 ? -2 : x > 13 ? 2 : 0;
		int dz = z < 2 ? -2 : z > 13 ? 2 : 0;
		return (dx == 0 || Site.loaded(world, pos.add(dx, 0, 0))) &&
				(dz == 0 || Site.loaded(world, pos.add(0, 0, dz))) &&
				(dx == 0 || dz == 0 || Site.loaded(world, pos.add(dx, 0, dz)));
	}
}
