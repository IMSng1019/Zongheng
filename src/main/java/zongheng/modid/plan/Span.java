package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.template.Kind;

import java.util.*;

final class Span {
	private final RoutePlanner plan;
	private final Layout out;
	private final EnumMap<Kind, Profile> profiles = new EnumMap<>(Kind.class);
	private final EnumMap<Kind, List<Profile>> alternatives = new EnumMap<>(Kind.class);
	private final EnumMap<Kind, String> invalid = new EnumMap<>(Kind.class);
	private final Map<Profile, Filler> cuts = new IdentityHashMap<>();
	final Map<BlockPos, BlockPos> levels = new HashMap<>();

	Span(RoutePlanner plan) {
		this.plan = plan;
		this.out = plan.out;
		for (Kind kind : List.of(Kind.STRAIGHT, Kind.FILLER, Kind.SLOPE, Kind.TUNNEL, Kind.SLOPE_TUNNEL, Kind.BRIDGE, Kind.BRIDGE_SLOPE)) {
			var choices = new ArrayList<Profile>();
			for (Piece p : plan.options(kind)) {
				if (p.ports.size() != 2) continue;
				try {
					choices.add(new Profile(p));
				} catch (IllegalArgumentException bad) {
					invalid.putIfAbsent(kind, p.t.name() + " · " + bad.getMessage());
				}
			}
			alternatives.put(kind,List.copyOf(choices));
			if (!choices.isEmpty()) profiles.put(kind,choices.get(0));
		}
	}

	private boolean tunnel(BlockPos p, Direction dir) {
		// Inspect the swept path rather than counting an overhead bridge
		// as rock, or overlooking an obstruction on only one side.
		int radius = Math.max(1, plan.width / 2);
		for (int side = -radius; side <= radius; side++) {
			BlockPos lane = p.offset(dir.rotateYClockwise(), side);
			if (out.ground(lane) < p.getY() + 2) continue;
			if (out.terrain.solid(lane.up()) && out.terrain.solid(lane.up(2))) return true;
		}
		return false;
	}

	private boolean gap(BlockPos p) {
		return plan.bridgeAt(p);
	}

	void flat(BlockPos at, Direction dir, int count, boolean first, boolean last) {
		for (int i = 0; i < count;) {
			BlockPos start = at.offset(dir, i);
			boolean bridge = gap(start);
			boolean rock = tunnel(start, dir);
			int j = i + 1;
			while (j < count) {
				BlockPos p = at.offset(dir, j);
				if (gap(p) != bridge || tunnel(p, dir) != rock) break;
				j++;
			}
			out.section = bridge ? Layout.Section.BRIDGE : rock ? Layout.Section.TUNNEL : Layout.Section.ROAD;
			if (bridge) {
				bridge(start, dir, j - i);
				if (i == 0 && first) suggest(start, dir.getOpposite(), true);
				if (j == count && last) suggest(at.offset(dir, j - 1), dir, false);
				if (i > 0) bank(start.offset(dir, -1), dir);
				if (j < count) bank(at.offset(dir, j), dir);
			} else road(start, dir, j - i, rock);
			out.section = Layout.Section.ROAD;
			i = j;
		}
	}

	private void bank(BlockPos p, Direction dir) {
		out.warn(p, "接岸点 · 复核两轨下方的地面支撑");
		for (int side : new int[]{-1, 1}) {
			BlockPos foot = p.offset(dir.rotateYClockwise(), side);
			int y = out.ground(foot);
			if (y < p.getY() - 9) {
				out.error(foot, "桥头一侧仍悬空，请前移接岸点");
			} else {
				out.supports.add(foot.withY(Math.min(foot.getY() - 2, y)));
				Profile straight = profiles.get(Kind.STRAIGHT);
				if (straight != null && y < foot.getY() - 2) {
					BlockState block = straight.piece.blocks.get(straight.axis[0].offset(
							straight.exit.outward().rotateYClockwise(), side).down());
					if (block == null || block.hasBlockEntity() || !straight.piece.cuttable()) {
						out.error(foot, "接岸基础不可安全延长，请移至平整地面");
						continue;
					}
					for (int layer = y + 1; layer <= foot.getY() - 2; layer++) {
						out.put(foot.withY(layer), StateRotation.rotate(block, Piece.turn(straight.exit.outward(), dir)),
								straight.piece.t.name() + " · 接岸基础", true, false);
					}
				}
			}
		}
	}

	private void suggest(BlockPos end, Direction dir, boolean first) {
		Profile bridge = profiles.get(Kind.BRIDGE);
		if (bridge == null) return;
		if (shore(end, dir, first, false, bridge.length)) return;
		if (plan.part(Kind.BRIDGE_CORNER) != null && (shore(end, dir.rotateYClockwise(), first, true, bridge.length)
				|| shore(end, dir.rotateYCounterclockwise(), first, true, bridge.length))) return;
		out.error(end, "沿线 128 格及两侧 32 格内未找到可靠岸线，请勘察或调整端点、高度");
	}

	private boolean shore(BlockPos end, Direction dir, boolean first, boolean bend, int spanLength) {
		Profile slope = profiles.get(Kind.SLOPE), ramp = profiles.get(Kind.BRIDGE_SLOPE);
		for (int i = 1; i <= (bend ? 32 : 128); i++) {
			BlockPos p = end.offset(dir, i);
			int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
			boolean dry = true;
			for (int lane : new int[]{-1, 0, 1}) {
				BlockPos rail = p.offset(dir.rotateYClockwise(), lane);
				int h = out.terrain.ground(rail.getX(), rail.getZ());
				if (h == Terrain.UNKNOWN) {
					if (!bend) out.warn(rail, "桥端延伸方向待勘察");
					return false;
				}
				dry &= !out.terrain.wet(rail.getX(), rail.getZ());
				min = Math.min(min, h);
				max = Math.max(max, h);
				for (int y = -1; y <= 2; y++) if (out.terrain.blocked(rail.up(y))) {
					out.warn(rail, "接岸方向遇到保护区、已有道路或世界边界，停止此方向延伸");
					return false;
				}
			}
			if (!dry || min < out.terrain.bottom() || max - min > 1) continue;
			if (min >= end.getY() - 2 && max < end.getY()) {
				if (bend && i < spanLength + 4) return false;
				plan.suggest(end, p, first, i, bend);
				return true;
			}
			if (bend) continue;
			int rise = min + 2 - end.getY();
			boolean approach = ramp != null && -rise == ramp.steps.size() && i == ramp.length;
			if (approach || slope != null && slope.piece.cuttable() && !slope.steps.isEmpty()
					&& Math.abs(rise) * slope.pitch <= i && Math.abs(rise) < 10) {
				plan.suggest(end, p.up(rise), first, i, false);
				return true;
			}
		}
		return false;
	}

	private void bridge(BlockPos start, Direction dir, int length) {
		Profile profile = alternatives.get(Kind.BRIDGE).stream()
				.filter(p -> p.length <= length && (length % p.length == 0 || p.piece.cuttable()))
				.findFirst().orElse(profiles.get(Kind.BRIDGE));
		if (profile == null) {
			out.error(start, invalid.getOrDefault(Kind.BRIDGE, "悬空路段缺少同套桥梁，请补充桥型"));
			return;
		}
		int whole = length / profile.length;
		if (whole == 0) {
			out.error(start, "本套桥跨还差 " + (profile.length - length) + " 格，请延长跨距或选择较短桥型");
			return;
		}
		BlockRotation turn = Piece.turn(profile.exit.outward(), dir);
		for (int i = 0; i < whole; i++) {
			BlockPos at = start.offset(dir, i * profile.length);
			BlockPos origin = at.subtract(profile.entry.center().rotate(turn));
			plan.bridge(profile.piece, origin, turn);
		}
		int remainder = length % profile.length;
		if (remainder == 0) return;
		if (!profile.piece.cuttable()) {
			out.error(start, "整桥不可裁切，还差 " + (profile.length - remainder) + " 格");
			return;
		}
		// Keep complete spans. Only the measured pier-free end section may
		// repeat as an approach. Never duplicate a foundation or cut a pier.
		int clear = 0;
		while (clear < profile.length && clear < 3) {
			int k = clear;
			if (profile.slices.get(k).stream().anyMatch(e -> e.getKey().getY() < profile.axis[k].getY() - 6)) break;
			clear++;
		}
		if (clear == 0 || !profile.permits(0, clear) || remainder % clear != 0 && !profile.permits(0, remainder % clear)) {
			out.error(start, "桥头无可重复的无墩端面，须补齐完整桥跨");
			return;
		}
		for (int n = 0; n < remainder; n++) {
			BlockPos p = start.offset(dir, length - remainder + n);
			profile.place(out, n % clear, p, dir, true, false);
		}
	}

	private void road(BlockPos at, Direction dir, int length, boolean rock) {
		Profile profile = profiles.get(Kind.STRAIGHT);
		boolean tube = rock && profiles.containsKey(Kind.TUNNEL);
		if (tube) profile = profiles.get(Kind.TUNNEL);
		if (profile == null && !plan.fixed(Kind.STRAIGHT)) profile = profiles.get(Kind.FILLER);
		if (profile == null || !profile.steps.isEmpty()) {
			out.error(at, invalid.getOrDefault(Kind.STRAIGHT, "本套没有同规格可用直道，请补充或校正接口"));
			return;
		}
		List<Profile> choices = new ArrayList<>(alternatives.get(tube ? Kind.TUNNEL : Kind.STRAIGHT));
		if (!tube) choices.addAll(alternatives.get(Kind.FILLER));
		choices.removeIf(p -> !p.steps.isEmpty());
		Tiling tiling = new Tiling(plan, choices, cuts, at, dir);
		var solution = tiling.solve(length);
		if (solution.isEmpty()) {
			out.error(at, profile.piece.t.name() + " 禁止裁切或没有满足净空的补段，当前长度 " + length +
					" 格，请指定补段或" + tiling.adjustment(length));
			return;
		}
		int n = 0;
		for (var step : solution) {
			var next = step.profile();
			String source = next.source(at.offset(dir,n),dir,step.from(),step.count());
			for (int i = 0; i < step.count(); i++) {
				BlockPos p = at.offset(dir, n++);
				next.place(out, step.from() + i, p, dir, step.cut(), false,source);
				if (rock && !tube) shell(p, dir, next, step.from() + i);
			}
		}
	}

	private void shell(BlockPos at, Direction dir, Profile body, int i) {
		Profile tube = profiles.get(Kind.TUNNEL);
		if (tube != null && tube.piece.cuttable() && tube.piece.t.locks().isEmpty() && tube.permits(i % tube.length, 1)) {
			tube.place(out, i % tube.length, at, dir, true, true);
			return;
		}
		// With no dedicated tunnel, use only solid materials from the
		// selected roadbed. Side posts and roof stay outside the swept volume.
		BlockState lining = body.piece.blocks.get(body.axis[i].offset(body.exit.outward().rotateYClockwise()).down());
		if (plan.width > 0) {
			lining = body.piece.blocks.values().stream().filter(s -> s.isOf(Blocks.SMOOTH_STONE)).findFirst().orElse(null);
		}
		if (lining == null || !(lining.isOf(Blocks.OAK_LOG) || lining.isOf(Blocks.SMOOTH_STONE) || lining.isOf(Blocks.STONE_BRICKS))) {
			out.error(at, "无法安全推导隧道外壳，请补充本套隧道");
			return;
		}
		String source = body.source(at,dir,i,1) + " · 推导隧道";
		int radius = Math.max(3, plan.width / 2 + 2);
		Direction side = dir.rotateYClockwise();
		for (int x = -radius; x <= radius; x++) {
			for (int y = Math.abs(x) == radius ? 0 : 4; y <= 4; y++) {
				out.put(at.offset(side, x).up(y), lining, source, true, false);
			}
		}
	}

	void slope(BlockPos start, Direction dir, int length, int delta, boolean lastFree, boolean firstFree) {
		boolean up = delta > 0;
		Direction ascending = up ? dir : dir.getOpposite();
		int rise = Math.abs(delta);
		BlockPos low = up ? start : start.offset(dir, length - 1).up(delta);
		boolean cap = up ? lastFree : firstFree;
		BlockPos high = low.offset(ascending, length - 1).up(rise);
		boolean bridgeEnd = gap(high) || gap(low);
		Profile slope = alternatives.get(Kind.SLOPE).stream().filter(p -> !p.steps.isEmpty())
				.filter(p -> p.piece.t.grade() == 0 && p.steps.size() == rise && p.length <= length ||
						p.piece.cuttable() && p.pitch * rise <= length - (cap ? 1 : 0))
				.min(Comparator.comparingInt((Profile p) -> bridgeEnd && p.pitch * rise == length - (cap ? 1 : 0) ? 0 : 1)
						.thenComparingInt(p -> plan.preferred(p.piece) ? 0 : 1)
						.thenComparingInt(p -> switch (plan.strategy) {
							case "MINIMAL" -> p.steps.size() == rise && p.length <= length ? 0 : p.piece.blocks.size() * p.pitch / p.length;
							case "ECONOMY" -> p.piece.materials * p.pitch / p.length;
							case "CLEARANCE" -> slopeClearance(p, low, ascending, length, rise);
							case "GENTLE" -> -p.pitch;
							default -> (p.steps.size() == rise && p.length <= length ? -1000 : 0) - p.pitch;
						})).orElse(profiles.get(Kind.SLOPE));
		Profile approach = profiles.get(Kind.BRIDGE_SLOPE);
		if (approach != null && rise == approach.steps.size() && length >= approach.length && gap(high)) {
			BlockRotation r = Piece.turn(approach.exit.outward(), ascending);
			plan.bridge(approach.piece, low.subtract(approach.entry.center().rotate(r)), r);
			for (int i = 0; i < approach.length; i++) {
				BlockPos p = low.offset(ascending, i);
				int height = approach.axis[i].getY() - approach.axis[0].getY();
				levels.put(p.withY(start.getY()), p.up(height));
			}
			if (length > approach.length) {
				BlockPos p = low.offset(ascending, approach.length).up(rise);
				flat(p, ascending, length - approach.length, false, up ? lastFree : firstFree);
				for (int i = approach.length; i < length; i++) {
					BlockPos dest = low.offset(ascending, i).up(rise);
					levels.put(dest.withY(start.getY()), dest);
				}
			}
			return;
		}
		Profile tube = profiles.get(Kind.SLOPE_TUNNEL);
		if (tube != null && tube.steps.size() == rise && tube.length <= length) {
			int begin = (length - tube.length) / 2;
			for (int i = 0; i < tube.length; i++) {
				BlockPos p = low.offset(ascending, begin + i).up(tube.axis[i].getY() - tube.axis[0].getY());
				if (tunnel(p, ascending)) {
					slope = tube;
					break;
				}
			}
		}
		if (plan.width > 0 && (slope == null || !slope.piece.t.iceLift())) {
			out.error(start, "本套没有验证过的冰道升降结构，请保持水平");
			return;
		}
		if (slope == null || slope.steps.isEmpty()) {
			out.error(start, invalid.getOrDefault(Kind.SLOPE, "本套缺少可用双线坡道"));
			return;
		}
		int pitch = slope.pitch;
		int need = pitch * rise;
		int available = length - (cap ? 1 : 0);
		boolean intact = rise == slope.steps.size() && slope.length <= length && slope.piece.t.grade() == 0;
		if (!intact && (need > available || length <= 0)) {
			out.error(start, "高差 " + rise + " 格须 " + need + " 格坡道，还差 " + (need - available) + " 格，请移动控制点");
			return;
		}
		if (!intact && !slope.piece.cuttable()) {
			out.error(start, "坡道含整机或禁切区，请按原件 " + slope.length + " 格、高差 " + slope.steps.size() + " 格安排");
			return;
		}
		int used = intact ? slope.length : need;
		int offset = (length - used) / 2;
		if (offset > 0) flat(low, ascending, offset, false, false);
		int height = 0;
		String original = intact ? slope.source(low.offset(ascending,offset),ascending,0,slope.length) : null;
		for (int i = 0; i < used; i++) {
			int slice;
			if (intact) {
				slice = i;
				height = slope.axis[i].getY() - slope.axis[0].getY();
			} else {
				slice = slopeSlice(slope,i);
			}
			BlockPos p = low.offset(ascending, offset + i).up(height);
			if (!intact && !slope.permits(slice, 1)) {
				out.error(p, "坡道截面与禁切区相交，请按原件长度铺设");
				return;
			}
			boolean lined = slope.piece.t.kind() == Kind.SLOPE_TUNNEL;
			boolean needsShell = tunnel(p, ascending) && !lined;
			if (needsShell || lined) out.section = Layout.Section.TUNNEL;
			slope.place(out, slice, p, ascending, !intact, false, intact ? original : slope.source(p,ascending,slice,1));
			if (needsShell) shell(p, ascending, slope, slice);
			out.section = Layout.Section.ROAD;
			levels.put(p.withY(start.getY()), p);
			if (!intact && (i + 1) % pitch == 0) height++;
		}
		int rest = length - offset - used;
		if (rest == 1 && gap(high) && cap) road(high, ascending, 1, false);
		else if (rest > 0) flat(low.offset(ascending, offset + used).up(rise), ascending, rest, false, false);
		for (int i = 0; i < length; i++) {
			BlockPos p = low.offset(ascending, i);
			levels.putIfAbsent(p.withY(start.getY()), i < offset ? p : p.up(rise));
		}
		if (gap(high) && !gap(low)) {
			out.section = Layout.Section.BRIDGE;
			bank(low, ascending);
			out.section = Layout.Section.ROAD;
		}
	}

	private int slopeClearance(Profile profile, BlockPos low, Direction dir, int length, int rise) {
		boolean intact = profile.steps.size() == rise && profile.length <= length;
		int size = intact ? profile.length : profile.pitch * rise;
		int offset = (length - size) / 2;
		long cost = 0;
		var turn = Piece.turn(profile.exit.outward(),dir);
		for (int i = 0; i < size; i++) {
			int index = intact ? i : slopeSlice(profile,i);
			int height = intact ? profile.axis[i].getY() - profile.axis[0].getY() : i / profile.pitch;
			BlockPos p = low.offset(dir, offset+i).up(height);
			plan.work(profile.slices.get(index).size());
			for (var e : profile.slices.get(index))
				cost += plan.clearance(p.add(e.getKey().subtract(profile.axis[index]).rotate(turn)));
		}
		return (int)Math.min(cost, Integer.MAX_VALUE);
	}

	private static int slopeSlice(Profile p, int i) {
		int step = p.steps.get((i / p.pitch) % p.steps.size());
		int before = p.pitch - 1 - i % p.pitch;
		int index = step - before;
		return before > 0 && (index < 0 || p.steps.contains(index)) ? 0 : index;
	}
}
