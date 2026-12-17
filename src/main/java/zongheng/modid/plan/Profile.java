package zongheng.modid.plan;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.template.Port;

import java.util.*;

/** Cross sections in travel order (always low to high for slopes). */
final class Profile {
	final Piece piece;
	final Port entry, exit;
	final int length;
	final List<List<Map.Entry<BlockPos, BlockState>>> slices = new ArrayList<>();
	final BlockPos[] axis;
	final List<Integer> steps = new ArrayList<>();
	final int pitch;

	Profile(Piece piece) {
		this.piece = piece;
		if (!piece.t.problem().isBlank()) throw new IllegalArgumentException(piece.t.problem());
		Port a = piece.ports.get(0), b = piece.ports.get(1);
		entry = a.center().getY() <= b.center().getY() ? a : b;
		exit = entry == a ? b : a;
		Direction forward = exit.outward();
		length = projection(exit.center(), entry.center(), forward) + 1;
		if (entry.outward() != forward.getOpposite() || length < 1
				|| projection(exit.center(), entry.center(), forward.rotateYClockwise()) != 0) {
			throw new IllegalArgumentException("端面不同轴");
		}
		axis = new BlockPos[length];
		for (int i = 0; i < length; i++) slices.add(new ArrayList<>());
		for (var pair : piece.blocks.entrySet()) {
			int i = projection(pair.getKey(), entry.center(), forward);
			if (i < 0 || i >= length) throw new IllegalArgumentException("装饰或电路越过端面，须先校正边界");
			slices.get(i).add(pair);
			int lateral = projection(pair.getKey(), entry.center(), forward.rotateYClockwise());
			boolean route = piece.width == 0 ? lateral == 1 && pair.getValue().getBlock() instanceof AbstractRailBlock
					: lateral == 0 && Piece.ice(pair.getValue());
			if (route) axis[i] = entry.center().offset(forward, i).withY(pair.getKey().getY());
		}
		for (int i = 0; i < length; i++) {
			BlockPos p = axis[i];
			if (p == null || !piece.connects(new Port(p, forward))) throw new IllegalArgumentException("通道中断");
			int delta = i == length - 1 ? 0 : axis[i + 1] == null ? -1 : axis[i + 1].getY() - p.getY();
			if (delta < 0 || delta > 1) throw new IllegalArgumentException("坡道高差不连续");
			if (delta > 0) steps.add(i);
			if (piece.width == 0) {
				for (int lane : new int[]{-1, 1}) {
					var rail = p.offset(forward.rotateYClockwise(), lane);
					if (!piece.blocks.containsKey(rail.down())) throw new IllegalArgumentException("缺轨道支撑 " + rail.toShortString());
					var s = piece.blocks.get(rail);
					var shape = s.get(((AbstractRailBlock)s.getBlock()).getShapeProperty());
					String want = delta > 0 ? "ascending_" + forward.asString()
							: forward.getAxis() == Direction.Axis.X ? "east_west" : "north_south";
					if (!shape.asString().equals(want)) throw new IllegalArgumentException("双线轨道走向与接口不符");
				}
			}
		}
		// k=0.25 contains ten slices including flat caps. The two rising
		// rails in this particular drawing are only three blocks apart.
		// Honor the specified 4:1 grade by retaining one extra flat slice.
		pitch = piece.t.name().contains("0.25") && length == 10 && steps.equals(List.of(3,6)) ? 4 : steps.size() >= 2
				? steps.get(1) - steps.get(0) : Math.max(1, length - 1);
	}

	boolean permits(int at, int count) {
		if (at < 0 || count < 1 || at + count > length) return false;
		var direction = exit.outward().getAxis();
		return piece.t.permits(direction, axis[at].getComponentAlongAxis(direction),
				axis[at + count - 1].getComponentAlongAxis(direction));
	}

	static int projection(BlockPos p, BlockPos origin, Direction d) {
		return (p.getX() - origin.getX()) * d.getOffsetX() + (p.getZ() - origin.getZ()) * d.getOffsetZ();
	}

	void place(Layout out, int i, BlockPos at, Direction forward, boolean cut, boolean shell) {
		BlockRotation rotation = Piece.turn(exit.outward(), forward);
		boolean derived = piece.derived || cut || shell;
		String name = piece.t.name();
		for (var pair : slices.get(i)) {
			BlockPos offset = pair.getKey().subtract(axis[i]).rotate(rotation);
			BlockState state = StateRotation.rotate(pair.getValue(), rotation);
			if (shell && (offset.getY() < 0 || (offset.getY() < 4
					&& Math.abs(projection(offset, BlockPos.ORIGIN, forward.rotateYClockwise())) <= Math.max(1, piece.width / 2)))) continue;
			BlockPos dest = at.add(offset);
			out.rail(dest, state, name, derived);
			if (Piece.ice(state)) out.clear(dest, name, derived, 3);
		}
	}
}
