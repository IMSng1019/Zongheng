package zongheng.modid.server;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.Cell;
import zongheng.modid.template.Material;

import java.util.*;

/** Builds paths from approved physical cells, excluding confirmed breaks. */
final class RoadGeometry {
	record Vertex(double x, double y, double z) {}
	record Road(String id, List<Vertex> points) {}
	record Station(String id, String roadId, Vertex position) {}
	record Result(List<Road> roads, List<Station> stations) {}

	private final Project p;
	private final String prefix;
	private final Map<BlockPos, Set<BlockPos>> edges = new LinkedHashMap<>();
	private final Map<BlockPos, String> bindings = new HashMap<>();
	private final List<Road> roads = new ArrayList<>();
	private final List<Station> stations = new ArrayList<>();

	private RoadGeometry(Project project) {
		p = project;
		prefix = "zongheng:" + p.id + "/";
	}

	static Result build(Project project) {
		var g = new RoadGeometry(project);
		if (project.draft.width() == 0) g.rail();
		else g.ice();
		g.trace();
		g.bindStations();
		return new Result(List.copyOf(g.roads), List.copyOf(g.stations));
	}

	/** Verify the complete physical path before changing public status. */
	static void requirePassage(Project project) {
		var g=new RoadGeometry(project);
		var route=project.plan.centers();
		if (route.size()<2) throw new IllegalArgumentException("找不到可通行路线");
		if (project.draft.width()==0) g.rail();
		else g.ice();
		if (g.edges.isEmpty()) throw new IllegalArgumentException("未找到连续的轨道或冰面");
		var components=new HashMap<BlockPos,Integer>();
		int count=0;
		for (var start:g.edges.keySet()) {
			if (components.containsKey(start)) continue;
			count++;
			var queue=new ArrayDeque<BlockPos>();
			queue.add(start);
			while (!queue.isEmpty()) {
				var pos=queue.removeFirst();
				if (components.putIfAbsent(pos,count)!=null) continue;
				queue.addAll(g.edges.get(pos));
			}
		}
		// Both lanes at every terminus must reach the same components. The two
		// lanes are separate on simple roads and may join at a working switch.
		Set<Integer> expected=null;
		for (var ends:g.terminals()) {
			var reached=new HashSet<Integer>();
			for (var endpoint:ends) reached.add(components.get(endpoint));
			if (reached.contains(null) || expected!=null && !reached.equals(expected))
				throw new IllegalArgumentException("线路中断，请核对双线、坡度和站内轨道 "+ends.get(0).toShortString());
			expected=reached;
		}
		g.trace();
		g.bindStations();
		if (g.stations.size()!=project.draft.points().stream().filter(pt->pt.station()).count())
			throw new IllegalArgumentException("车站停靠点没有接入本线，请检查站内通道");
	}

	private List<List<BlockPos>> terminals() {
		var route=p.plan.centers();
		var breaks=p.draft.centerBreaks();
		if (breaks.isEmpty())
			return List.of(endpoints(route.get(0),route.get(1)),endpoints(route.get(route.size()-1),route.get(route.size()-2)));

		// A repeated center is a connection, not a free end. A branch can
		// even turn an old terminus into a corner without a track at its center.
		var counts=new HashMap<BlockPos,Integer>();
		for (var pos:route) counts.merge(pos,1,Integer::sum);
		var checks=new ArrayList<List<BlockPos>>();
		int start=0;
		for (int end=0;end<route.size();end++) {
			if (end+1<route.size() && !breaks.contains(end+1)) continue;
			if (end==start) throw new IllegalArgumentException("支线缺少可通行路段");
			int before=checks.size();
			if (counts.get(route.get(start))==1) checks.add(endpoints(route.get(start),route.get(start+1)));
			if (counts.get(route.get(end))==1) checks.add(endpoints(route.get(end),route.get(end-1)));
			if (before==checks.size()) {
				// A branch can also rejoin the network. Sample a straight run
				// rather than assuming its joint has a specific switch layout.
				int run=start,longest=0,mid=start;
				for (int i=start+1;i<=end;i++) {
					if (i<end && route.get(i).subtract(route.get(i-1)).equals(route.get(i+1).subtract(route.get(i)))) continue;
					if (i-run>longest) {
						longest=i-run;
						mid=(i+run)/2;
					}
					run=i;
				}
				checks.add(endpoints(route.get(mid),route.get(mid+1)));
			}
			start=end+1;
		}
		return checks;
	}

	private List<BlockPos> endpoints(BlockPos end,BlockPos adjacent) {
		if (p.draft.width()>0) return List.of(end);
		Direction side=end.getX()==adjacent.getX()?Direction.EAST:Direction.SOUTH;
		return List.of(end.offset(side),end.offset(side.getOpposite()));
	}

	private boolean brokenEquipment(BlockPos center,int radius,boolean station) {
		var source=new HashSet<String>();
		if (station) {
			for (var stop:p.plan.stationStops().getOrDefault(center.asLong(),List.of(center.east(),center.west(),center.north(),center.south()))) {
				Cell cell=p.index().get(stop.asLong());
				if (cell!=null) source.add(cell.source());
			}
		}
		for (long key:p.faults) {
			var pos=BlockPos.fromLong(key);
			if (Math.abs(pos.getX()-center.getX())>radius || Math.abs(pos.getZ()-center.getZ())>radius ||
					Math.abs(pos.getY()-center.getY())>12) continue;
			Cell cell=p.index().get(key);
			if (cell==null || station && !source.contains(cell.source())) continue;
			var s=cell.state();
			if (Material.machine(s) || s.hasBlockEntity() || s.isOf(Blocks.REDSTONE_BLOCK) ||
					s.getBlock() instanceof net.minecraft.block.ButtonBlock || s.isOf(Blocks.LEVER)) return true;
		}
		return false;
	}

	private boolean damaged(BlockPos pos) {
		long key = pos.asLong();
		return p.faults.contains(key) || p.removed.contains(key);
	}

	private boolean clear(BlockPos pos) {
		if (damaged(pos) || damaged(pos.up()) || damaged(pos.up(2))) return false;
		for (int i = 1; i <= 2; i++) {
			Cell cell = p.index().get(pos.up(i).asLong());
			if (cell != null && !cell.state().isAir()) return false;
		}
		return true;
	}

	private void edge(BlockPos a, BlockPos b) {
		edges.computeIfAbsent(a, k -> new LinkedHashSet<>()).add(b);
		edges.computeIfAbsent(b, k -> new LinkedHashSet<>()).add(a);
	}

	private void ice() {
		var centers = p.plan.centers();
		var breaks = p.draft.centerBreaks();
		for (int i = 1; i < centers.size(); i++) {
			if (breaks.contains(i)) continue;
			BlockPos a = centers.get(i - 1), b = centers.get(i);
			if (Math.abs(a.getY()-b.getY())>1 || Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ())!=1) continue;
			Direction dir = a.getX() == b.getX() ? Direction.EAST : Direction.SOUTH;
			if (iceRow(a, dir) && iceRow(b, dir)) edge(a, b);
		}
	}

	private boolean iceRow(BlockPos center, Direction across) {
		for (int i = -p.draft.width() / 2; i <= p.draft.width() / 2; i++) {
			BlockPos pos = center.offset(across, i);
			var cell = p.index().get(pos.asLong());
			if (cell == null || !clear(pos) || damaged(pos.up(3))) return false;
			BlockState s = cell.state();
			if (!s.isOf(Blocks.BLUE_ICE) && !s.isOf(Blocks.ICE) && !s.isOf(Blocks.PACKED_ICE)) return false;
		}
		return true;
	}

	private void rail() {
		Map<BlockPos, RailShape> tracks = new LinkedHashMap<>();
		Set<BlockPos> switches = new HashSet<>(), machinery = new HashSet<>();
		for (BlockPos c : p.plan.junctions()) {
			boolean broken = brokenEquipment(c,12,false);
			for (var filter : p.plan.filters()) {
				if (filter.pos().getSquaredDistance(c) <= 150 && damaged(filter.pos())) broken = true;
			}
			for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
				BlockPos pos = c.add(x, 0, z);
				if (broken) machinery.add(pos);
				else switches.add(pos);
			}
		}
		for (Cell cell : p.plan.cells()) {
			BlockPos pos = cell.pos();
			if (!(cell.state().getBlock() instanceof AbstractRailBlock rail) || !clear(pos) ||
					damaged(pos.down()) || machinery.contains(pos)) continue;
			// Components beneath the junction deck can themselves be powered rails.
			// Only passenger tracks reserve the full clearance in a junction plan.
			if (!p.plan.junctions().isEmpty() && (p.index().get(pos.up().asLong()) == null ||
					p.index().get(pos.up(2).asLong()) == null)) continue;
			RailShape shape = cell.state().get(rail.getShapeProperty());
			if (shape.isAscending() && damaged(pos.up(3))) continue;
			tracks.put(pos, shape);
		}
		for (var entry : tracks.entrySet()) {
			BlockPos a = entry.getKey();
			for (Direction d : List.of(Direction.SOUTH, Direction.EAST)) {
				int rise = height(entry.getValue(), d, switches.contains(a));
				if (rise < 0) continue;
				for (int offset = 0; offset <= 1; offset++) {
					BlockPos b = a.offset(d).up(rise - offset);
					var other = tracks.get(b);
					if (other != null && height(other, d.getOpposite(), switches.contains(b)) == offset) {
						edge(a, b);
						break;
					}
				}
			}
		}
	}

	/** Relative exit elevation, or -1 when this rail does not connect on that side. */
	private static int height(RailShape shape, Direction d, boolean junction) {
		if (shape.isAscending()) {
			Direction up = switch (shape) {
				case ASCENDING_NORTH -> Direction.NORTH;
				case ASCENDING_SOUTH -> Direction.SOUTH;
				case ASCENDING_EAST -> Direction.EAST;
				default -> Direction.WEST;
			};
			return up == d ? 1 : up.getOpposite() == d ? 0 : -1;
		}
		if (shape == RailShape.NORTH_SOUTH) return d.getAxis() == Direction.Axis.Z ? 0 : -1;
		if (shape == RailShape.EAST_WEST) return d.getAxis() == Direction.Axis.X ? 0 : -1;
		return junction || shape.asString().contains(d.asString()) ? 0 : -1;
	}

	private void trace() {
		var stops = new HashSet<BlockPos>();
		edges.forEach((pos, next) -> {
			if (next.size() != 2) stops.add(pos);
		});
		for (BlockPos start : new ArrayList<>(edges.keySet())) {
			if (stops.contains(start)) traceFrom(start, stops);
		}
		// Remaining components are cycles with no branch.
		for (BlockPos start : edges.keySet()) traceFrom(start, stops);
	}

	private void traceFrom(BlockPos start, Set<BlockPos> stops) {
		while (!edges.get(start).isEmpty()) {
			List<BlockPos> path = new ArrayList<>();
			BlockPos current = start;
			path.add(current);
			do {
				Set<BlockPos> arcs = edges.get(current);
				BlockPos next = arcs.iterator().next();
				arcs.remove(next);
				edges.get(next).remove(current);
				path.add(next);
				current = next;
			} while (!edges.get(current).isEmpty() && !stops.contains(current) && !current.equals(start));
			if (current.equals(start)) {
				int mid = path.size() / 2;
				emit(path.subList(0, mid + 1));
				emit(path.subList(mid, path.size()));
			} else emit(path);
		}
	}

	private Vertex vertex(BlockPos pos) {
		return new Vertex(pos.getX() + 0.5, pos.getY() + (p.draft.width() == 0 ? 0.125 : 1.0), pos.getZ() + 0.5);
	}

	private void emit(List<BlockPos> path) {
		String id = prefix + "road/" + Long.toUnsignedString(path.get(0).asLong(), 36) + "/" +
				Long.toUnsignedString(path.get(1).asLong(), 36);
		List<Vertex> points = new ArrayList<>();
		BlockPos lastStep = null;
		for (int i = 0; i < path.size(); i++) {
			BlockPos here = path.get(i);
			bindings.putIfAbsent(here, id);
			BlockPos step = i > 0 ? here.subtract(path.get(i - 1)) : null;
			if (step != null && step.equals(lastStep)) points.remove(points.size() - 1);
			points.add(vertex(here));
			lastStep = step;
		}
		roads.add(new Road(id, List.copyOf(points)));
	}

	private void bindStations() {
		var route = p.draft.points();
		int index = 0;
		for (int i = 0; i < route.size(); i++) {
			var control = route.get(i);
			if (!control.station()) continue;
			index++;
			BlockPos pos = control.pos();
			if (brokenEquipment(pos,32,true)) continue;
			var stops=p.plan.stationStops().getOrDefault(pos.asLong(),List.of());
			if (p.draft.width() == 0) {
				boolean outgoing = i + 1 < route.size() && !route.get(i+1).branchStart();
				var start = outgoing ? control : route.get(i - 1);
				BlockPos end = outgoing ? route.get(i + 1).pos() : pos;
				int dx = Integer.compare(end.getX(), start.pos().getX());
				int dz = Integer.compare(end.getZ(), start.pos().getZ());
				if (dx != 0 && dz != 0) {
					if (start.xFirst() == outgoing) dz = 0;
					else dx = 0;
				}
				// Use exactly the physical right-hand stopping lane of this route.
				pos = pos.add(-dz, 0, dx);
				if (!stops.isEmpty()) {
					BlockPos lane=pos;
					boolean ns=dx==0;
					pos=stops.stream().filter(s->ns?s.getX()==lane.getX():s.getZ()==lane.getZ())
						.min(Comparator.comparingDouble(lane::getSquaredDistance)).orElse(null);
					if (pos==null) continue;
				}
			} else if (!stops.isEmpty()) {
				pos=stops.get(0);
			}
			String roadId = bindings.get(pos);
			if (roadId != null) stations.add(new Station(prefix + "station/" + index, roadId, vertex(pos)));
		}
	}
}
