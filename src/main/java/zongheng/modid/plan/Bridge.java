package zongheng.modid.plan;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.state.property.Properties;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.template.Material;

import java.util.*;
import java.util.function.ToIntFunction;

/** Measures the rigid shoes, repeatable shafts and upper structure of one bridge type. */
final class Bridge {
	private final Piece piece;
	private final Map<BlockPos, Foot> feet = new HashMap<>();
	private final int railY;
	private final List<Foot> groups = new ArrayList<>();

	private static final class Foot {
		final List<BlockPos> base = new ArrayList<>();
		final int footY, shaftY, topY;
		int extra;

		Foot(int footY, int shaftY, int topY) {
			this.footY = footY;
			this.shaftY = shaftY;
			this.topY = topY;
		}
	}

	Bridge(Piece piece) {
		this.piece = piece;
		railY = piece.ports.stream().mapToInt(p -> p.center().getY()).max().orElseThrow();
		if (!piece.cuttable()) return;
		if (piece.t.rise() > 0 && measurePiles()) return;
		int footY = piece.blocks.keySet().stream().mapToInt(BlockPos::getY).min().orElseThrow();
		Map<Integer, Set<BlockPos>> layers = new TreeMap<>();
		for (BlockPos p : piece.blocks.keySet()) {
			if (p.getY() <= railY - 5) layers.computeIfAbsent(p.getY(), k -> new LinkedHashSet<>()).add(p.withY(0));
		}
		// Pick the longest contiguous run of matching footprints below the arch.
		int best = 0, start = footY, run = 0;
		for (int y = footY; y <= railY - 5; y++) {
			Set<BlockPos> layer = layers.get(y);
			if (layer == null) continue;
			run = layer.equals(layers.get(y - 1)) ? run + 1 : 1;
			if (run > best) {
				best = run;
				start = y - run + 1;
			}
		}
		// Even with an unchanged footprint the bottom layer can have distinct trim.
		int shaftY = start == footY && best > 2 ? start + 1 : start;
		int topY = start + best - 1;
		if (best < 2) return;

		Set<BlockPos> remaining = new LinkedHashSet<>(layers.get(footY));
		while (!remaining.isEmpty()) {
			Foot group = new Foot(footY, shaftY, topY);
			groups.add(group);
			ArrayDeque<BlockPos> queue = new ArrayDeque<>();
			queue.add(remaining.iterator().next());
			while (!queue.isEmpty()) {
				BlockPos p = queue.removeFirst();
				if (!remaining.remove(p)) continue;
				group.base.add(p);
				feet.put(p, group);
				for (Direction d : Piece.SIDES) queue.add(p.offset(d));
			}
		}
		// Include the sideways overhang of the shoe and assign it to the closest base.
		Set<BlockPos> columns = new LinkedHashSet<>();
		layers.forEach((y, layer) -> {
			if (y <= topY) columns.addAll(layer);
		});
		ArrayDeque<BlockPos> queue = new ArrayDeque<>(feet.keySet());
		while (!queue.isEmpty()) {
			BlockPos p = queue.removeFirst();
			for (Direction d : Piece.SIDES) {
				BlockPos n = p.offset(d);
				if (columns.contains(n) && feet.putIfAbsent(n, feet.get(p)) == null) queue.addLast(n);
			}
		}
	}

	// The seaward ramp has isolated timber piles and a wider pier higher
	// up the grade. Find their exposed vertical members independently; a
	// single horizontal cut at the lowest Y would miss the upper pier.
	private boolean measurePiles() {
		var bottoms = new LinkedHashSet<BlockPos>();
		piece.blocks.forEach((p,state) -> {
			if (upright(state) && !piece.blocks.containsKey(p.down())) bottoms.add(p);
		});
		while (!bottoms.isEmpty()) {
			var piles = new LinkedHashSet<BlockPos>();
			var queue = new ArrayDeque<BlockPos>();
			queue.add(bottoms.iterator().next());
			int top = Integer.MAX_VALUE;
			while (!queue.isEmpty()) {
				BlockPos p = queue.removeFirst();
				if (!bottoms.remove(p)) continue;
				piles.add(p);
				int height = 1;
				while (upright(piece.blocks.get(p.up(height)))) height++;
				top = Math.min(top, p.getY() + height - 1);
				for (Direction side : Piece.SIDES) queue.add(p.offset(side));
			}
			int bottom = piles.iterator().next().getY();
			int shaft = bottom;
			var base = new LinkedHashSet<>(piles);
			if (piles.size() > 1) {
				// Rigid masonry surrounding a bundle travels with its base.
				queue.addAll(piles);
				while (!queue.isEmpty()) {
					var p = queue.removeFirst();
					for (Direction side : Piece.SIDES) {
						var next = p.offset(side);
						if (Material.supportsRail(piece.blocks.get(next)) && base.add(next)) queue.add(next);
					}
				}
				for (var p : base) if (!piles.contains(p)) {
					int y = bottom;
					while (y < top && piece.blocks.containsKey(p.withY(y))) y++;
					shaft = Math.max(shaft,y);
				}
			}
			var group = new Foot(bottom,shaft,top);
			groups.add(group);
			for (var p : base) {
				group.base.add(p.withY(0));
				feet.put(p.withY(0),group);
			}
		}
		return !groups.isEmpty();
	}

	private static boolean upright(BlockState state) {
		return state != null && state.contains(Properties.AXIS) && state.get(Properties.AXIS) == Direction.Axis.Y
				&& Material.supportsRail(state);
	}

	boolean fitsApproach(Layout out, BlockPos origin, BlockRotation turn) {
		for (Foot group : groups) {
			int ceiling = origin.getY() + group.footY + group.topY - group.shaftY;
			for (var p : group.base) {
				BlockPos pos = origin.add(p.rotate(turn));
				if (out.ground(pos) > ceiling) return false;
			}
		}
		return !groups.isEmpty();
	}

	void place(Layout out, BlockPos origin, BlockRotation turn) {
		var previous = out.section;
		out.section = Layout.Section.BRIDGE;
		assemble(out, origin, turn, p -> 0, false, false);
		out.section = previous;
	}

	void span(Layout out, Profile profile, BlockPos[] axis, Direction dir, int from, int count, boolean graded) {
		BlockRotation turn = Piece.turn(profile.exit.outward(), dir);
		BlockPos start = axis[from];
		BlockPos origin = start.subtract(profile.entry.center().rotate(turn));
		boolean shortSpan = count < profile.length;
		if (shortSpan && !piece.cuttable()) {
			out.error(start, "整桥不可裁切，还差 " + (profile.length - count) + " 格");
			return;
		}
		ToIntFunction<BlockPos> lift = p -> {
			int i = Profile.projection(p, profile.entry.center(), profile.exit.outward());
			return axis[from + i].getY() - start.getY();
		};
		if (shortSpan) {
			compact(out, origin, turn, lift, graded, profile, count);
		} else assemble(out, origin, turn, lift, graded, axis[from+count-1].getY() != start.getY());
	}

	private void assemble(Layout out, BlockPos origin, BlockRotation turn, ToIntFunction<BlockPos> lift,
			boolean graded, boolean tilted) {
		String name = piece.source(turn, origin.add(piece.center().rotate(turn)));
		if (groups.isEmpty()) {
			out.error(origin, name + " 未识别可调整的桥墩，请确认重复截面和裁切保护");
			return;
		}
		if (graded && !piece.t.locks().isEmpty()) {
			out.error(origin, name + " · 禁切区内无法替换坡道桥面，请调整锁区或桥型");
			return;
		}
		// The shoe stays horizontal. Above it, each shaft column meets its own
		// rail level, so a change of grade need not coincide with a span seam.
		boolean shallow = false;
		for (Foot group : groups) {
			int footY = group.footY, shaftY = group.shaftY, topY = group.topY;
			int low = Integer.MAX_VALUE;
			int high = Integer.MIN_VALUE;
			int minLift = Integer.MAX_VALUE;
			BlockPos anchor = null;
			for (BlockPos p : group.base) {
				BlockPos world = origin.add(p.withY(footY).rotate(turn));
				int y = out.bed(world.up(railY - footY + lift.applyAsInt(p)));
				minLift = Math.min(minLift, lift.applyAsInt(p));
				high = Math.max(high, y);
				if (y < low) {
					low = y;
					anchor = world;
				}
			}
			if (anchor == null || low < out.terrain.bottom()) {
				out.error(origin.add(group.base.get(0).rotate(turn)), "墩脚未找到水底或地面支撑");
				return;
			}
			group.extra = anchor.getY() - low - 1;
			shallow |= group.extra + minLift < -(topY - shaftY + 1);
			BlockPos base = anchor.down(group.extra);
			if (group.extra != 0 && !piece.t.locks().isEmpty()) {
				int cut = shaftY + Math.max(0,-group.extra);
				for (var entry : feet.entrySet()) {
					if (entry.getValue() != group) continue;
					BlockPos col = entry.getKey();
					if (piece.t.locks().stream().anyMatch(zone -> zone.min().getY() <= cut &&
							zone.max().getY() >= footY && zone.contains(col.withY(zone.min().getY())))) {
						out.error(base, name + " · 调整桥墩会移动禁切区或改变受保护截面，请调整锁区或桥型");
						return;
					}
				}
			}
			if (low != high) out.warn(base, "墩脚按最低点找平，请按投影手动清理突起并复核全部支撑");
		}
		if (shallow) {
			if (piece.t.rise() > 0) {
				out.error(origin, "接桥坡原件下方高度不足，请选用普通坡道");
				return;
			}
			compact(out, origin, turn, lift, graded, null, 0);
			return;
		}
		for (Foot group : groups) {
			int footY = group.footY;
			for (BlockPos p : group.base) {
				BlockPos contact = origin.add(p.withY(footY).rotate(turn)).down(group.extra + 1);
				support(out, contact);
			}
			if (group.extra != 0 || tilted) {
				BlockPos base = origin.add(group.base.get(0).withY(footY).rotate(turn)).down(group.extra);
				out.warn(base, tilted ? "桥墩落点 · 墩身按坡面逐列调整" :
						"桥墩落点 · " + (group.extra > 0 ? "延长" : "缩短") + "墩身 " + Math.abs(group.extra) + " 层");
			}
		}
		for (var entry : piece.blocks.entrySet()) {
			BlockPos p = entry.getKey();
			if (graded && p.getY() >= railY - 1) continue;
			int dy = lift.applyAsInt(p);
			BlockPos dest = origin.add(p.rotate(turn));
			BlockState state = StateRotation.rotate(entry.getValue(), turn);
			Foot group = feet.get(p.withY(0));
			if (group == null || p.getY() > group.topY) {
				out.rail(dest.up(dy), state, name, graded);
			} else if (p.getY() < group.shaftY) {
				if (p.getY() < group.footY) continue;
				out.put(dest.down(group.extra), state, name, group.extra != 0, true);
			} else {
				// Discard surplus shaft layers from the bottom, or repeat only
				// the first shaft layer down to the relocated shoe.
				int extra = group.extra + dy;
				if (p.getY() + extra < group.shaftY) continue;
				out.put(dest.up(dy), state, name, dy != 0, true);
				if (p.getY() == group.shaftY) {
					for (int n = 1; n <= extra; n++) out.put(dest.up(dy - n), state, name, true, true);
				}
			}
		}
	}

	private void support(Layout out, BlockPos contact) {
		out.supports.add(contact);
		if (out.terrain.blocked(contact) || contact.getY() == out.ground(contact) && !out.terrain.solid(contact)) {
			out.error(contact, "墩底受保护或缺少实心支撑，请补足基础或移动桥墩");
		}
	}

	// Too short for a complete span, or too low for even the arch plus shoe.
	// Keep the deck, then take independent posts from the measured shaft where
	// it lies under the rails. A short end with no shaft gets a central bearing.
	private void compact(Layout out, BlockPos origin, BlockRotation turn, ToIntFunction<BlockPos> lift,
			boolean graded, Profile partial, int count) {
		BlockPos anchor = partial == null ? piece.center() : partial.axis[count / 2];
		String name = piece.source(turn, origin.add(anchor.rotate(turn)).up(lift.applyAsInt(anchor))) + " · 短墩桥";
		if (groups.isEmpty() || !piece.t.locks().isEmpty()) {
			out.error(origin, name + " · 无法安全提取桥面和墩身，请确认禁切区及可重复截面");
			return;
		}
		int shaftY = groups.get(0).shaftY;
		BlockState post = null;
		List<BlockPos> rails = new ArrayList<>();
		List<BlockPos> bearings = new ArrayList<>();
		Map<BlockPos,BlockState> beam = new LinkedHashMap<>();
		for (var entry : piece.blocks.entrySet()) {
			BlockPos p = entry.getKey();
			BlockState state = entry.getValue();
			if (p.getY() == shaftY && post == null && Material.supportsRail(state) && !state.hasBlockEntity())
				post = StateRotation.rotate(state,turn);
			if (p.getY() < railY - 2) continue;
			if (partial != null && Profile.projection(p, partial.entry.center(), partial.exit.outward()) >= count) continue;
			BlockPos dest = origin.add(p.rotate(turn)).up(lift.applyAsInt(p));
			if (p.getY() == railY - 2) {
				if (Material.supportsRail(state) && out.bed(dest.up(2)) < dest.getY())
					beam.put(dest,StateRotation.rotate(state,turn));
				continue;
			}
			if (!graded) out.rail(dest, StateRotation.rotate(state,turn), name, true);
			if (state.getBlock() instanceof AbstractRailBlock) {
				rails.add(dest);
				if (piece.blocks.containsKey(p.withY(shaftY))) bearings.add(dest);
			}
		}
		if (post == null) {
			out.error(origin, name + " · 未找到实心墩身截面");
			return;
		}
		if (bearings.isEmpty() && partial != null) {
			Direction dir = turn.rotate(partial.exit.outward());
			BlockPos start = origin.add(partial.entry.center().rotate(turn));
			for (BlockPos rail : rails) {
				if (Profile.projection(rail,start,dir) == count / 2) bearings.add(rail);
			}
		}
		if (bearings.isEmpty()) {
			out.error(origin, name + " · 墩身未对准轨基");
			return;
		}
		var occupied = new HashSet<BlockPos>();
		for (BlockPos bearing : bearings) {
			BlockPos rail = bearing;
			if (blocked(out,rail)) {
				// Select another column of this same deck, staying on this lane.
				Direction dir = turn.rotate(piece.ports.get(0).outward());
				rail = rails.stream().filter(q -> !occupied.contains(q)
						&& Profile.projection(q,bearing,dir.rotateYClockwise()) == 0 && !blocked(out,q))
						.min(Comparator.comparingInt(bearing::getManhattanDistance)).orElse(bearing);
			}
			if (!occupied.add(rail)) continue;
			int ground = out.bed(rail);
			if (ground < out.terrain.bottom()) {
				out.error(rail, "墩脚未找到水底或地面支撑");
				continue;
			}
			if (ground >= rail.getY() - 2) continue;
			support(out, rail.withY(ground));
			beam.remove(rail.down(2));
			for (int y = ground + 1; y <= rail.getY() - 2; y++)
				out.put(rail.withY(y), post, name, true, true);
		}
		beam.forEach((p,state) -> out.put(p,state,name,true,false));
	}

	private boolean blocked(Layout out, BlockPos rail) {
		int ground = out.bed(rail);
		if (ground < out.terrain.bottom()) return true;
		for (int y = rail.getY() - 2; y >= ground; y--) {
			var p = rail.withY(y);
			if (out.terrain.blocked(p) || out.targets.containsKey(p)) return true;
		}
		return false;
	}
}
