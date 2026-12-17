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
import zongheng.modid.template.Material;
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
	final int materials;
	private String invalid = "";
	private String origin = "";
	private String checked;

	Piece(Template t, int width) {
		this(t, width, null);
	}

	Piece(Template t, int width, Piece straight) {
		this.t = t;
		this.width = width;
		Map<BlockPos, BlockState> data = t.blocks();
		List<Port> ends = t.ports();
		if (ends.isEmpty() && width == 0 && t.kind() == Kind.CORNER && !t.machine() && !t.protectedCut() && straight != null) {
			List<Port> calculated = new ArrayList<>();
			data = traceRoadbed(data, straight, calculated);
			if (!data.isEmpty()) {
				ends = calculated;
				origin = " · 补轨取自 " + straight.t.name();
			} else invalid = "未找到两条独立连续轨基，请补轨或校正接口";
		}
		if (ends.isEmpty() && width > 0 && t.width() == -1 && t.kind() == Kind.STATION && t.bundledIceStation()
				&& straight != null && straight.cuttable() && straight.t.locks().isEmpty()) {
			data = new LinkedHashMap<>(data);
			try {
				Profile road = new Profile(straight);
				Direction south = t.originalRotation().rotate(Direction.SOUTH);
				BlockRotation rotate = turn(road.exit.outward(), south);
				for (int z = 0; z < 25; z++) {
					int i = z % road.length;
					BlockPos center = t.fromOriginal(new BlockPos(12 + width / 2, 0, z));
					for (var pair : road.slices.get(i)) {
						BlockPos delta = pair.getKey().subtract(road.axis[i]).rotate(rotate);
						// Keep the platform side open. Retain the far guard and its supports.
						if (Profile.projection(delta, BlockPos.ORIGIN, south.rotateYClockwise()) > width / 2) continue;
						data.put(center.add(delta), StateRotation.rotate(pair.getValue(),rotate));
					}
				}
				ends = List.of(new Port(t.fromOriginal(new BlockPos(12 + width / 2, 0, 0)),south.getOpposite()),
						new Port(t.fromOriginal(new BlockPos(12 + width / 2, 0, 24)),south));
				origin = " · 站道取自 " + straight.t.name() + " 截面1–" + road.length;
			} catch (IllegalArgumentException bad) {
				invalid = "本站无法使用所选直道：" + bad.getMessage();
			}
		}
		if (width > 0 && !t.machine() && !t.protectedCut() && !ends.isEmpty()) {
			// Some two-lane variants obstruct the central ice strip. Raise the
			// complete divider (lights included) above the three-block clearance.
			Map<BlockPos, BlockState> raised = new LinkedHashMap<>(data);
			for (var entry : data.entrySet()) {
				BlockPos p = entry.getKey();
				if (ice(data.get(p.down())) && divider(p.down(), ends)) {
					for (int k = 0; k <= 2; k++) {
						if (locked(p.up(k)) || locked(p.up(k + 3)) || data.containsKey(p.up(k + 3))) {
							invalid = "抬高冰道隔断会破坏禁切区或覆盖建筑，请校正模板";
							break;
						}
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
		int count = 0;
		for (BlockState s : data.values()) {
			count += Material.count(s);
			for (int extra : Material.extra(s).values()) count += extra;
		}
		materials = count;
	}

	boolean locked(BlockPos p) {
		return t.locks().stream().anyMatch(z -> z.contains(p));
	}

	String problem() {
		return invalid.isEmpty() ? t.problem() : invalid;
	}

	String source(BlockRotation rotation, BlockPos at) {
		return t.name() + " · 旋转" + (90 * rotation.ordinal()) + "° · " + at.toShortString() + origin;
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

	/** Recover two disjoint paths without relying on the file's orientation or dimensions. */
	private Map<BlockPos, BlockState> traceRoadbed(Map<BlockPos, BlockState> bed, Piece straight, List<Port> ends) {
		Map<BlockPos, BlockState> data = new LinkedHashMap<>(bed);
		Set<BlockPos> logs = new HashSet<>();
		bed.forEach((pos, state) -> {
			if (Material.supportsRail(state) && !bed.containsKey(pos.up())) logs.add(pos);
		});
		Map<Direction,List<BlockPos>> groups = new EnumMap<>(Direction.class);
		for (BlockPos p : logs) {
			var neighbours = SIDES.stream().filter(d -> logs.contains(p.offset(d))).toList();
			if (neighbours.size() == 2) continue;
			if (neighbours.size() != 1) return Map.of();
			groups.computeIfAbsent(neighbours.get(0).getOpposite(), k -> new ArrayList<>()).add(p);
		}
		if (groups.size() != 2) return Map.of();
		for (var group : groups.entrySet()) {
			if (group.getValue().size() != 2) return Map.of();
			BlockPos a = group.getValue().get(0), b = group.getValue().get(1);
			if (a.getManhattanDistance(b) != 2 || a.getY() != b.getY()) return Map.of();
			ends.add(new Port(new BlockPos(Math.floorDiv(a.getX()+b.getX(),2),a.getY()+1,
					Math.floorDiv(a.getZ()+b.getZ(),2)),group.getKey()));
		}
		if (ends.get(0).outward().getAxis() == ends.get(1).outward().getAxis()) return Map.of();
		boolean powered = straight.blocks.values().stream().anyMatch(s -> s.isOf(Blocks.POWERED_RAIL));
		for (var start : groups.get(ends.get(0).outward())) {
			BlockPos p = start;
			Direction from = ends.get(0).outward();
			while (logs.remove(p)) {
				if (locked(p) || locked(p.up())) return Map.of();
				Direction to = null;
				for (Direction d : SIDES) {
					if (!logs.contains(p.offset(d))) continue;
					if (to != null) return Map.of();
					to = d;
				}
				if (to == null) {
					to = ends.get(1).outward();
					if (!groups.get(to).contains(p)) return Map.of();
				}
				boolean flat = from.getOpposite() == to;
				RailShape line = to.getAxis() == Direction.Axis.X ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH;
				BlockState rail = flat && powered
						? Blocks.POWERED_RAIL.getDefaultState().with(Properties.POWERED, true)
							.with(Properties.STRAIGHT_RAIL_SHAPE, line)
						: Blocks.RAIL.getDefaultState().with(Properties.RAIL_SHAPE, flat ? line : bend(from, to));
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
		return !t.machine() && !t.protectedCut() && !t.iceLift();
	}

	/** Inspect the finished geometry, including derived rails and raised dividers. */
	String passageProblem() {
		if (checked == null) checked = width == 0 ? railProblem() : iceProblem();
		return checked.isEmpty() ? null : checked;
	}

	private String iceProblem() {
		BlockPos middle = center();
		for (Port port : ports) {
			Direction d = port.outward();
			int length = Profile.projection(port.center(), middle, d);
			for (int i = 0; i <= length; i++) for (int lane = -width / 2; lane <= width / 2; lane++) {
				BlockPos at = middle.offset(d, i).offset(d.rotateYClockwise(), lane);
				if (!ice(blocks.get(at))) return "冰面中断或不足 " + width + " 格，局部 " + at.toShortString();
				for (int h = 1; h <= 3; h++) if (blocks.containsKey(at.up(h)))
					return "冰道上方净空不足，局部 " + at.up(h).toShortString();
			}
		}
		return "";
	}

	private String railProblem() {
		// The known machine has switches with multiple possible states.
		// Its exact footprint and logic are checked by Template.filters().
		if (ports.size() > 2 && t.machine() && t.problem().isBlank()) return "";
		for (Port start : ports) {
			var queue = new ArrayDeque<BlockPos>();
			var seen = new HashSet<BlockPos>();
			queue.add(start.incoming());
			while (!queue.isEmpty()) {
				BlockPos p = queue.removeFirst();
				if (!seen.add(p)) continue;
				BlockState state = blocks.get(p);
				if (state == null || !(state.getBlock() instanceof AbstractRailBlock rail)) continue;
				RailShape shape = state.get(rail.getShapeProperty());
				if (!blocks.containsKey(p.down())) return "轨下缺少支撑，局部 " + p.toShortString();
				for (int h = 1; h <= (shape.isAscending() ? 3 : 2); h++) if (blocks.containsKey(p.up(h)))
					return "轨道净空不足，局部 " + p.up(h).toShortString();
				for (Direction d : SIDES) {
					int step = railEnd(shape, d);
					if (step < 0) continue;
					for (int other = 0; other <= 1; other++) {
						BlockPos next = p.offset(d).up(step - other);
						BlockState s = blocks.get(next);
						if (s != null && s.getBlock() instanceof AbstractRailBlock r &&
								railEnd(s.get(r.getShapeProperty()), d.getOpposite()) == other) queue.addLast(next);
					}
				}
			}
			if (ports.stream().noneMatch(end -> end != start && seen.contains(end.outgoing())))
				return "轨道中断，无法从 " + start.incoming().toShortString() + " 接到其他端面的右行出口，请补轨";
		}
		return "";
	}

	/** Elevation at the edge, or -1 where this rail has no connector. */
	private static int railEnd(RailShape shape, Direction d) {
		if (shape.isAscending()) {
			String name = shape.asString();
			if (name.endsWith(d.asString())) return 1;
			return name.endsWith(d.getOpposite().asString()) ? 0 : -1;
		}
		return shape.asString().contains(d.asString()) ? 0 : -1;
	}
}
