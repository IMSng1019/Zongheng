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
	private final EnumMap<Kind, String> invalid = new EnumMap<>(Kind.class);
	private final Map<Profile, Filler> cuts = new IdentityHashMap<>();
	final Map<BlockPos, BlockPos> levels = new HashMap<>();

	Span(RoutePlanner plan) {
		this.plan = plan;
		this.out = plan.out;
		for (Kind kind : List.of(Kind.STRAIGHT, Kind.FILLER, Kind.SLOPE, Kind.TUNNEL, Kind.SLOPE_TUNNEL, Kind.BRIDGE, Kind.BRIDGE_SLOPE)) {
			Piece p = plan.part(kind);
			if (p == null || p.ports.size() != 2) continue;
			try {
				profiles.put(kind, new Profile(p));
			} catch (IllegalArgumentException bad) {
				invalid.put(kind, p.t.name() + " · " + bad.getMessage());
			}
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
			if (bridge) {
				bridge(start, dir, j - i);
				if (i == 0 && first) suggest(start, dir.getOpposite(), true);
				if (j == count && last) suggest(at.offset(dir, j - 1), dir, false);
				if (i > 0) bank(start.offset(dir, -1), dir);
				if (j < count) bank(at.offset(dir, j), dir);
			} else road(start, dir, j - i, rock);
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
				plan.suggest(p, first, i, bend);
				return true;
			}
			if (bend) continue;
			int rise = min + 2 - end.getY();
			boolean approach = ramp != null && -rise == ramp.steps.size() && i == ramp.length;
			if (approach || slope != null && slope.piece.cuttable() && !slope.steps.isEmpty()
					&& Math.abs(rise) * slope.pitch <= i && Math.abs(rise) < 10) {
				plan.suggest(p.up(rise), first, i, false);
				return true;
			}
		}
		return false;
	}

	private void bridge(BlockPos start, Direction dir, int length) {
		Profile profile = profiles.get(Kind.BRIDGE);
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
		if (profile == null || !profile.steps.isEmpty()) {
			out.error(at, invalid.getOrDefault(Kind.STRAIGHT, "本套没有同规格可用直道，请补充或校正接口"));
			return;
		}
		Profile filler = profiles.get(Kind.FILLER);
		int left = length;
		while (left > 0) {
			boolean partial = left < profile.length;
			Profile next = partial && !tube && filler != null && filler.length <= left && filler.steps.isEmpty() ? filler : profile;
			boolean cut = left < next.length;
			if (cut && !next.piece.cuttable()) {
				out.error(at.offset(dir, length - left), next.piece.t.name() + " 禁止裁切，还差 "
						+ (next.length - left) + " 格，请指定短段或移动控制点");
				return;
			}
			int size = Math.min(left, next.length);
			int from = 0;
			if (cut) {
				Filler cutPlan = cuts.computeIfAbsent(next, Filler::new);
				size = Math.min(size, cutPlan.period);
				from = cutPlan.first(size);
				if (from < 0 && size < left) {
					size = left;
					from = cutPlan.first(size);
				}
				if (from < 0) {
					out.error(at.offset(dir, length - left), next.piece.t.name() + " 无可保持禁切区、供电、灯柱及护栏的 "
							+ left + " 格短段，请指定补段或延长 " + (next.length - left) + " 格");
					return;
				}
			}
			for (int i = 0; i < size; i++) {
				BlockPos p = at.offset(dir, length - left + i);
				next.place(out, from + i, p, dir, cut, false);
				if (rock && !tube) shell(p, dir, next, i);
			}
			left -= size;
		}
	}

	private void shell(BlockPos at, Direction dir, Profile body, int i) {
		Profile tube = profiles.get(Kind.TUNNEL);
		if (tube != null && tube.piece.cuttable() && tube.permits(i % tube.length, 1)) {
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
		String source = body.piece.t.name() + " · 推导隧道";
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
		Profile slope = profiles.get(Kind.SLOPE);
		Profile approach = profiles.get(Kind.BRIDGE_SLOPE);
		BlockPos high = low.offset(ascending, length - 1).up(rise);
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
		boolean cap = up ? lastFree : firstFree;
		int need = pitch * rise;
		int available = length - (cap ? 1 : 0);
		boolean intact = rise == slope.steps.size() && slope.length <= length;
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
		for (int i = 0; i < used; i++) {
			int slice;
			if (intact) {
				slice = i;
				height = slope.axis[i].getY() - slope.axis[0].getY();
			} else {
				int step = slope.steps.get((i / pitch) % slope.steps.size());
				int before = pitch - 1 - i % pitch;
				slice = step - before;
				if (before > 0 && (slice < 0 || slope.steps.contains(slice))) slice = 0;
			}
			BlockPos p = low.offset(ascending, offset + i).up(height);
			if (!intact && !slope.permits(slice, 1)) {
				out.error(p, "坡道截面与禁切区相交，请按原件长度铺设");
				return;
			}
			slope.place(out, slice, p, ascending, !intact, false);
			if (tunnel(p, ascending) && slope.piece.t.kind() != Kind.SLOPE_TUNNEL) shell(p, ascending, slope, slice);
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
		if (gap(high) && !gap(low)) bank(low, ascending);
	}
}
