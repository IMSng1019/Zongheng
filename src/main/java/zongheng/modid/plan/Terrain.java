package zongheng.modid.plan;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.Set;

/** Immutable, permission-filtered view of the surveyed area. Never generates chunks. */
@FunctionalInterface
public interface Terrain {
	int UNKNOWN = Integer.MIN_VALUE;
	int VOID = -2048;

	/** Y of the highest solid surface, including the seabed. */
	int ground(int x, int z);

	/** Actual occupancy at this altitude, without exposing the underlying block. */
	default boolean solid(BlockPos p) {
		return ground(p.getX(), p.getZ()) >= p.getY();
	}

	/** Protected, reserved or outside the world. */
	default boolean blocked(BlockPos p) {
		return false;
	}

	/** Whether water covers the supporting surface. */
	default boolean wet(int x, int z) {
		return false;
	}

	default int bottom() {
		return -64;
	}

	default Set<Direction> connections(BlockPos center, int width) {
		return Set.of();
	}
}
