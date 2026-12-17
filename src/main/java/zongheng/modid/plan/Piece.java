package zongheng.modid.plan;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.state.property.Properties;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.template.Kind;
import zongheng.modid.template.Port;
import zongheng.modid.template.Template;

import java.util.*;

/** Measured connectors of a component, in local coordinates. No mirroring. */
final class Piece {
	static final List<Direction> SIDES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	final Template t;
	final List<Port> ports;
	final Map<BlockPos, BlockState> blocks;
	final boolean derived;
	final int width;

	Piece(Template t, int width) {
		this.t = t;
		this.width = width;
		Map<BlockPos, BlockState> data = t.blocks();
		List<Port> ends = t.ports();
		if (ends.isEmpty() && width == 0 && t.kind() == Kind.CORNER && t.sizeX() == 9 && t.sizeY() == 1
				&& t.sizeZ() == 9 && !t.machine() && !t.protectedCut()) {
			data = traceRoadbed(data);
			if (!data.isEmpty()) ends = List.of(new Port(new BlockPos(2, 1, 8), Direction.SOUTH),
					new Port(new BlockPos(8, 1, 2), Direction.EAST));
		}
		if (ends.isEmpty() && width > 0 && t.width() == -1 && t.kind() == Kind.STATION && t.sizeX() == 12
				&& t.sizeZ() == 25 && t.sizeY() == 13) {
			// The platform stops at x=11. Start the navigable ice at x=12.
			data = new LinkedHashMap<>(data);
			for (int z = 0; z < 25; z++) {
				for (int x = 12; x < 12 + width; x++) data.put(new BlockPos(x, 0, z), Blocks.BLUE_ICE.getDefaultState());
				data.put(new BlockPos(12 + width, 1, z), Blocks.SMOOTH_STONE.getDefaultState());
			}
			ends = List.of(new Port(new BlockPos(12 + width / 2, 0, 0), Direction.NORTH),
					new Port(new BlockPos(12 + width / 2, 0, 24), Direction.SOUTH));
		}
		if (width > 0 && !t.machine() && !t.protectedCut() && !ends.isEmpty()) {
			// Some two-lane variants obstruct the central ice strip. Raise the
			// complete divider (lights included) above the three-block clearance.
			Map<BlockPos, BlockState> raised = new LinkedHashMap<>(data);
			for (var entry : data.entrySet()) {
				BlockPos p = entry.getKey();
				if (ice(data.get(p.down())) && divider(p.down(), ends)) {
					for (int k = 0; k <= 2; k++) {
						BlockState state = raised.remove(p.up(k));
						if (state != null) raised.put(p.up(3 + k), state);
					}
				}
			}
			if (!raised.equals(data)) data = raised;
		}
		derived = data != t.blocks();
		blocks = data;
		ports = ends;
	}

	static boolean ice(BlockState s) {
		return s != null && (s.isOf(Blocks.BLUE_ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.ICE));
	}

	private static boolean divider(BlockPos p, List<Port> ends) {
		for (Port port : ends) {
			if (Profile.projection(p, port.center(), port.outward().rotateYClockwise()) != 0) continue;
			int offset = Profile.projection(p, port.center(), port.outward());
			if (offset > 0) continue;
			// A T shape has an ice strip under the closed side's guardrail.
			// Only move separators that lie between an exit and the centre.
			if (ends.stream().anyMatch(b -> b.outward() != port.outward()
					&& Profile.projection(b.center(), port.center(), port.outward()) <= offset)) return true;
		}
		return false;
	}

	boolean navigableIce(BlockPos p) {
		if (!ice(blocks.get(p))) return false;
		if (t.kind() != Kind.TEE) return true;
		BlockPos middle = center();
		for (Direction d : SIDES) {
			if (Profile.projection(p, middle, d) > width / 2 &&
					ports.stream().noneMatch(end -> end.outward() == d)) return false;
		}
		return true;
	}

	/** The large corner is a pair of disjoint unbranched paths of oak logs. */
	private static Map<BlockPos, BlockState> traceRoadbed(Map<BlockPos, BlockState> bed) {
		Map<BlockPos, BlockState> data = new LinkedHashMap<>(bed);
		Set<BlockPos> logs = new HashSet<>();
		bed.forEach((pos, state) -> {
			if (state.isOf(Blocks.OAK_LOG)) logs.add(pos);
		});
		if (logs.size() != 26) return Map.of();
		for (int lane : new int[]{1, 3}) {
			BlockPos p = new BlockPos(lane, 0, 8);
			Direction from = Direction.SOUTH;
			while (logs.remove(p)) {
				Direction to = null;
				for (Direction d : SIDES) {
					if (!logs.contains(p.offset(d))) continue;
					if (to != null) return Map.of();
					to = d;
				}
				if (to == null) {
					if (!p.equals(new BlockPos(8, 0, lane))) return Map.of();
					to = Direction.EAST;
				}
				BlockState rail = from.getOpposite() == to
						? Blocks.POWERED_RAIL.getDefaultState().with(Properties.POWERED, true)
							.with(Properties.STRAIGHT_RAIL_SHAPE, to.getAxis() == Direction.Axis.X ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH)
						: Blocks.RAIL.getDefaultState().with(Properties.RAIL_SHAPE, bend(from, to));
				data.put(p.up(), rail);
				p = p.offset(to);
				from = to.getOpposite();
			}
		}
		return logs.isEmpty() ? data : Map.of();
	}

	static RailShape bend(Direction a, Direction b) {
		boolean north = a == Direction.NORTH || b == Direction.NORTH;
		boolean east = a == Direction.EAST || b == Direction.EAST;
		return north ? (east ? RailShape.NORTH_EAST : RailShape.NORTH_WEST)
				: (east ? RailShape.SOUTH_EAST : RailShape.SOUTH_WEST);
	}

	boolean connects(Port p) {
		if (width == 0) {
			BlockState a = blocks.get(p.incoming());
			BlockState b = blocks.get(p.outgoing());
			return a != null && b != null && a.getBlock() instanceof AbstractRailBlock && b.getBlock() instanceof AbstractRailBlock;
		}
		for (int x = -width / 2; x <= width / 2; x++) {
			if (!ice(blocks.get(p.center().offset(p.outward().rotateYClockwise(), x)))) return false;
		}
		return true;
	}

	BlockRotation rotation(Set<Direction> need) {
		for (BlockRotation rotation : BlockRotation.values()) {
			Set<Direction> rotated = EnumSet.noneOf(Direction.class);
			for (Port port : ports) rotated.add(rotation.rotate(port.outward()));
			if (rotated.equals(need)) return rotation;
		}
		return null;
	}

	BlockPos center() {
		Port first = ports.get(0);
		for (Port p : ports) {
			if (p.outward().getAxis() != first.outward().getAxis()) {
				Port ew = p.outward().getAxis() == Direction.Axis.X ? p : first;
				Port ns = p == ew ? first : p;
				return new BlockPos(ns.center().getX(), first.center().getY(), ew.center().getZ());
			}
		}
		BlockPos a = first.center(), b = ports.get(1).center();
		return new BlockPos((a.getX() + b.getX()) / 2, a.getY(), (a.getZ() + b.getZ()) / 2);
	}

	static BlockRotation turn(Direction original, Direction wanted) {
		for (BlockRotation r : BlockRotation.values()) if (r.rotate(original) == wanted) return r;
		throw new IllegalArgumentException("接口必须为水平方向");
	}

	boolean cuttable() {
		return !t.machine() && !t.protectedCut();
	}
}
