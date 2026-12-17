package zongheng.modid.plan;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Exact cover by length. Preserve separate variants for site-specific costs. */
final class Tiling {
	record Part(Profile profile, int from, int count, long penalty) {
		boolean cut() {
			return count != profile.length;
		}
	}

	private final RoutePlanner plan;
	private final List<Profile> choices;
	private final Map<Integer, Part> options = new TreeMap<>(Comparator.reverseOrder());
	private final Map<Profile, Filler> fillers;
	private final List<Part> terrainOptions = new ArrayList<>();
	private final BlockPos start;
	private final Direction dir;
	private int smaller, larger;

	Tiling(RoutePlanner plan, List<Profile> choices, Map<Profile, Filler> fillers, BlockPos start, Direction dir) {
		this.plan = plan;
		this.choices = choices;
		this.fillers = fillers;
		this.start = start;
		this.dir = dir;
	}

	List<Part> solve(int length) {
		for (Profile p : choices) if (p.length <= length) offer(p,0,p.length);
		List<Part> whole = search(length);
		if (!whole.isEmpty() && !plan.strategy.equals("ECONOMY")) return whole;
		for (var p : choices) {
			if (!p.piece.cuttable()) continue;
			Filler filler = fillers.computeIfAbsent(p, Filler::new);
			int limit = Math.min(length, p.length-1);
			for (int size = 1; size <= limit; size++) {
				int from = filler.first(size);
				if (from >= 0) offer(p,from,size);
			}
		}
		return search(length);
	}

	private void offer(Profile p, int from, int size) {
		boolean cut = size != p.length;
		long penalty = 1;
		if (plan.strategy.equals("ECONOMY")) {
			penalty += 1000L * (p.quantities[from+size] - p.quantities[from]) + (cut ? 10 : 0);
		} else if (plan.strategy.equals("MINIMAL")) {
			if (cut || p.piece.derived) {
				for (int i = from; i < from + size; i++) penalty += 1000L * p.slices.get(i).size();
			}
		} else {
			penalty += cut ? 100_000L * size + 20 : 0;
			if (cut && size > fillers.get(p).period) penalty += 50;
			if (p.piece.derived) penalty += 10L * size;
		}
		if (plan.hasPreference(p.piece.t.kind()) && !plan.preferred(p.piece)) penalty += 1_000_000L * size;
		if (choices.size() > 1 && p.piece.width == 0) {
			Filler check = fillers.computeIfAbsent(p,Filler::new);
			penalty += check.missingSupplies(from, from + size) * 10_000_000L * size;
		}
		var old = options.get(size);
		if (plan.strategy.equals("CLEARANCE") && !cut) terrainOptions.add(new Part(p,from,size,penalty));
		if (old == null || old.penalty > penalty) options.put(size, new Part(p,from,size,penalty));
	}

	private List<Part> search(int length) {
		if (options.isEmpty()) return List.of();
		boolean terrain = !terrainOptions.isEmpty() && terrainOptions.size() > 1;
		List<Part> items = new ArrayList<>(options.values());
		if (terrain) {
			items.removeIf(p -> !p.cut());
			items.addAll(terrainOptions);
			items.sort(Comparator.comparingInt(Part::count).reversed());
		}
		var candidates = items.toArray(Part[]::new);
		int limit = length + candidates[candidates.length - 1].count;
		Part[] best = new Part[limit+1];
		long[] cost = new long[limit+1];
		Arrays.fill(cost,Long.MAX_VALUE);
		cost[0] = 0;
		for (int n = 1; n <= limit; n++) {
			plan.work(candidates.length);
			for (Part part : candidates) {
				int rest = n - part.count;
				if (rest < 0 || cost[rest] == Long.MAX_VALUE) continue;
				long total = cost[rest] + part.penalty;
				if (total >= cost[n]) continue;
				if (terrain) {
					Profile profile = part.profile;
					plan.work(profile.piece.blocks.size());
					BlockPos origin = start.offset(dir,length - n);
					var turn = Piece.turn(profile.exit.outward(),dir);
					for (int i=0; i<part.count; i++) for (var e : profile.slices.get(part.from+i)) {
						BlockPos offset = e.getKey().subtract(profile.axis[part.from]).rotate(turn);
						total += 1_000L * plan.clearance(origin.add(offset));
					}
					if (total >= cost[n]) continue;
				}
				best[n] = part;
				cost[n] = total;
			}
			if (best[n] != null && n < length) smaller = n;
			if (best[n] != null && n >= length) {
				larger = n;
				break;
			}
		}
		if (best[length] == null) return List.of();
		List<Part> result = new ArrayList<>();
		for (int n = length; n > 0; n -= best[n].count) result.add(best[n]);
		return result;
	}

	String adjustment(int length) {
		String less = smaller > 0 ? "缩短 " + (length - smaller) + " 格或" : "";
		int next = choices.stream().mapToInt(p -> p.length).min().orElse(length);
		return less + "延长 " + ((larger == 0 ? next : larger) - length) + " 格";
	}
}
