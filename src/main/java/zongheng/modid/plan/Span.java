package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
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

	private boolean gap(BlockPos p, Direction dir) {
		return plan.bridgeAt(p) || plan.bridgeAt(p.offset(dir.rotateYClockwise()))
				|| plan.bridgeAt(p.offset(dir.rotateYCounterclockwise()));
	}

	void flat(BlockPos at, Direction dir, int count, boolean first, boolean last) {
		BlockPos[] axis = new BlockPos[count];
		for (int i = 0; i < count; i++) axis[i] = at.offset(dir,i);
		build(axis, dir, null, first, last);
	}

	// Classify after measuring the assembled track. A grade can enter and leave
	// several bridges or tunnels, even when both of its endpoints are on land.
	private void build(BlockPos[] axis, Direction dir, Grade grade, boolean first, boolean last) {
		var sections = new Layout.Section[axis.length];
		for (int i = 0; i < axis.length; i++) {
			var slice = grade == null ? null : grade.slices[i];
			boolean lined = slice != null && slice.profile().piece.t.kind() == Kind.SLOPE_TUNNEL;
			sections[i] = lined || tunnel(axis[i],dir) ? Layout.Section.TUNNEL
					: gap(axis[i],dir) ? Layout.Section.BRIDGE : Layout.Section.ROAD;
		}
		for (int i = 0; i < axis.length;) {
			int end = i + 1;
			while (end < axis.length && sections[i] == sections[end]) end++;
			out.section = sections[i];
			boolean bridge = out.section == Layout.Section.BRIDGE;
			if (!bridge || grade != null) track(axis, dir, grade, i, end);
			if (bridge) {
				bridge(axis, dir, i, end, grade != null);
				if (i == 0 && first) suggest(axis[i], dir.getOpposite(), true);
				if (end == axis.length && last) suggest(axis[end - 1], dir, false);
				if (i > 0) bank(axis[i - 1], dir);
				if (end < axis.length) bank(axis[end], dir);
			}
			out.section = Layout.Section.ROAD;
			i = end;
		}
	}

	private void track(BlockPos[] axis, Direction dir, Grade grade, int start, int end) {
		boolean rock = out.section == Layout.Section.TUNNEL;
		for (int i = start; i < end;) {
			var slice = grade == null ? null : grade.slices[i];
			if (slice == null) {
				int j = i + 1;
				while (j < end && (grade == null || grade.slices[j] == null)) j++;
				road(axis[i], dir, j - i, rock);
				i = j;
				continue;
			}
			Profile p = slice.profile();
			String source = slice.original() == null ? p.source(axis[i],dir,slice.index(),1) : slice.original();
			p.place(out, slice.index(), axis[i], dir, slice.original() == null, false, source);
			if (rock && p.piece.t.kind() != Kind.SLOPE_TUNNEL) shell(axis[i], dir, p, slice.index());
			i++;
		}
	}

	private void bank(BlockPos p, Direction dir) {
		out.warn(p, "接岸点 · 复核两轨下方的地面支撑");
		for (int side : new int[]{-1, 1}) {
			BlockPos contact = p.offset(dir.rotateYClockwise(), side).down(2);
			if (out.ground(contact) < contact.getY()) {
				out.error(contact, "桥头一侧仍悬空，请前移接岸点");
			} else out.supports.add(contact);
		}
	}

	private void suggest(BlockPos end, Direction dir, boolean first) {
		Profile bridge = profiles.get(Kind.BRIDGE);
		if (bridge == null) return;
		if (shore(end, dir, first, false, bridge.length)) return;
		if (plan.part(Kind.BRIDGE_CORNER) != null && (shore(end, dir.rotateYClockwise(), first, true, bridge.length)
				|| shore(end, dir.rotateYCounterclockwise(), first, true, bridge.length))) return;
		if (out.terrain.wet(end.getX(), end.getZ()) || out.ground(end) < out.terrain.bottom()) {
			out.error(end, "沿线 128 格及两侧 32 格内未找到可靠岸线，请勘察或调整端点、高度");
		} else out.warn(end, "高架端点 · 保留设计标高，请复核桥下净空");
	}

	private boolean shore(BlockPos end, Direction dir, boolean first, boolean bend, int spanLength) {
		Profile ramp = profiles.get(Kind.BRIDGE_SLOPE);
		int pitch = alternatives.get(Kind.SLOPE).stream().filter(p -> p.piece.cuttable() && !p.steps.isEmpty())
				.mapToInt(p -> p.pitch).min().orElse(Integer.MAX_VALUE);
		int bed = out.bed(end);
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
			if (bend || min <= bed) continue;
			int rise = min + 2 - end.getY();
			boolean approach = ramp != null && -rise == ramp.steps.size() && i == ramp.length;
			if (approach || (long)Math.abs(rise) * pitch <= i) {
				plan.suggest(end, p.up(rise), first, i, false);
				return true;
			}
		}
		return false;
	}

	private void bridge(BlockPos[] axis, Direction dir, int from, int to, boolean graded) {
		int length = to - from;
		Profile profile = alternatives.get(Kind.BRIDGE).stream()
				.filter(p -> p.length <= length && (length % p.length == 0 || p.piece.cuttable()))
				.findFirst().orElse(profiles.get(Kind.BRIDGE));
		if (profile == null) {
			out.error(axis[from], invalid.getOrDefault(Kind.BRIDGE, "悬空路段缺少同套桥梁，请补充桥型"));
			return;
		}
		Bridge bridge = plan.bridge(profile.piece);
		for (int i = from; i < to; i += profile.length) {
			bridge.span(out, profile, axis, dir, i, Math.min(profile.length, to - i), graded);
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

	void slope(BlockPos start, Direction dir, int length, int delta, boolean lastFree, boolean firstFree, boolean shareLow) {
		boolean up = delta > 0;
		Direction ascending = up ? dir : dir.getOpposite();
		int rise = Math.abs(delta);
		boolean cap = up ? lastFree : firstFree;
		if (length <= 0) {
			out.error(start, "站区、弯道或路口间未留坡道空间，请移动控制点");
			return;
		}
		BlockPos low = up ? start : start.offset(dir, length - 1).up(delta);
		BlockPos high = low.offset(ascending, length - 1).up(rise);
		var grade = new Grade(plan, low, ascending, length, rise, cap);
		Profile approach = profiles.get(Kind.BRIDGE_SLOPE);
		if (approach != null && rise == approach.steps.size() && length == approach.length
				&& !plan.fixed(Kind.SLOPE) && gap(high,ascending) && approach(approach,low,ascending)) {
			grade.whole(approach);
		} else {
			Profile tube = profiles.get(Kind.SLOPE_TUNNEL);
			if (tube != null && tube.steps.size() == rise && tube.length <= length && tube.piece.t.grade() == 0) {
				grade.whole(tube);
				if (Arrays.stream(grade.axis).noneMatch(p -> tunnel(p,ascending))) tube = null;
			} else tube = null;
			if (tube == null) {
				var slopes = alternatives.get(Kind.SLOPE);
				if (plan.width > 0) {
					slopes = slopes.stream().filter(p -> p.piece.t.iceLift()).toList();
					if (slopes.isEmpty()) {
						out.error(start, "本套没有验证过的冰道升降结构，请保持水平");
						return;
					}
				}
				Arrays.fill(grade.slices, null);
				if (!grade.fit(slopes, shareLow, invalid.getOrDefault(Kind.SLOPE, "本套缺少可用双线坡道"))) return;
			}
			build(grade.axis, ascending, grade, false, false);
		}
		for (BlockPos p : grade.axis) levels.put(p.withY(start.getY()), p);
	}

	private boolean approach(Profile profile, BlockPos low, Direction dir) {
		var bridge = plan.bridge(profile.piece);
		var turn = Piece.turn(profile.exit.outward(), dir);
		var origin = low.subtract(profile.entry.center().rotate(turn));
		if (!plan.fixed(Kind.BRIDGE_SLOPE) && !bridge.fitsApproach(out,origin,turn)) return false;
		bridge.place(out,origin,turn);
		return true;
	}
}
