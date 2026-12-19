package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Point;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Integer-grid edits, always evaluated against the draft at mouse-down. */
final class Orthogonal {
	private Orthogonal() {}

	static List<Point> move(List<Point> points, int index, BlockPos delta, boolean segment) {
		if (index < 0 || index >= points.size()) throw new IllegalArgumentException("请选择控制点");
		int dx = delta.getX(), dy = delta.getY(), dz = delta.getZ();
		if (segment) {
			if (alongX(points, index)) dx = 0;
			else dz = 0;
			dy = 0;
		} else if (dy != 0 && (dx != 0 || dz != 0)) {
			throw new IllegalArgumentException("请单独拖动 Y 轴调整高度");
		}
		Run x = run(points, index, true, dx), z = run(points, index, false, dz);
		var pinned = pinned(points);
		var result = new ArrayList<>(points);
		for (int i = 0; i < points.size(); i++) {
			int mx = x.at(i), my = i == index ? dy : 0, mz = z.at(i);
			if (mx != 0 || my != 0 || mz != 0)
				result.set(i, shift(points.get(i), pinned, mx, my, mz));
		}
		return List.copyOf(result);
	}

	private record Run(int first, int last, int amount) {
		int at(int index) { return index >= first && index <= last ? amount : 0; }
	}

	// Moving X propagates along edges of constant X, and likewise for Z.
	// The two sets of coordinates are independent even when moving a corner in XZ.
	private static Run run(List<Point> points, int index, boolean x, int amount) {
		if (amount == 0) return new Run(index, index, 0);
		int value = coordinate(points.get(index), x);
		int first = index, last = index;
		while (connected(points, first - 1) && coordinate(points.get(first - 1), x) == value) first--;
		while (connected(points, last) && coordinate(points.get(last + 1), x) == value) last++;
		// Keep one block on either side. This also preserves unedited implicit bends.
		if (connected(points, first - 1)) amount = limit(amount, coordinate(points.get(first - 1), x) - value);
		if (connected(points, last)) amount = limit(amount, coordinate(points.get(last + 1), x) - value);
		return new Run(first, last, amount);
	}

	private static int limit(int amount, int distance) {
		return distance > 0 ? Math.min(amount, distance - 1) : Math.max(amount, distance + 1);
	}

	/** Move complete runs from the original geometry, not one selected point at a time.
	 * Adjacent selected corners may move past each other's original position together.
	 * A typed distance must be honored exactly or rejected, never clamped. */
	static List<Point> transform(List<Point> points, Set<Integer> selected, BlockPos delta) {
		if (selected.isEmpty()) throw new IllegalArgumentException("请先选择控制点或路段");
		var x = affected(points, selected, true);
		var z = affected(points, selected, false);
		var pinned = pinned(points);
		var result = new ArrayList<>(points);
		for (int i = 0; i < points.size(); i++) {
			int dx = x[i] ? delta.getX() : 0;
			int dy = selected.contains(i) ? delta.getY() : 0;
			int dz = z[i] ? delta.getZ() : 0;
			if (dx != 0 || dy != 0 || dz != 0)
				result.set(i, shift(points.get(i), pinned, dx, dy, dz));
			if (!connected(points, i - 1)) continue;
			if (direction(points, i, true) != direction(result, i, true)
					|| direction(points, i, false) != direction(result, i, false))
				throw new IllegalArgumentException("将越过相邻拐点，请缩短偏移距离");
		}
		return List.copyOf(result);
	}

	private static boolean[] affected(List<Point> points, Set<Integer> selected, boolean x) {
		boolean[] moved = new boolean[points.size()];
		for (int begin = 0, end; begin < points.size(); begin = end) {
			end = begin + 1;
			boolean active = selected.contains(begin);
			while (connected(points, end - 1) && direction(points, end, x) == 0) {
				active |= selected.contains(end);
				end++;
			}
			if (active) java.util.Arrays.fill(moved, begin, end, true);
		}
		return moved;
	}

	private static int direction(List<Point> points, int i, boolean x) {
		return Integer.compare(coordinate(points.get(i), x), coordinate(points.get(i - 1), x));
	}

	/** Keep both control points, inserting an offset copy of the selected span between them. */
	static List<Point> detour(List<Point> points, int first, int last, BlockPos delta) {
		if (first < 0 || first >= last || last >= points.size()) throw new IllegalArgumentException("请选择一段直线");
		boolean x = alongX(points, first);
		int direction = Integer.signum(coordinate(points.get(first + 1), x) - coordinate(points.get(first), x));
		for (int i = first; i < last; i++) {
			Point a = points.get(i), b = points.get(i + 1);
			if (alongX(points, i) != x || a.pos().getY() != b.pos().getY()
					|| Integer.signum(coordinate(b, x) - coordinate(a, x)) != direction)
				throw new IllegalArgumentException("绕行范围须为同一条水平直线");
		}
		int offset = x ? delta.getZ() : delta.getX();
		if (offset == 0) return List.copyOf(points);
		if (points.size() > 254) throw new IllegalArgumentException("绕行后控制点超过 256 个");
		if (foldsBack(points, first - 1, true, x, offset) || foldsBack(points, last, false, x, offset))
			throw new IllegalArgumentException("绕行会折返重叠，请在直线上另选两点");
		var pinned = pinned(points);
		var result = new ArrayList<Point>(points.size() + 2);
		result.addAll(points.subList(0, first + 1));
		for (int i = first; i <= last; i++)
			result.add(shift(points.get(i), pinned, x ? 0 : offset, 0, x ? offset : 0));
		result.addAll(points.subList(last, points.size()));
		return List.copyOf(result);
	}

	// An adjacent implicit L touches the selected span on its last or first arm.
	private static boolean foldsBack(List<Point> points, int edge, boolean before, boolean x, int offset) {
		if (!connected(points, edge)) return false;
		Point a = points.get(edge), b = points.get(edge + 1);
		boolean armAlongX = before ? !a.xFirst() : a.xFirst();
		if (coordinate(a, x) != coordinate(b, x) && armAlongX == x) return false;
		int gap = coordinate(a, !x) - coordinate(b, !x);
		return Integer.signum(before ? gap : -gap) == Integer.signum(offset);
	}

	private static boolean connected(List<Point> points, int edge) {
		return edge >= 0 && edge + 1 < points.size() && !points.get(edge + 1).branchStart();
	}

	private static boolean alongX(List<Point> points, int edge) {
		if (!connected(points, edge)) throw new IllegalArgumentException("不能跨支线操作");
		BlockPos a = points.get(edge).pos(), b = points.get(edge + 1).pos();
		boolean x = a.getX() != b.getX(), z = a.getZ() != b.getZ();
		if (x == z) throw new IllegalArgumentException("请选择一条直线");
		return x;
	}

	private static int coordinate(Point point, boolean x) {
		return x ? point.pos().getX() : point.pos().getZ();
	}

	private static Set<BlockPos> pinned(List<Point> points) {
		var seen = new HashSet<BlockPos>();
		var pinned = new HashSet<BlockPos>();
		for (Point point : points) {
			if (!seen.add(point.pos()) || point.branchStart() || point.station()
					|| point.junction() != null && !point.junction().isEmpty()) pinned.add(point.pos());
		}
		return pinned;
	}

	private static Point shift(Point point, Set<BlockPos> pinned, int dx, int dy, int dz) {
		if (pinned.contains(point.pos())) throw new IllegalArgumentException("车站、路口或共用接点已锁定");
		return new Point(point.pos().add(dx, dy, dz), point.station(), point.xFirst(), point.junction(), point.branchStart());
	}
}
