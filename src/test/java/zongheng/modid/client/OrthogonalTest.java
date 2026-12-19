package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.Point;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class OrthogonalTest {
	private static Point p(int x, int z) {
		return new Point(new BlockPos(x, 64, z), false, true, "");
	}

	private static Point branch(int x, int z) {
		return new Point(p(x, z).pos(), false, true, "", true);
	}

	@Test void horizontalHandleChangesTwoRunsKeepingTheOtherEndsStill() {
		var points = List.of(p(-8, 0), p(0, 0), p(0, 3), p(0, 7), p(10, 7), p(10, 2));
		var moved = Orthogonal.move(points, 3, new BlockPos(4, 0, -2), false);
		assertEquals(List.of(p(-8, 0), p(4, 0), p(4, 3), p(4, 5), p(10, 5), p(10, 2)), moved);
		assertEquals(p(0, 7), points.get(3));
	}

	@Test void heightHandleOnlyMovesOnePointAndPreservesLegDirection() {
		var middle = new Point(p(0, 7).pos(), false, false, "");
		var points = List.of(p(0, 0), middle, p(10, 7));
		var moved = Orthogonal.move(points, 1, new BlockPos(0, 3, 0), false);
		assertEquals(List.of(p(0, 0), new Point(middle.pos().up(3), false, false, ""), p(10, 7)), moved);
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 1, new BlockPos(2, 3, 0), false));
	}

	@Test void segmentProjectsOntoHorizontalNormalAndPreservesSlopes() {
		var elevated = new Point(p(5, -1).pos().up(2), false, false, "");
		var points = List.of(p(5, 4), elevated, p(5, -8), p(-3, -8));
		var moved = Orthogonal.move(points, 1, new BlockPos(-2, 3, 6), true);
		assertEquals(List.of(p(3, 4), new Point(elevated.pos().west(2), false, false, ""),
			p(3, -8), p(-3, -8)), moved);
		assertEquals(points, Orthogonal.move(points, 0, new BlockPos(0, 4, 4), true));
	}

	@Test void clampsAtNearestNeighborInBothDirectionsWithoutCollapsing() {
		var points = List.of(p(0, -2), p(0, 3), p(8, 3), p(8, 7));
		assertEquals(List.of(p(0, -2), p(0, 6), p(8, 6), p(8, 7)),
			Orthogonal.move(points, 1, new BlockPos(0, 0, 9), true));
		assertEquals(List.of(p(0, -2), p(0, -1), p(8, -1), p(8, 7)),
			Orthogonal.move(points, 1, new BlockPos(0, 0, -9), true));
	}

	@Test void legacyBendsKeepTheirDirectionAndCannotBeDraggedAsOneStraight() {
		var start = new Point(p(-3, -8).pos(), false, false, "");
		var points = List.of(start, p(3, 0), p(3, 8));
		assertEquals(List.of(start, p(-2, 0), p(-2, 8)),
			Orthogonal.move(points, 1, new BlockPos(-9, 0, 0), true));
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 0, BlockPos.ORIGIN, true));
	}

	@Test void pinnedControlsRejectIndirectMovesButAllowLengthChanges() {
		for (var pin : List.of(new Point(p(1, 0).pos(), true, true, ""), new Point(p(1, 0).pos(), false, true, " "),
				new Point(p(1, 0).pos(), false, true, "西港"))) {
			var points = List.of(pin, p(5, 0), p(5, 7));
			assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 1, new BlockPos(0, 0, 2), false));
			assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 0, new BlockPos(0, 2, 0), false));
			assertEquals(List.of(pin, p(7, 0), p(7, 7)), Orthogonal.move(points, 1, new BlockPos(2, 0, 0), true));
		}
	}

	@Test void adjacencyStopsAtStrandBreakAndSharedNodesStayLocked() {
		var points = List.of(p(0, 0), p(0, 5), p(7, 5), p(7, 0), branch(0, 0), p(-2, 0));
		assertEquals(p(7, -2), Orthogonal.move(points, 3, new BlockPos(0, 0, -2), false).get(3));
		for (int i : new int[]{0, 4})
			assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, i, new BlockPos(0, 1, 0), false));
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 3, new BlockPos(0, 0, 2), true));
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.move(points, 4, new BlockPos(0, 0, -2), true));
	}

	@Test void detourKeepsAnchorsAndOffsetsOnlySelectedRun() {
		var points = List.of(p(-2, 1), p(0, 1), p(5, 1), p(12, 1), p(17, 1));
		assertEquals(List.of(p(-2, 1), p(0, 1), p(0, -4), p(5, -4), p(12, -4), p(12, 1), p(17, 1)),
			Orthogonal.detour(points, 1, 3, new BlockPos(1, 0, -5)));
		assertEquals(points, Orthogonal.detour(points, 1, 3, new BlockPos(4, 0, 0)));
		assertEquals(List.of(p(3, 9), p(-1, 9), p(-1, 2), p(3, 2)),
			Orthogonal.detour(List.of(p(3, 9), p(3, 2)), 0, 1, new BlockPos(-4, 0, 0)));
	}

	@Test void detoursRequireOneContinuousUnpinnedFlatStraight() {
		var offset = new BlockPos(0, 0, 5);
		var station = new Point(p(2, 0).pos(), true, true, "");
		var slope = new Point(p(2, 0).pos().up(), false, true, "");
		for (var middle : List.of(p(1, 2), p(5, 0), p(0, 0), branch(2, 0), slope, station)) {
			assertThrows(IllegalArgumentException.class, () ->
				Orthogonal.detour(List.of(p(0, 0), middle, p(4, 0)), 0, 2, offset));
		}
		var loop = List.of(p(0, 6), p(0, 0), p(4, 0), p(4, 6));
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.detour(loop, 1, 2, offset));
		var full = IntStream.range(0, 255).mapToObj(i -> p(i, 0)).toList();
		assertThrows(IllegalArgumentException.class, () -> Orthogonal.detour(full, 0, 1, offset));
	}
}
