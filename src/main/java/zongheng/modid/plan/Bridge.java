package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

/** Repeats only the shaft. Cap, arch and deck retain their exact positions. */
final class Bridge {
	private final Piece piece;
	private final Map<BlockPos, Foot> feet = new HashMap<>();
	private final int footY, shaftY, topY;
	private final List<Foot> groups = new ArrayList<>();

	private static final class Foot {
		final List<BlockPos> base = new ArrayList<>();
		int extra;
	}

	Bridge(Piece piece) {
		this.piece = piece;
		int railY = piece.ports.stream().mapToInt(p -> p.center().getY()).max().orElseThrow();
		footY = piece.blocks.keySet().stream().mapToInt(BlockPos::getY).min().orElseThrow();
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
		shaftY = start;
		topY = start + best - 1;
		if (best < 2 || !piece.cuttable()) return;

		Set<BlockPos> remaining = new LinkedHashSet<>(layers.get(footY));
		while (!remaining.isEmpty()) {
			Foot group = new Foot();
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

	void place(Layout out, BlockPos origin, BlockRotation rotation) {
		String name = piece.source(rotation,origin.add(piece.center().rotate(rotation)));
		if (groups.isEmpty()) out.error(origin, name + " 未识别可延长的桥墩，请确认重复截面和裁切保护");
		for (Foot group : groups) {
			int low = Integer.MAX_VALUE;
			int high = Integer.MIN_VALUE;
			BlockPos anchor = null;
			for (BlockPos p : group.base) {
				BlockPos world = origin.add(p.withY(footY).rotate(rotation));
				int y = out.ground(world);
				high = Math.max(high, y);
				if (y < low) {
					low = y;
					anchor = world;
				}
			}
			group.extra = 0;
			if (anchor == null || low < out.terrain.bottom()) {
				out.error(origin.add(group.base.get(0).rotate(rotation)), "墩脚未找到水底或地面支撑");
				continue;
			}
			// A rigid shoe must touch the bed under every column. Plan
			// to the lowest one and leave protrusions for manual clearance.
			group.extra = Math.max(0, anchor.getY() - low - 1);
			BlockPos base = anchor.down(group.extra);
			if (group.extra > 0 && !piece.t.locks().isEmpty()) {
				for (var entry : feet.entrySet()) {
					if (entry.getValue() != group) continue;
					BlockPos col = entry.getKey();
					boolean blocked = piece.t.locks().stream().anyMatch(zone -> zone.min().getY() <= shaftY &&
							zone.max().getY() >= footY && zone.contains(col.withY(zone.min().getY())));
					if (blocked) {
						out.error(base, name + " · 延长桥墩会移动禁切区或复制受保护截面，请调整锁区或桥型");
						group.extra = 0;
						break;
					}
				}
				if (group.extra == 0) continue;
			}
			if (low != high) out.warn(base, "墩脚按最低点找平，请按投影手动清理突起并复核全部支撑");
			for (BlockPos p : group.base) {
				BlockPos contact = origin.add(p.rotate(rotation)).withY(base.getY() - 1);
				out.supports.add(contact);
				if (out.terrain.blocked(contact) || contact.getY() == out.ground(contact) && !out.terrain.solid(contact)) {
					out.error(contact, "墩底受保护或缺少实心支撑，请补足基础或移动桥墩");
				}
			}
			if (group.extra > 0) out.warn(base, "桥墩落点 · 仅延长墩身 " + group.extra + " 层");
		}
		for (var entry : piece.blocks.entrySet()) {
			BlockPos p = entry.getKey();
			BlockPos dest = origin.add(p.rotate(rotation));
			BlockState state = StateRotation.rotate(entry.getValue(), rotation);
			Foot group = p.getY() <= topY ? feet.get(p.withY(0)) : null;
			if (group == null) {
				out.rail(dest, state, name, false);
			} else {
				boolean shoe = p.getY() < shaftY;
				out.put(shoe ? dest.down(group.extra) : dest, state, name, shoe && group.extra > 0, true);
				if (p.getY() == shaftY) {
					for (int extra = 1; extra <= group.extra; extra++) {
						out.put(dest.down(extra), state, name, true, true);
					}
				}
			}
		}
	}
}
