package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.template.*;

import java.util.*;

/** Plans against exactly one immutable template version and one terrain snapshot. */
public final class RoutePlanner {
	private final Draft draft;
	final Layout out;
	final int width;
	private final EnumMap<Kind, Piece> parts = new EnumMap<>(Kind.class);
	private final Map<BlockPos, EnumSet<Direction>> links = new LinkedHashMap<>();
	private final Map<BlockPos, String> names = new HashMap<>();
	private final Set<String> junctions = new HashSet<>();
	private final Set<BlockPos> stations = new HashSet<>();
	private final Set<BlockPos> reserved = new HashSet<>();
	private final List<Leg> legs = new ArrayList<>();
	private final Map<Integer, Issue> extensions = new LinkedHashMap<>();
	private final Set<Integer> inserted = new HashSet<>();
	private final Map<Piece, Bridge> spans = new IdentityHashMap<>();
	private int length;

	private record Leg(BlockPos a, BlockPos b, Direction dir, int run) {}

	boolean bridgeAt(BlockPos p) {
		int ground = out.ground(p);
		// Short elevated overpasses must not acquire a full-depth pier
		// through the lower road just because the top surface is low.
		return width == 0 && ground != Terrain.UNKNOWN && p.getY() - ground >= 10;
	}

	private RoutePlanner(Draft draft, List<Template> templates, Terrain terrain, int maxCells) {
		this.draft = draft;
		width = draft.width();
		if (width != 0 && width != 5 && width != 7) throw new IllegalArgumentException("仅支持双线铁路及 5/7 格冰道");
		out = new Layout(terrain, maxCells);
		EnumMap<Kind, Template> choices = new EnumMap<>(Kind.class);
		for (Template t : templates) {
			if (width != t.width() && !(width > 0 && t.width() == -1 && t.kind() == Kind.STATION)) continue;
			String selected = draft.choices().get(t.kind().name());
			if (selected != null && !selected.isBlank() && !selected.equals(t.name())) continue;
			Template current = choices.get(t.kind());
			if (current == null || rank(t) > rank(current)) choices.put(t.kind(), t);
		}
		choices.forEach((k, t) -> parts.put(k, new Piece(t, width)));
	}

	private static int rank(Template t) {
		int priority = t.ports().isEmpty() ? -100 : 0;
		if (t.name().contains("单")) priority += 4;
		if (t.name().contains("完整红石") || t.name().contains("0.25")) priority += 6;
		return priority;
	}

	public static Plan plan(Draft draft, List<Template> templates, Terrain terrain, int maxCells) {
		RoutePlanner initial = new RoutePlanner(draft, templates, terrain, maxCells);
		Plan base = initial.build();
		if (initial.extensions.isEmpty()) return base;

		// Replan the complete route because extending the first endpoint
		// can move every pier. Keep the submitted control points unchanged.
		var points = new ArrayList<>(draft.points());
		initial.extensions.entrySet().stream().sorted(Map.Entry.<Integer, Issue>comparingByKey().reversed()).forEach(entry -> {
			int index = entry.getKey();
			Issue note = entry.getValue();
			Point old = points.get(index);
			if (initial.inserted.contains(index)) {
				points.add(index == 0 ? 0 : points.size(), new Point(note.pos(), false, true, ""));
			} else points.set(index, new Point(note.pos(), old.station(), old.xFirst(), old.junction()));
		});
		var proposed = new Draft(draft.title(), draft.preset(), draft.width(), points, draft.choices(), draft.names());
		Plan extended = new RoutePlanner(proposed, templates, terrain, maxCells).build();
		List<Issue> issues = new ArrayList<>(initial.extensions.values());
		issues.addAll(extended.issues());
		List<Cell> cells = new ArrayList<>(extended.cells().size());
		for (Cell cell : extended.cells()) {
			Cell old = initial.out.targets.get(cell.pos());
			if (old != null && old.state() == cell.state()) cells.add(cell);
			else cells.add(new Cell(cell.pos(), cell.state(), "延伸 · " + cell.source(), true, cell.pier()));
		}
		Map<String, Integer> difference = new TreeMap<>();
		price(base, -1, difference);
		price(extended, 1, difference);
		difference.values().removeIf(n -> n == 0);
		return new Plan(cells, issues, extended.filters(), base.centers(), extended.supports(), extended.junctions(), difference,
				extended.stationStops());
	}

	private static void price(Plan plan, int sign, Map<String, Integer> result) {
		for (Cell c : plan.cells()) {
			if (c.state().isAir()) continue;
			result.merge(Registries.ITEM.getId(Material.item(c.state())).toString(), sign * Material.count(c.state()), Integer::sum);
			Material.extra(c.state()).forEach((item, n) -> result.merge(Registries.ITEM.getId(item).toString(), n * sign, Integer::sum));
		}
		result.merge("minecraft:name_tag", 23 * plan.filters().size() * sign, Integer::sum);
	}

	void suggest(BlockPos target, boolean first, int distance, boolean bend) {
		int index = first ? 0 : draft.points().size() - 1;
		boolean ramp = draft.points().get(index).pos().getY() != target.getY();
		if (ramp || bend) inserted.add(index);
		String reason = (first ? "起点" : "终点") + "桥端悬空，建议延至 " + target.toShortString()
				+ "（+" + distance + " 格），" + (ramp ? "保留原端点加接坡道，" : bend ? "保留原端点加接弯桥，" : "") + "确认后重新核算";
		extensions.put(index, new Issue(target, reason, true));
		out.error(target, reason);
	}

	Piece part(Kind k) {
		return parts.get(k);
	}

	void bridge(Piece piece, BlockPos origin, BlockRotation rotation) {
		spans.computeIfAbsent(piece, Bridge::new).place(out, origin, rotation);
	}

	private Plan build() {
		List<Point> points = draft.points();
		if (points.size() < 2) {
			out.error(points.isEmpty() ? BlockPos.ORIGIN : points.get(0).pos(), "至少需要起点和终点");
			return out.finish();
		}
		for (int i = 0; i < points.size(); i++) {
			Point p = points.get(i);
			BlockPos a = p.pos();
			if (p.station()) stations.add(a);
			if (p.junction() != null && !p.junction().isEmpty()) names.put(a, p.junction().strip());
			if (i + 1 == points.size()) break;
			BlockPos b = points.get(i + 1).pos();
			if (a.getX() != b.getX() && a.getZ() != b.getZ()) {
				int dx = Math.abs(b.getX() - a.getX()), dz = Math.abs(b.getZ() - a.getZ());
				int y = (dx >= dz) == p.xFirst() ? b.getY() : a.getY();
				BlockPos bend = p.xFirst() ? new BlockPos(b.getX(), y, a.getZ()) : new BlockPos(a.getX(), y, b.getZ());
				addLeg(a, bend);
				addLeg(bend, b);
			} else addLeg(a, b);
		}
		for (var pair : links.entrySet()) {
			BlockPos p = pair.getKey();
			var directions = pair.getValue();
			directions.addAll(out.terrain.connections(p, width));
			if (names.containsKey(p)) directions.addAll(Piece.SIDES);
			if (stations.contains(p)) {
				if (directions.size() == 1) directions.add(directions.iterator().next().getOpposite());
				if (!straight(directions)) out.error(p, "站区必须在直道，请移动站点或路口");
				else fixed(p, directions, Kind.STATION);
			} else if (directions.size() >= 3) fixed(p, directions, directions.size() == 3 ? Kind.TEE : Kind.JUNCTION);
			else if (directions.size() == 2 && !straight(directions)) {
				fixed(p, directions, bridgeAt(p) ? Kind.BRIDGE_CORNER : Kind.CORNER);
			}
		}
		Span span = new Span(this);
		for (int i = 0; i < legs.size(); i++) {
			Leg leg = legs.get(i);
			int start = 0, end = leg.run;
			while (start <= end && reserved.contains(leg.a.offset(leg.dir, start))) start++;
			while (end >= start && reserved.contains(leg.b.offset(leg.dir, end - leg.run))) end--;
			// Adjacent legs share a block, not an interval. A rising leg
			// needs its low cell for the first unit of grade. Transfer that
			// cell from the preceding level run or uphill cap exactly once.
			boolean rising = leg.b.getY() > leg.a.getY();
			boolean nextRises = i + 1 < legs.size() && legs.get(i + 1).b.getY() > leg.b.getY();
			boolean previousRises = i > 0 && legs.get(i - 1).a.getY() < leg.a.getY();
			if (start == 0 && i > 0 && !rising && !previousRises) start++;
			if (end == leg.run && (nextRises || rising && i + 1 < legs.size())) end--;
			if (leg.a.getY() != leg.b.getY()) {
				span.slope(leg.a.offset(leg.dir, start), leg.dir, end - start + 1, leg.b.getY() - leg.a.getY(),
						end == leg.run, start == 0);
			} else {
				int run = start;
				for (int j = start; j <= end + 1; j++) {
					if (j <= end && !reserved.contains(leg.a.offset(leg.dir, j))) continue;
					if (run < j) span.flat(leg.a.offset(leg.dir, run), leg.dir, j - run,
							i == 0 && run == 0, i == legs.size() - 1 && j > leg.run);
					run = j + 1;
				}
			}
			for (int n = i == 0 ? 0 : 1; n <= leg.run; n++) {
				BlockPos base = leg.a.offset(leg.dir, n);
				BlockPos dest = n == leg.run ? leg.b : span.levels.getOrDefault(base, base);
				out.centers.add(dest);
				out.ground(dest);
				if (leg.a.getY() != leg.b.getY() && n > 0 && n < leg.run) {
					for (Direction old : out.terrain.connections(dest, width)) {
						if (old.getAxis() != leg.dir.getAxis() && !reserved.contains(dest)) {
							out.error(dest, "坡段同层接入须预留水平站区，请在此处增加平直控制点再接路口");
						}
					}
				}
			}
		}
		return out.finish();
	}

	private void addLeg(BlockPos a, BlockPos b) {
		long dx = (long)b.getX() - a.getX(), dz = (long)b.getZ() - a.getZ();
		long run = Math.abs(dx) + Math.abs(dz);
		if (run == 0) {
			out.error(a, "控制点重合或垂直，须留出坡道距离");
			return;
		}
		if (run + length > out.maxCells) throw new IllegalArgumentException("中心线过长，请拆分工程");
		length += (int)run;
		Direction d = dx == 0 ? (dz > 0 ? Direction.SOUTH : Direction.NORTH) : (dx > 0 ? Direction.EAST : Direction.WEST);
		Leg previous = legs.isEmpty() ? null : legs.get(legs.size() - 1);
		if (previous != null && previous.dir == d && previous.a.getY() == a.getY() && a.getY() == b.getY()) {
			legs.set(legs.size() - 1, new Leg(previous.a, b, d, previous.run + (int)run));
		} else legs.add(new Leg(a, b, d, (int)run));
		link(a, d);
		link(b, d.getOpposite());
		if (a.getY() == b.getY()) {
			for (int i = 1; i < run; i++) {
				BlockPos p = a.offset(d, i);
				link(p, d);
				link(p, d.getOpposite());
			}
		}
	}

	private void link(BlockPos p, Direction d) {
		links.computeIfAbsent(p, ignored -> EnumSet.noneOf(Direction.class)).add(d);
	}

	private static boolean straight(Set<Direction> directions) {
		return directions.size() == 2 && directions.contains(directions.iterator().next().getOpposite());
	}

	private void fixed(BlockPos at, EnumSet<Direction> directions, Kind kind) {
		if (kind == Kind.TEE || kind == Kind.JUNCTION) out.junctions.add(at);
		Piece piece = part(kind);
		if (piece == null && kind == Kind.TEE && width == 0 && part(Kind.JUNCTION) != null) {
			// No verified three-arm wiring. Preserve the complete four-arm machine.
			directions.addAll(Piece.SIDES);
			piece = part(Kind.JUNCTION);
			out.warn(at, "本套无铁路丁字机，保留完整四向机器和备用出口，通车前请确认行车方向");
		}
		if (piece == null && width > 0 && kind != Kind.STATION && part(Kind.STRAIGHT) != null && part(Kind.STRAIGHT).cuttable()) {
			iceIntersection(at, directions);
			return;
		}
		BlockRotation turn = piece == null ? null : piece.rotation(directions);
		if (piece != null && !piece.t.problem().isBlank()) {
			out.error(at, piece.t.name() + " · " + piece.t.problem());
			return;
		}
		if (turn == null || !piece.ports.stream().allMatch(piece::connects)) {
			String missing = switch (kind) {
				case STATION -> "车站";
				case BRIDGE_CORNER -> "弯桥";
				case CORNER -> "直角弯";
				case TEE -> "丁字口";
				default -> "四向路口";
			};
			out.error(at, "本套缺少有效的" + missing + "接口，请补充或校正模板");
			return;
		}
		if (piece.derived && part(Kind.STRAIGHT) == null) {
			out.error(at, "本套缺少推导所需的直道");
			return;
		}
		BlockPos origin = at.subtract(piece.center().rotate(turn));
		String problem = piece.passageProblem();
		if (problem != null) {
			out.error(at, piece.t.name() + " · " + problem);
			return;
		}
		if (kind == Kind.STATION) {
			var stops = piece.t.stops().stream().map(p -> origin.add(p.rotate(turn))).toList();
			if (width > 0 && stops.isEmpty()) stops = List.of(at);
			out.stationStops.put(at.asLong(), stops);
		}
		if (!reserved.add(at)) out.error(at, "固定结构重合，请移开控制点");
		for (Port port : piece.ports) {
			BlockPos end = origin.add(port.center().rotate(turn));
			Direction d = turn.rotate(port.outward());
			int n = Profile.projection(end, at, d);
			if (n < 0 || !at.offset(d, n).equals(end)) {
				out.error(at, "接口中心偏移或高差异常，须校正");
				return;
			}
			for (int i = 1; i <= n; i++) {
				if (!reserved.add(at.offset(d, i))) {
					out.error(at.offset(d, i), "站区、弯道或路口重叠，请沿反向至少移动 " + (n - i + 1) + " 格");
					break;
				}
			}
		}
		if (kind == Kind.BRIDGE_CORNER) {
			bridge(piece, origin, turn);
			return;
		}
		String name = piece.t.name();
		boolean derived = piece.derived || piece.t.kind() != kind;
		for (var pair : piece.blocks.entrySet()) {
			BlockPos p = origin.add(pair.getKey().rotate(turn));
			BlockState state = StateRotation.rotate(pair.getValue(), turn);
			if (kind == Kind.JUNCTION || kind == Kind.TEE) {
				// Lower rails in the redstone machine are internal, not headroom for players.
				if (p.getY() < at.getY()) {
					out.put(p, state, name, derived, false);
					continue;
				}
			}
			out.rail(p, state, name, derived);
			if (piece.navigableIce(pair.getKey())) out.clear(p, name, derived, 3);
		}
		if (derived) out.warn(at, name + " · 套内补齐，通车前请实测净空和走向");
		if ((kind == Kind.JUNCTION || kind == Kind.TEE) && width == 0) {
			String label = names.getOrDefault(at, draft.names().getOrDefault(at.asLong(), "")).strip();
			if (label.isEmpty()) out.error(at, "路口未命名，请选中此处填写地名");
			else if (!junctions.add(label)) out.warn(at, "路口重名，同一张行车牌会匹配多个路口");
			Map<BlockPos,String> filters = piece.t.filters();
			if (filters.size() == 12) {
				for (var f : filters.entrySet()) out.filters.add(new Filter(origin.add(f.getKey().rotate(turn)), label + f.getValue()));
			} else out.warn(at, "非标准路口，需人工按原机接线、装填并逐入口试车");
		}
		if (kind == Kind.STATION && piece.t.machine()) out.warn(at, "保留站内整机，通车前请检查发车按钮及红石时序");
	}

	private void iceIntersection(BlockPos at, Set<Direction> directions) {
		Piece straight = part(Kind.STRAIGHT);
		BlockState ice = straight.blocks.values().stream().filter(Piece::ice).findFirst().orElse(null);
		BlockState rail = straight.blocks.values().stream().filter(s -> s.isOf(Blocks.SMOOTH_STONE)).findFirst().orElse(null);
		if (ice == null || rail == null) {
			out.error(at, "无可推导的冰面及护栏，须补充转角或路口模板");
			return;
		}
		int radius = width / 2 + 1;
		reserved.add(at);
		for (Direction d : directions) for (int i = 1; i <= radius; i++) reserved.add(at.offset(d, i));
		String source = straight.t.name();
		for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
			BlockPos p = at.add(x, 0, z);
			boolean edge = x == -radius && !directions.contains(Direction.WEST) || x == radius && !directions.contains(Direction.EAST)
					|| z == -radius && !directions.contains(Direction.NORTH) || z == radius && !directions.contains(Direction.SOUTH)
					|| Math.abs(x) == radius && Math.abs(z) == radius;
			if (edge) out.put(p.up(), rail, source, true, false);
			else {
				out.put(p, ice, source, true, false);
				out.clear(p, source, true, 3);
			}
		}
	}
}
