package zongheng.modid.plan;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

/** A low-to-high sequence. One rising rail belongs to the lower of its two levels. */
final class Grade {
	record Slice(Profile profile, int index, String original) {}

	private final RoutePlanner plan;
	private final BlockPos low;
	private final Direction dir;
	private final int run, rise;
	// Unassigned slices are level road, including the high cap when this leg owns it.
	final Slice[] slices;
	final BlockPos[] axis;

	Grade(RoutePlanner plan, BlockPos low, Direction dir, int length, int rise, boolean cap) {
		this.plan = plan;
		this.low = low;
		this.dir = dir;
		this.run = length - (cap ? 1 : 0);
		this.rise = rise;
		slices = new Slice[length];
		axis = new BlockPos[length];
	}

	void whole(Profile p) {
		int begin = (axis.length - p.length) / 2;
		String source = p.source(low.offset(dir,begin), dir, 0, p.length);
		for (int i = 0; i < p.length; i++) slices[begin + i] = new Slice(p, i, source);
		measure();
	}

	private void measure() {
		int y = 0;
		for (int i = 0; i < axis.length; i++) {
			axis[i] = low.offset(dir,i).up(y);
			Slice slice = slices[i];
			if (slice != null && climbs(slice.profile,slice.index)) y++;
		}
	}

	private static boolean climbs(Profile p, int i) {
		return i + 1 < p.length && p.axis[i+1].getY() > p.axis[i].getY();
	}

	boolean fit(List<Profile> slopes, boolean shareLow, String missing) {
		var units = new TreeMap<Integer, List<Unit>>();
		Profile intact = null;
		int shortest = Integer.MAX_VALUE;
		for (Profile p : slopes) {
			if (p.steps.isEmpty()) continue;
			if (p.steps.size() == rise && p.length <= axis.length && p.piece.t.grade() == 0
					&& (intact == null || p.length == axis.length && intact.length != axis.length)) intact = p;
			if (!p.piece.cuttable()) continue;
			shortest = Math.min(shortest, p.pitch);
			Unit unit = unit(p);
			if (unit != null) units.computeIfAbsent(p.pitch, k -> new ArrayList<>()).add(unit);
		}
		// The adjacent grade may already have supplied the first level rail.
		// Never borrow a rising rail: a single block cannot climb both ways.
		int shared = shareLow && run >= rise ? 1 : 0;
		int distance = run + shared;
		Integer tight = units.floorKey(distance / rise);
		if (intact != null && (tight == null || intact.length == axis.length || plan.strategy.equals("MINIMAL"))
				&& (!plan.hasPreference(intact.piece.t.kind()) || plan.preferred(intact.piece) || tight == null)) {
			whole(intact);
			return true;
		}
		if (tight == null) {
			if (shortest != Integer.MAX_VALUE && (long)shortest * rise > distance) {
				long need = (long)shortest * rise;
				plan.out.error(low, "高差 " + rise + " 格须 " + need + " 格坡道，还差 " + (need - distance) + " 格，请移动控制点");
			} else if (!slopes.isEmpty()) {
				Profile p = slopes.get(0);
				plan.out.error(low, "坡道含整机或禁切区，请按原件 " + p.length + " 格、高差 " + p.steps.size() + " 格安排");
			} else plan.out.error(low, missing);
			return false;
		}

		// Bracket the requested pitch with real, usable templates. A preferred
		// template can lead if it fits; a fixed choice already limits the catalog.
		for (var entry : units.headMap(tight,true).entrySet()) {
			if (entry.getValue().stream().anyMatch(u -> plan.preferred(u.profile.piece))) {
				tight = entry.getKey();
				break;
			}
		}
		Integer wider = units.higherKey(distance / rise);
		int loose = wider == null ? tight : wider;
		int count = loose == tight ? 0 : (distance - tight * rise) / (loose - tight);
		int padding = distance - tight * rise - count * (loose - tight);
		// Distribute both longer units and any extra level intervals by cumulative
		// distance. There is no rounding drift, even for long, very gentle grades.
		for (int n = 0; n < rise; n++) {
			int before = (int)(((long)n * count + rise - 1) / rise);
			int after = (int)(((long)(n+1) * count + rise - 1) / rise);
			int pitch = before == after ? tight : loose;
			int pad = (int)((2L*n+1) * padding / (2L*rise));
			if (shared == 1 && padding > 0) pad = Math.max(1,pad);
			int start = n * tight + before * (loose - tight) + pad - shared;
			Unit unit = choose(units.get(pitch), start, n);
			for (int j = Math.max(0,-start); j < pitch; j++) slices[start + j] = new Slice(unit.profile, unit.indices[j], null);
		}
		measure();
		return true;
	}

	private record Unit(Profile profile, int[] indices) {}

	// Retain the measured rise and only repeat a level slice to make up a
	// specified pitch. In particular, the bundled 1:4 drawing has a 3-cell repeat.
	private Unit unit(Profile p) {
		int flat = -1;
		for (int i = 0; i < p.length; i++) {
			if (!climbs(p,i) && p.permits(i,1)) {
				flat = i;
				break;
			}
		}
		Unit best = null;
		int penalty = Integer.MAX_VALUE;
		for (int step : p.steps) {
			if (!p.permits(step,1)) continue;
			int[] indices = new int[p.pitch];
			int repeats = 0;
			boolean valid = true;
			plan.work(p.pitch);
			for (int i = p.pitch - 1; i >= 0; i--) {
				int at = step - (p.pitch - 1 - i);
				if (at < 0 || repeats > 0 || at != step && (climbs(p,at) || !p.permits(at,1))) {
					at = flat;
					repeats++;
				}
				if (at < 0) {
					valid = false;
					break;
				}
				indices[i] = at;
			}
			if (!valid) continue;
			int cost = missingSupplies(p,indices) * (p.pitch+1) + repeats;
			if (cost < penalty) {
				best = new Unit(p, indices);
				penalty = cost;
				if (cost == 0) break;
			}
		}
		return best;
	}

	// Inspect just the retained slices. A lever on the next, discarded
	// roadbed can power the last rise in the original drawing.
	private int missingSupplies(Profile p, int[] indices) {
		Layout sample = new Layout((x,z) -> Terrain.UNKNOWN, plan.out.maxCells);
		Direction forward = p.exit.outward();
		for (int i = 0; i < indices.length; i++) {
			var at = BlockPos.ORIGIN.offset(forward,i);
			plan.work(p.slices.get(indices[i]).size());
			for (var entry : p.slices.get(indices[i])) {
				sample.put(at.add(entry.getKey().subtract(p.axis[indices[i]])),entry.getValue(),"",false,false);
			}
		}
		int missing = 0;
		for (int lane : new int[]{-1,1}) {
			boolean powered = false;
			boolean supplied = false;
			for (int i = 0; i < indices.length; i++) {
				BlockPos rail = BlockPos.ORIGIN.offset(forward,i).offset(forward.rotateYClockwise(),lane);
				if (!sample.targets.get(rail).state().isOf(net.minecraft.block.Blocks.POWERED_RAIL)) continue;
				powered = true;
				if (TrackSafety.direct(sample,rail)) supplied = true;
			}
			if (powered && !supplied) missing++;
		}
		return missing;
	}

	private Unit choose(List<Unit> options, int start, int height) {
		if (options.size() == 1) return options.get(0);
		return options.stream().min(Comparator.comparingInt((Unit u) -> plan.preferred(u.profile.piece) ? 0 : 1)
				.thenComparingLong(u -> cost(u, low.offset(dir,start).up(height)))).orElseThrow();
	}

	private long cost(Unit unit, BlockPos at) {
		long cost = 0;
		Profile p = unit.profile;
		var rotation = Piece.turn(p.exit.outward(), dir);
		for (int i = 0; i < unit.indices.length; i++) {
			int index = unit.indices[i];
			switch (plan.strategy) {
				case "ECONOMY" -> cost += p.quantities[index+1] - p.quantities[index];
				case "MINIMAL" -> cost += p.slices.get(index).size();
				case "CLEARANCE" -> {
					plan.work(p.slices.get(index).size());
					for (var e : p.slices.get(index))
						cost += plan.clearance(at.offset(dir,i).add(e.getKey().subtract(p.axis[index]).rotate(rotation)));
				}
			}
		}
		return cost;
	}
}
