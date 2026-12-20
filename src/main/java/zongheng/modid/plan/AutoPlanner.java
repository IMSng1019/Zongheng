package zongheng.modid.plan;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.template.Template;

import java.util.*;

/**
 * Bounded corridor search over a frozen survey. Each user point is mandatory.
 * Approximate costs shortlist paths, never authorize construction. Only complete
 * layouts checked by the ordinary planner can enter the final comparison.
 */
public final class AutoPlanner {
	public record Choice(String goal, Draft draft, int length, int materials, int clearance,
			int grade, int rise, int bridge, int tunnel) {}

	private enum Goal {
		BALANCED("综合推荐", "ORIGINAL"), SHORTEST("最短距离", "ORIGINAL"), MATERIAL("最少材料", "ECONOMY"),
		DIG("最少挖掘", "CLEARANCE"), GRADE("最平缓坡度", "GENTLE");

		final String label, strategy;

		Goal(String label, String strategy) {
			this.label = label;
			this.strategy = strategy;
		}

		long score(int run, int materials, int clearance, int grade, int rise) {
			return switch (this) {
				case SHORTEST -> run;
				case MATERIAL -> materials;
				case DIG -> clearance;
				case GRADE -> 100_000L * grade + rise;
				case BALANCED -> 4L * run + materials + 9L * clearance + 36L * grade + 6L * rise;
			};
		}

		long score(Choice c) {
			return score(c.length(), c.materials(), c.clearance(), c.grade(), c.rise());
		}
	}

	// Intermediate points only. The endpoint is supplied by the original draft.
	private record Path(List<BlockPos> via, int distance, int items, int dig, int grade, int rise, int conflicts) {
		long rank(Goal goal) {
			return 100_000_000L * conflicts + goal.score(distance, items, dig, grade, rise);
		}
	}

	private final Draft draft;
	private final Map<String,List<Template>> sets;
	private final Terrain terrain;
	private final int maxCells, maxLength, radius;
	private final List<List<Path>> legs = new ArrayList<>();
	private final Set<BlockPos> anchors = new HashSet<>();
	private final Map<Draft,Choice> valid = new LinkedHashMap<>();
	private String problem = "请增加沿线勘察范围或调整必经点";

	private AutoPlanner(Draft draft, Map<String,List<Template>> sets, Terrain terrain, int maxCells, int maxLength) {
		this.draft = draft;
		this.sets = sets;
		this.terrain = terrain;
		this.maxCells = maxCells;
		this.maxLength = maxLength;
		radius = draft.width() == 0 ? 2 : draft.width() / 2 + 1;
		var seen=new HashSet<BlockPos>();
		for (var p : draft.points()) if (!seen.add(p.pos())) anchors.add(p.pos());
		for (long key:draft.names().keySet()) anchors.add(BlockPos.fromLong(key));
	}

	public static List<Choice> search(Draft draft, Map<String,List<Template>> sets, Terrain terrain,
			int maxCells, int maxLength) {
		if (draft.points().size() < 2 || draft.points().size() > 256) throw new IllegalArgumentException("智能选线需要 2 至 256 个控制点");
		if (draft.width() != 0 && draft.width() != 5 && draft.width() != 7) throw new IllegalArgumentException("道路规格无效");
		draft.validateBranches();
		if (!sets.keySet().containsAll(draft.presets())) throw new IllegalArgumentException("缺少分段套装版本");
		if (length(draft) > maxLength) throw new IllegalArgumentException("线路过长，请分段规划");
		return new AutoPlanner(draft, sets, terrain, maxCells, maxLength).compare();
	}

	private static long length(Draft d) {
		long total = 0;
		for (int i = 1; i < d.points().size(); i++) {
			if (d.points().get(i).branchStart()) continue;
			total += d.points().get(i-1).pos().getManhattanDistance(d.points().get(i).pos());
		}
		return total;
	}

	private List<Choice> compare() {
		int length = (int)length(draft);
		int stride = Math.max(1, length / 1600);
		for (int i = 0; i+1 < draft.points().size(); i++) {
			// Retain the original indices for mandatory points and segment presets.
			legs.add(draft.points().get(i+1).branchStart() ? List.of() : options(i, stride, length > 3000));
		}
		Set<Draft> candidates = new LinkedHashSet<>();
		candidates.add(draft);
		if (draft.points().stream().anyMatch(p -> p.pos().getY() != draft.points().get(0).pos().getY())) {
			var mild = new LinkedHashMap<>(draft.choices());
			mild.put("@strategy",Goal.GRADE.strategy);
			candidates.add(new Draft(draft.title(),draft.preset(),draft.width(),draft.points(),Map.copyOf(mild),draft.names()));
		}
		// Include the cheapest candidate per objective before backups of any one.
		for (int rank = 0; rank < 4; rank++)
			for (var goal : Goal.values()) addCandidate(candidates, goal, rank);
		int left = length > 3000 ? 7 : 13;
		for (var candidate : candidates) {
			if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("智能选线已取消");
			if (left-- <= 0) break;
			try {
				check(candidate);
			} catch (IllegalArgumentException rejected) {
				if (candidate == draft) problem = rejected.getMessage();
			}
		}
		if (valid.isEmpty()) throw new IllegalArgumentException("采样范围内没有通过规划检查的路线 · " + problem);
		List<Choice> results = new ArrayList<>();
		for (var goal : Goal.values()) {
			var best = valid.values().stream().min(Comparator.<Choice>comparingLong(goal::score)
					// Avoid changing the template strategy on an already optimal alignment.
					.thenComparingInt(c -> c.draft().equals(draft) && (goal != Goal.GRADE || c.rise()==0) ? 0 : 1)
					.thenComparingInt(c -> goal.strategy.equals(c.draft().choices().getOrDefault("@strategy","ORIGINAL")) ? 0 : 1)
					.thenComparingLong(Goal.BALANCED::score))
					.orElseThrow();
			results.add(new Choice(goal.label, best.draft(), best.length(), best.materials(), best.clearance(),
					best.grade(), best.rise(), best.bridge(), best.tunnel()));
		}
		return List.copyOf(results);
	}

	private void addCandidate(Set<Draft> candidates, Goal goal, int rank) {
		List<Point> points = new ArrayList<>();
		Map<String,String> choices = new LinkedHashMap<>(draft.choices());
		choices.keySet().removeIf(k -> k.startsWith("@segment."));
		if (!goal.strategy.equals("ORIGINAL") || choices.containsKey("@strategy")) choices.put("@strategy",goal.strategy);
		for (int i = 0; i < legs.size(); i++) {
			var options = legs.get(i);
			int from = points.size();
			points.add(draft.points().get(i));
			if (points.size() >= 256) return;
			if (options.isEmpty()) continue;
			options.sort(Comparator.comparingLong((Path p) -> p.rank(goal)).thenComparingLong(p -> p.rank(Goal.BALANCED)));
			Path path = rank < options.size() && options.get(rank).conflicts == 0 ? options.get(rank) : options.get(0);
			if (!implicitElbow(i,path.via()))
				for (var pos : path.via()) points.add(new Point(pos,false,true,""));
			if (points.size() >= 256) return;
			String preset = draft.segment(i);
			if (!draft.preset().equals(preset))
				for (int n = from; n < points.size(); n++) choices.put("@segment." + n,preset);
		}
		points.add(draft.points().get(draft.points().size()-1));
		var route = new Draft(draft.title(), draft.preset(), draft.width(), List.copyOf(points), Map.copyOf(choices), draft.names());
		if (length(route) <= maxLength) candidates.add(route);
	}

	// Keep an existing automatic bend editable. A new explicit point is necessary
	// only for an alternate alignment or a different height at the elbow.
	private boolean implicitElbow(int i, List<BlockPos> via) {
		if (via.size()!=1) return false;
		var from = draft.points().get(i);
		var a = from.pos();
		var b = draft.points().get(i+1).pos();
		int y = (Math.abs(b.getX()-a.getX()) >= Math.abs(b.getZ()-a.getZ())) == from.xFirst() ? b.getY() : a.getY();
		var elbow = from.xFirst() ? new BlockPos(b.getX(),y,a.getZ()) : new BlockPos(a.getX(),y,b.getZ());
		return via.get(0).equals(elbow);
	}

	private void check(Draft candidate) {
		candidate.presets();
		var planner = RoutePlanner.prepare(candidate, sets, terrain, maxCells);
		planner.out.price = true;
		Plan plan = planner.build();
		for (var issue : plan.issues()) if (issue.blocking()) throw new IllegalArgumentException(issue.reason());
		if (plan.cells().isEmpty() || plan.centers().size() < 2) throw new IllegalArgumentException("空方案");
		int clearance = 0;
		var blocked=terrain.blockedCells(plan);
		for (var cell : plan.cells()) {
			BlockPos p = cell.pos();
			if (blocked.test(cell)) throw new IllegalArgumentException("经过保护区、已占用道路或边界 " + p.toShortString());
			if (terrain.ground(p.getX(),p.getZ()) == Terrain.UNKNOWN) throw new IllegalArgumentException("方案侧方待勘察 " + p.toShortString());
			if (terrain.solid(p)) clearance++;
		}
		for (var pos : plan.supports()) if (terrain.blocked(pos)) throw new IllegalArgumentException("墩底受保护");
		int rise = 0, grade = 0;
		// Peak absolute change over a rolling eight-block horizontal interval.
		var centers = plan.centers();
		var breaks = candidate.centerBreaks();
		for (int i = 1, start = 0; i < centers.size(); i++) {
			if (breaks.contains(i)) {
				start = i;
				continue;
			}
			int y = centers.get(i).getY();
			rise += Math.abs(y - centers.get(i-1).getY());
			grade = Math.max(grade, Math.abs(y - centers.get(Math.max(start,i-8)).getY()));
		}
		Layout bill = planner.out;
		valid.put(candidate,new Choice("", candidate, centers.size()-1-breaks.size(), bill.materials + 23 * plan.filters().size(),
				clearance, grade, rise, bill.bridgeItems, bill.tunnelItems));
	}

	private List<Path> options(int index, int stride, boolean longLine) {
		Point first = draft.points().get(index), last = draft.points().get(index+1);
		BlockPos a = first.pos(), b = last.pos();
		int dx = b.getX()-a.getX(), dz = b.getZ()-a.getZ(), dy = b.getY()-a.getY();
		int run = Math.abs(dx)+Math.abs(dz);
		if (run == 0) throw new IllegalArgumentException("必经点重合或垂直，请预留坡道空间");
		Set<List<BlockPos>> turns = new LinkedHashSet<>();
		if (dx != 0 && dz != 0) {
			// Compare both elbows and spread the climb between both legs when possible.
			for (boolean xFirst : new boolean[]{first.xFirst(), !first.xFirst()}) {
				int along = Math.abs(xFirst ? dx : dz);
				BlockPos elbow = a.add(xFirst ? dx : 0,0,xFirst ? 0 : dz);
				turns.add(List.of(elbow.up(along >= run-along ? dy : 0)));
				turns.add(List.of(elbow.up((int)Math.round((double)dy*along/run))));
				// Shift the long side inward without leaving the two surveyed corridors.
				int offset = longLine ? 6 : 12;
				if (along >= 10 && run-along >= offset+8) {
					var step = xFirst ? new BlockPos(0,0,Integer.signum(dz)*offset) : new BlockPos(Integer.signum(dx)*offset,0,0);
					turns.add(List.of(a.add(step),elbow.add(step).up(dy)));
				}
			}
		} else {
			turns.add(List.of());
			Direction dir = dx == 0 ? (dz > 0 ? Direction.SOUTH : Direction.NORTH) : (dx > 0 ? Direction.EAST : Direction.WEST);
			boolean openStart = index == 0 && !fixed(first);
			boolean openEnd = (index+2 == draft.points().size() || draft.points().get(index+2).branchStart()) && !fixed(last);
			int[] shifts = longLine ? new int[]{6,-6} : new int[]{8,-8,12,-12,14,-14};
			int start = fixed(first) ? 23 : 9, end = fixed(last) ? 23 : 9;
			if (dy == 0 && run >= 32) {
				addWeave(turns,a,dir,openStart ? 0 : start,run - (openEnd ? 0 : end),openEnd,shifts);
			}
			for (int shift : shifts) {
				var lateral = dir.rotateYClockwise();
				if (openStart && openEnd) {
					var enter = a.offset(lateral,shift);
					var leave = b.offset(lateral,shift);
					turns.add(List.of(enter,leave));
					if (dy != 0 && draft.width()==0) {
						int arm = Math.abs(shift);
						int share = (int)Math.round((double)dy * arm / (run + arm * 2));
						turns.add(List.of(enter.up(share),leave.up(-share)));
					}
				}
				// Keep a level straight approach at existing stations and junctions.
				if (run >= start+end+12) {
					var left = a.offset(dir,start);
					var right = b.offset(dir,-end);
					turns.add(List.of(left,left.offset(lateral,shift),right.offset(lateral,shift),right));
				}
			}
			// A modest vertical detour stays inside the survey's height band.
			if (draft.width() == 0 && dy == 0 && run >= 32) {
				int lead = Math.min(26,run/3);
				for (int height : new int[]{3,-3})
					turns.add(List.of(a.offset(dir,lead).up(height),b.offset(dir,-lead).up(height)));
			}
		}
		List<Path> scored = new ArrayList<>();
		for (var path : turns) scored.add(probe(a,b,path,stride));
		return scored;
	}

	private record Lane(int offset, long cost, Lane previous) {}

	// Find gaps between obstacles where there is room to move sideways. Dynamic
	// programming chooses a lane for each reach and accounts for the crossing
	// between them. The winner still needs exact connector and clearance checks.
	private void addWeave(Set<List<BlockPos>> paths, BlockPos origin, Direction dir, int start, int end, boolean openEnd, int[] shifts) {
		Direction side = dir.rotateYClockwise();
		List<Integer> pivots = new ArrayList<>();
		pivots.add(start);
		int last = -1;
		for (int n = start; n < end; n++) {
			BlockPos center = origin.offset(dir,n);
			boolean obstacle = false;
			for (int offset = -radius; !obstacle && offset <= radius; offset++) {
				BlockPos p = center.offset(side,offset);
				obstacle = terrain.ground(p.getX(),p.getZ()) >= p.getY()+2;
				for (int h = -1; !obstacle && h <= 3; h++) obstacle = terrain.blocked(p.up(h));
			}
			if (!obstacle) continue;
			int pivot = (last+n)/2;
			if (last >= 0 && n-last >= 14 && pivot-pivots.get(pivots.size()-1) >= 12 && end-pivot >= 12)
				pivots.add(pivot);
			last = n;
			if (pivots.size() > 120) return;
		}
		if (pivots.size() < 2) return;
		pivots.add(end);
		List<Lane> lanes = List.of(new Lane(0,0,null));
		for (int i = 1; i < pivots.size(); i++) {
			BlockPos entry = origin.offset(dir,pivots.get(i-1));
			BlockPos exit = origin.offset(dir,pivots.get(i));
			List<Lane> next = new ArrayList<>();
			for (int shift : shifts) {
				BlockPos from = entry.offset(side,shift), to = exit.offset(side,shift);
				Path along = probe(from,to,List.of(),1);
				if (along.conflicts() != 0) continue;
				Lane best = null;
				for (Lane old : lanes) {
					long score = old.cost + along.rank(Goal.BALANCED);
					if (old.offset != shift) {
						if (Math.abs(old.offset-shift)<8) continue;
						Path cross = probe(entry.offset(side,old.offset),from,List.of(),1);
						if (cross.conflicts() != 0) continue;
						score += cross.rank(Goal.BALANCED) + 40;
					}
					if (best == null || score < best.cost) best = new Lane(shift,score,old);
				}
				if (best != null) next.add(best);
			}
			if (next.isEmpty()) return;
			lanes = next;
		}
		Lane winner = lanes.stream().min(Comparator.comparingLong(l -> l.cost + 10L*Math.abs(l.offset))).orElseThrow();
		List<BlockPos> via = new ArrayList<>();
		int k = pivots.size()-1;
		if (!openEnd) via.add(origin.offset(dir,end));
		via.add(origin.offset(dir,end).offset(side,winner.offset));
		while (winner.previous != null) {
			BlockPos pivot = origin.offset(dir,pivots.get(--k));
			if (winner.offset != winner.previous.offset) {
				via.add(pivot.offset(side,winner.offset));
				if (k != 0 || start != 0) via.add(pivot.offset(side,winner.previous.offset));
			}
			winner = winner.previous;
		}
		Collections.reverse(via);
		paths.add(via);
	}

	private boolean fixed(Point p) {
		return anchors.contains(p.pos()) || p.station() || p.junction() != null && !p.junction().isEmpty();
	}

	private Path probe(BlockPos start, BlockPos end, List<BlockPos> via, int stride) {
		int distance = 0, rise = 0, dig = 0, extra = 0, grade = 0, conflicts = 0;
		for (int i = 0; i <= via.size(); i++) {
			BlockPos target = i == via.size() ? end : via.get(i);
			int dx = target.getX()-start.getX(), dz = target.getZ()-start.getZ();
			int run = Math.abs(dx)+Math.abs(dz);
			int dy = target.getY()-start.getY();
			distance += run;
			rise += Math.abs(dy);
			// Approximate space for level approaches. Actual connector sizes are
			// measured by the complete layout and govern feasibility.
			int ramp = Math.max(1,run - (i==0 ? 0 : 3) - (i==via.size() ? 0 : 3));
			grade = Math.max(grade, (8 * Math.abs(dy)+ramp-1) / ramp);
			int mx = Integer.signum(dx), mz = Integer.signum(dz);
			for (int n = 0; n < run; n += stride) {
				var center = start.add(mx*n,(int)Math.round((double)dy*n/run),mz*n);
				int ground = terrain.ground(center.getX(),center.getZ());
				if (ground == Terrain.UNKNOWN) {
					conflicts++;
					continue;
				}
				int span = Math.min(stride,run-n);
				if (draft.width()==0 && center.getY()-ground>2) extra += span * Math.min(64, 8 + center.getY()-ground);
				for (int side = -radius; side <= radius; side++) {
					var pos = center.add(-mz*side,0,mx*side);
					for (int h = draft.width()==0 ? -1 : 0; h <= (draft.width()==0 ? 2 : 3); h++) {
						BlockPos cell = pos.up(h);
						if (terrain.blocked(cell)) conflicts++;
						if (terrain.solid(cell)) dig += span;
					}
				}
			}
			start = target;
		}
		int items = distance * (draft.width()==0 ? 6 : draft.width()+2) + extra + 6 * via.size();
		return new Path(via,distance,items,dig,grade,rise,conflicts);
	}
}
