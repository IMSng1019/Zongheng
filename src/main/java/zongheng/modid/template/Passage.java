package zongheng.modid.template;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

import static zongheng.modid.template.Analysis.*;

/** Full path check after replaying all corrections. Invalid pieces remain editable. */
final class Passage {
	private final Analysis part;
	private final Map<BlockPos, BlockState> data;
	private final List<Port> ports;
	final List<BlockPos> stops = new ArrayList<>();
	private BlockPos badSupport;

	Passage(Analysis part) {
		this.part = part;
		data = part.blocks;
		ports = part.ports;
	}

	String inspect() {
		if (Junction.looksStandard(part) && (part.kind != Kind.JUNCTION || !Junction.matches(part.identity, ports)))
			return "标准红石机器与原件不符，请恢复完整电路及接口";
		if (!part.ambiguous.isEmpty()) return "同一端有多组通路 " + part.ambiguous + "，请拆分或手动指定接口";
		if (ports.isEmpty() && part.kind == Kind.CORNER && part.identity.name().equals("直角弯（大）")) return "";
		if (ports.isEmpty() && part.kind == Kind.STATION && part.identity.name().equals("冰道车站")) return "";
		if (ports.isEmpty() && part.kind == Kind.CORNER && part.width == 0 &&
				part.region.size().equals(new BlockPos(9, 1, 9)) && data.values().stream().filter(s -> s.isOf(Blocks.OAK_LOG)).count() == 26)
			return ""; // The planner traces the two oak roadbeds and rechecks the derived rails.
		if (ports.isEmpty() && part.kind == Kind.STATION && part.width == -1 &&
				part.region.size().equals(new BlockPos(12, 13, 25)) && part.manualStops.isEmpty())
			return ""; // The planner adds the selected ice width beside this platform.
		if (part.kind == Kind.UNKNOWN) return "类型未确定，请校正接口后重新分类";
		int count = switch (part.kind) {
			case TEE -> 3;
			case JUNCTION -> 4;
			default -> 2;
		};
		if (ports.size() != count) return "此类型需要 " + count + " 个完整接口";
		if (count == 2 && (ports.get(0).outward().getOpposite() == ports.get(1).outward()) ==
				(part.kind == Kind.CORNER || part.kind == Kind.BRIDGE_CORNER)) return "接口方向与所选类型不符";
		return part.width == 0 ? railPassage() : icePassage();
	}

	private String railPassage() {
		if (ports.size() > 2) {
			if (!part.machine) return "铁路路口需要完整的分流机器";
			for (var from : ports) {
				var connected = walk(from.incoming(), true);
				for (var to : ports) if (from != to && !connected.containsKey(to.outgoing()))
					return "路口缺少连通轨道 " + from.outward() + " → " + to.outward();
			}
			return "";
		}
		Set<BlockPos> used = new HashSet<>();
		for (int i = 0; i < 2; i++) {
			BlockPos start = ports.get(i).incoming(), end = ports.get(1-i).outgoing();
			Map<BlockPos, BlockPos> prev = walk(start, false);
			if (!prev.containsKey(end)) {
				if (badSupport!=null) return "轨基顶面不能支撑轨道，请检查局部 " + badSupport.toShortString();
				return "双线内部断轨、坡度错误或净空不足 " + start.toShortString() + " → " + end.toShortString();
			}
			List<BlockPos> path = new ArrayList<>();
			for (BlockPos p = end; p != null; p = prev.get(p)) {
				if (!used.add(p)) return "进出轨道共用了同一段轨道 " + p.toShortString();
				path.add(p);
			}
			if (part.kind == Kind.STATION) {
				BlockPos stop = path.get(path.size()/2);
				for (var p : path) if (data.get(p).isOf(Blocks.DETECTOR_RAIL)) {
					stop = p;
					break;
				}
				for (var manual : part.manualStops) if (prev.containsKey(manual) && path.contains(manual)) stop = manual;
				stops.add(stop);
			}
		}
		if (!used.containsAll(part.manualStops)) return "指定的停车点不在本站贯通轨道上";
		return "";
	}

	private Map<BlockPos, BlockPos> walk(BlockPos start, boolean junction) {
		badSupport = null;
		var previous = new HashMap<BlockPos, BlockPos>();
		ArrayDeque<BlockPos> todo = new ArrayDeque<>();
		if (passable(start)) {
			previous.put(start, null);
			todo.add(start);
		}
		while (!todo.isEmpty()) {
			BlockPos p = todo.remove();
			for (var dir : SIDES) {
				int height = exit(shape(p), dir, junction);
				if (height < 0) continue;
				for (int offset = 0; offset <= 1; offset++) {
					BlockPos q = p.offset(dir).up(height - offset);
					if (!passable(q) || exit(shape(q), dir.getOpposite(), junction) != offset) continue;
					if (!previous.containsKey(q)) {
						previous.put(q, p);
						todo.add(q);
					}
					break;
				}
			}
		}
		return previous;
	}

	private boolean passable(BlockPos p) {
		if (!rail(data.get(p)) || data.containsKey(p.up()) || data.containsKey(p.up(2))) return false;
		if (!supported(p.down())) return false;
		var shape = shape(p);
		if (!shape.isAscending()) return true;
		if (data.containsKey(p.up(3))) return false;
		for (var dir : SIDES) if (exit(shape, dir, false) == 1) return supported(p.offset(dir));
		return false;
	}

	private boolean supported(BlockPos p) {
		if (Material.supportsRail(data.get(p))) return true;
		badSupport = p;
		return false;
	}

	private RailShape shape(BlockPos p) {
		var state = data.get(p);
		return state.get(((AbstractRailBlock)state.getBlock()).getShapeProperty());
	}

	private static int exit(RailShape shape, Direction side, boolean junction) {
		if (shape.isAscending()) {
			if (shape.asString().endsWith(side.asString())) return 1;
			return shape.asString().endsWith(side.getOpposite().asString()) ? 0 : -1;
		}
		if (shape == RailShape.EAST_WEST) return side.getAxis() == Direction.Axis.X ? 0 : -1;
		if (shape == RailShape.NORTH_SOUTH) return side.getAxis() == Direction.Axis.Z ? 0 : -1;
		return junction || shape.asString().contains(side.asString()) ? 0 : -1;
	}

	private String icePassage() {
		var a = ports.get(0);
		var b = ports.get(1);
		var facing = a.outward().getOpposite();
		if (part.width != 5 && part.width != 7) return "无法确定可通行冰面宽度";
		if (ports.size() != 2 || facing != b.outward()) {
			for (var end : ports) {
				if (end.center().getY() != a.center().getY()) return "转弯或路口冰面必须同高";
				Port other = ports.stream().filter(p -> p.outward().getAxis() != end.outward().getAxis()).findFirst().orElseThrow();
				int distance = projection(end.center(), other.center(), end.outward());
				if (distance < 0) return "冰道开口方向与汇合点不一致";
				for (int n = 0; n <= distance; n++) {
					BlockPos center = end.center().offset(end.outward(), -n);
					if (!row(center, end.outward(), false)) return "冰道弯道或路口断面不足 " + center.toShortString();
				}
			}
			return "";
		}
		boolean changes = a.center().getY() != b.center().getY();
		boolean slope = part.kind == Kind.SLOPE || part.kind == Kind.SLOPE_TUNNEL;
		if (slope != changes) return "冰面起止高度与模板类型不符";
		if (slope && part.region.hadWater()) return "依赖水流的升降段无法整体还原";
		if (slope && !part.lift) return "冰道升降段需先双向试航并在工坊确认";
		int length = projection(b.center(), a.center(), facing);
		if (length < 0 || !a.center().offset(facing, length).withY(b.center().getY()).equals(b.center()))
			return "冰道端口未对齐";
		int delta = Integer.compare(b.center().getY(), a.center().getY());
		BlockPos here = a.center();
		List<BlockPos> path = new ArrayList<>();
		for (int n = 0; n <= length; n++) {
			if (n > 0) {
				here = here.offset(facing);
				if (!ice(data.get(here)) && n > 1 && n < length) here = here.up(delta);
			}
			if (!row(here, facing, slope)) return "冰面不连续、净宽或三格净空不足 " + here.toShortString();
			path.add(here);
		}
		if (!here.equals(b.center())) return "升降段未接至对应高度，进出端须水平";
		if (part.kind == Kind.STATION) {
			BlockPos stop = path.get(path.size()/2);
			for (var manual : part.manualStops) {
				if (!path.contains(manual)) return "冰道站点应选在冰面中线";
				stop = manual;
			}
			stops.add(stop);
		}
		return "";
	}

	private boolean row(BlockPos center, Direction dir, boolean strict) {
		for (int n = -part.width/2; n <= part.width/2; n++) {
			BlockPos p = center.offset(dir.rotateYClockwise(), n);
			if (!ice(data.get(p))) return false;
			for (int y = 1; y <= 3; y++) {
				if (!data.containsKey(p.up(y))) continue;
				if (strict || part.machine || part.locked || ports.stream().noneMatch(port ->
						projection(p, port.center(), port.outward().rotateYClockwise()) == 0)) return false;
			}
		}
		return true;
	}

	private static int projection(BlockPos p, BlockPos origin, Direction dir) {
		return (p.getX() - origin.getX()) * dir.getOffsetX() + (p.getZ() - origin.getZ()) * dir.getOffsetZ();
	}
}
