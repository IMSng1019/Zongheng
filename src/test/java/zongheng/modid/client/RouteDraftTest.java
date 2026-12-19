package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Point;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class RouteDraftTest {
	private static final Predicate<BlockPos> VALID = p -> true;

	private static BlockPos at(int x, int z) {
		return new BlockPos(x, 64, z);
	}

	private static RouteDraft line() {
		var edit = new RouteDraft();
		edit.draw(-1, false, null, at(0, 0), VALID);
		edit.draw(0, false, null, at(10, 0), VALID);
		edit.draw(1, false, null, at(20, 0), VALID);
		return edit;
	}

	private static void checkHistory(RouteDraft edit, Draft before) {
		var after = edit.snapshot();
		assertTrue(edit.changed(before));
		assertTrue(edit.restore(false));
		assertEquals(before, edit.snapshot());
		assertFalse(edit.restore(false));
		assertTrue(edit.restore(true));
		assertEquals(after, edit.snapshot());
		assertFalse(edit.restore(true));
	}

	@Test void penRejectsDiagonalsAndCommitsSnappedElbowAsOneGesture() {
		var edit = line();
		edit.draw(2, false, null, at(20, 12), VALID);
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () -> edit.draw(3, false, null, at(0, 0), VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.draw(3, false, at(0, 12), at(0, 0), p -> p.getZ() < 10));
		assertEquals(before, edit.snapshot());
		edit.draw(3, false, at(0, 12), at(0, 0), VALID);
		assertEquals(at(0, 12), edit.points.get(4).pos());
		assertEquals(at(0, 0), edit.points.get(5).pos());
		assertEquals(5, edit.selected);
		checkHistory(edit, before);
	}

	@Test void layerLocksDoNotConsumeRejectedUndoOrRedoSteps() {
		var edit = line();
		var layers = new RouteLayers(edit, new Clip());
		var original = edit.snapshot();
		edit.draw(2, false, null, at(20, 16), VALID);
		var next = edit.snapshot();
		assertTrue(edit.changed(original));
		layers.toggleLock(0);
		assertThrows(IllegalArgumentException.class, () -> edit.restore(false, layers::validate));
		assertEquals(next, edit.snapshot());
		assertFalse(edit.restore(true, layers::validate));
		layers.toggleLock(0);
		assertTrue(edit.restore(false, layers::validate));
		assertEquals(original, edit.snapshot());
		layers.toggleHidden(1);
		assertThrows(IllegalArgumentException.class, () -> edit.restore(true, layers::validate));
		assertEquals(original, edit.snapshot());
		assertFalse(edit.restore(false, layers::validate));
		layers.toggleHidden(1);
		assertTrue(edit.restore(true, layers::validate));
		assertEquals(next, edit.snapshot());
		assertFalse(edit.restore(true, layers::validate));
	}

	@Test void firstBranchGestureAddsAnchorAndNeverChangesMainTerminus() {
		var edit = line();
		edit.select(1, true);
		edit.choosePreset("elevated", true);
		var before = edit.snapshot();
		edit.draw(1, true, at(10, 9), at(-4, 9), VALID);
		var draft = edit.snapshot();
		draft.validateBranches();
		assertEquals(before.points(), draft.points().subList(0, 3));
		assertEquals(Set.of(21), draft.centerBreaks());
		assertTrue(edit.end(2));
		assertEquals(1, edit.owner(3));
		assertTrue(edit.points.get(3).branchStart());
		assertFalse(edit.points.get(4).branchStart());
		assertEquals(at(-4, 9), edit.points.get(5).pos());
		edit.select(2, false);
		assertEquals(1, edit.leg());
		assertEquals("elevated", edit.presetAt(edit.leg()));
		assertEquals(edit.preset, edit.presetAt(3));
		checkHistory(edit, before);
	}

	@Test void extendingMainLinePreservesFollowingBranchAndItsPresets() {
		var edit = line();
		edit.draw(1, true, null, at(10, -12), VALID);
		edit.choosePreset("branch", true);
		edit.draw(2, false, null, at(30, 0), VALID);
		assertTrue(edit.end(3));
		assertEquals(1, edit.owner(4));
		assertEquals(Map.of("@segment.4", "branch"), edit.choices);
		edit.selectBranch(5);
		assertEquals(4, edit.first());
		assertEquals(5, edit.last());
		var local = edit.window();
		assertFalse(local.branched());
		assertEquals(List.of(at(10, 0), at(10, -12)), local.points().stream().map(Point::pos).toList());
		assertEquals("branch", local.segment(0));
		edit.toggle(3);
		assertThrows(IllegalArgumentException.class, edit::copy);
	}

	@Test void deletingLastBranchEdgeRemovesOnlyItsAnchorAndReindexesOtherPresets() {
		var edit = line();
		edit.points.set(1, new Point(at(10, 0), false, true, "南湖"));
		edit.names.put(at(10, 0).asLong(), "南湖");
		edit.draw(1, true, null, at(10, 9), VALID);
		edit.choosePreset("north", true);
		edit.draw(1, true, null, at(10, -9), VALID);
		edit.choosePreset("south", true);
		var before = edit.snapshot();
		edit.select(4, false);
		edit.delete();
		edit.snapshot().validateBranches();
		assertEquals(5, edit.points.size());
		assertEquals(Map.of("@segment.3", "south"), edit.choices);
		assertEquals(at(10, -9), edit.points.get(4).pos());
		assertEquals(before.names(), edit.names);
		checkHistory(edit, before);
		edit.selectBranch(4);
		edit.delete();
		assertFalse(edit.snapshot().branched());
		assertTrue(edit.choices.isEmpty());
		assertEquals(before.names(), edit.names);
	}

	@Test void childBranchBlocksParentDeletionUntilBothAreSelected() {
		var edit = line();
		edit.draw(1, true, null, at(10, 12), VALID);
		edit.draw(4, true, null, at(22, 12), VALID);
		var before = edit.snapshot();
		for (int i : new int[]{1, 3, 4, 5}) {
			edit.select(i, false);
			assertThrows(IllegalArgumentException.class, edit::delete);
			assertEquals(before, edit.snapshot());
		}
		edit.selectBranch(4);
		edit.toggle(5);
		edit.toggle(6);
		edit.delete();
		assertEquals(line().snapshot(), edit.snapshot());
	}

	@Test void deletingAStrandDiscardsOnlyOrphanedSurveyedLabels() {
		var edit = line();
		edit.draw(1, true, null, at(10, 12), VALID);
		edit.names.put(at(5, 0).asLong(), "主线");
		edit.names.put(at(10, 6).asLong(), "支线");
		edit.selectBranch(4);
		edit.delete();
		assertEquals(Map.of(at(5, 0).asLong(), "主线"), edit.names);
		edit.selectAll();
		edit.delete();
		assertTrue(edit.names.isEmpty());
	}

	@Test void movingOnlyOneOccurrenceCannotBreakSharedJunction() {
		var edit = line();
		edit.points.set(1, new Point(at(10, 0), false, true, "港口"));
		edit.names.put(at(10, 0).asLong(), "港口");
		edit.draw(1, true, null, at(10, -12), VALID);
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () -> edit.move(1, at(14, 0), VALID));
		edit.select(3, false);
		assertThrows(IllegalArgumentException.class, () -> edit.height(70, VALID));
		edit.selectAll();
		assertThrows(IllegalArgumentException.class, () -> edit.translate(new BlockPos(4, 0, 0), p -> p.getX() < 24));
		assertEquals(before, edit.snapshot());
		edit.translate(new BlockPos(4, 0, 0), VALID);
		assertEquals(at(14, 0), edit.points.get(3).pos());
		assertTrue(edit.points.get(3).branchStart());
		assertEquals(edit.points.get(1).pos(), edit.points.get(3).pos());
		assertEquals(Map.of(at(14, 0).asLong(), "港口"), edit.names);
		edit.snapshot().validateBranches();
	}

	@Test void detourPreservesBothPresetBoundariesAndUndoesInOneStep() {
		var edit = line();
		edit.draw(2, false, null, at(30, 0), VALID);
		for (int i = 0; i < 3; i++) {
			edit.select(i, true);
			edit.choosePreset("piece" + i, true);
		}
		var before = edit.snapshot();
		var offset = new BlockPos(0, 0, 6);
		assertThrows(IllegalArgumentException.class, () -> edit.detour(0, 2, offset, p -> p.getZ() < 6));
		assertEquals(before, edit.snapshot());
		edit.detour(0, 2, offset, VALID);
		assertEquals(List.of(at(0, 0), at(0, 6), at(10, 6), at(20, 6), at(20, 0), at(30, 0)),
			edit.points.stream().map(Point::pos).toList());
		assertEquals(Map.of("@segment.0", "piece0", "@segment.1", "piece0", "@segment.2", "piece1",
			"@segment.3", "piece1", "@segment.4", "piece2"), edit.choices);
		checkHistory(edit, before);
	}

	@Test void penRejectsOccupiedDirectionsAndStationBranchesAtomically() {
		var edit = line();
		edit.draw(1, true, null, at(10, -8), VALID);
		edit.points.set(0, new Point(at(0, 0), true, false, ""));
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () -> edit.draw(1, true, null, at(10, -40), VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.draw(1, true, null, at(14, 0), VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.draw(0, true, null, at(0, -10), VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.draw(2, false, null, at(20, 0), VALID));
		assertEquals(before, edit.snapshot());
	}

	@Test void snappingToAnEarlierSpanSplitsItWithoutChangingTheBranchOrigin() {
		var edit = line();
		edit.select(0, true);
		edit.choosePreset("underpass", true);
		edit.draw(2, false, null, at(20, 10), VALID);
		var before = edit.snapshot();
		edit.drawSnapped(3, true, at(6, 10), at(6, 0), 0, VALID);
		edit.snapshot().validateBranches();
		assertEquals(at(6, 0), edit.points.get(1).pos());
		assertEquals("underpass", edit.presetAt(0));
		assertEquals("underpass", edit.presetAt(1));
		assertTrue(edit.points.get(5).branchStart());
		assertEquals(at(20, 10), edit.points.get(5).pos());
		assertEquals(at(6, 10), edit.points.get(6).pos());
		assertEquals(7, edit.selected);
		assertTrue(edit.shared(1));
		assertTrue(edit.shared(7));
		assertFalse(edit.shared(6));
		assertThrows(IllegalArgumentException.class, () -> edit.move(7, at(7, 0), VALID));
		checkHistory(edit, before);
	}

	@Test void snappingToALaterBranchRetainsSelectedMainTerminusAndBranchPresets() {
		var edit = line();
		edit.draw(1, true, null, at(10, 12), VALID);
		edit.choosePreset("spur", true);
		edit.drawSnapped(2, false, at(20, 6), at(10, 6), 3, VALID);
		edit.snapshot().validateBranches();
		assertEquals(4, edit.selected);
		assertTrue(edit.end(4));
		assertTrue(edit.points.get(5).branchStart());
		assertEquals(at(10, 6), edit.points.get(6).pos());
		assertEquals(Map.of("@segment.5", "spur", "@segment.6", "spur"), edit.choices);
	}

	@Test void rejectedApproachDoesNotLeaveTheSplitOrChangeTheSelection() {
		var edit = line();
		edit.draw(2, false, null, at(20, 10), VALID);
		edit.draw(3, false, null, at(30, 10), VALID);
		edit.select(0, true);
		edit.choosePreset("underpass", true);
		edit.toggle(1);
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () -> edit.drawSnapped(4, false, at(30, 0), at(6, 0), 0, VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.drawSnapped(4, false, at(30, 0), at(10, 0), 0, VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.drawSnapped(4, false, at(30, 0), at(6, -2), 0, VALID));
		assertThrows(IllegalArgumentException.class, () -> edit.draw(4, false, at(30, 20), at(30, 10), VALID));
		assertEquals(before, edit.snapshot());
		assertEquals(2, edit.size());
		assertTrue(edit.includes(0));
		assertEquals(1, edit.selected);
	}

	@Test void staleMidpointHeightCannotIntroduceVerticalSegmentAtAnEndpoint() {
		var edit = line();
		edit.move(0, at(0, 0).up(3), VALID);
		edit.draw(2, false, null, at(20, 10), VALID);
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () ->
			edit.drawSnapped(3, false, at(0, 10), at(0, 0), 0, VALID));
		assertEquals(before, edit.snapshot());
	}

	@Test void implicitElbowAndExistingStationRejectSideEntryButElevatedRunCanOverlap() {
		var edit = new RouteDraft();
		edit.insert(at(0, 0), 0);
		edit.insert(at(10, 8), 1);
		edit.insert(at(20, 8), 2);
		assertThrows(IllegalArgumentException.class, () -> edit.draw(2, false, at(20, 0), at(0, 0), VALID));
		edit.points.set(0, new Point(at(0, 0), true, true, ""));
		edit.insert(at(20, -5), 3);
		assertThrows(IllegalArgumentException.class, () -> edit.draw(3, false, at(0, -5), at(0, 0), VALID));
		edit.insert(at(0, -5).up(7), 4);
		edit.insert(at(0, 0).up(7), 5);
		edit.draw(5, false, null, at(10, 0).up(7), VALID);
		assertEquals(6, edit.selected);
	}

	@Test void translateAndPastePreserveSurveyedJunctionsIncludingLabelsOnOtherOldPositions() {
		var edit = line();
		edit.names.put(at(5, 0).asLong(), "西口");
		edit.names.put(at(15, 0).asLong(), "东口");
		edit.selectAll();
		var copy = edit.copy();
		edit.translate(new BlockPos(10, 0, 0), VALID);
		assertEquals(Map.of(at(15, 0).asLong(), "西口", at(25, 0).asLong(), "东口"), edit.names);
		edit.paste(copy, at(30, 0), VALID);
		assertEquals(4, edit.names.size());
		assertEquals("西口", edit.names.get(at(35, 0).asLong()));
		assertEquals("东口", edit.names.get(at(45, 0).asLong()));
	}

	@Test void labelCollisionsRejectTheWholeMoveOrPaste() {
		var edit = line();
		edit.names.put(at(5, 0).asLong(), "西口");
		edit.names.put(at(15, 0).asLong(), "东口");
		edit.select(0, true);
		var before = edit.snapshot();
		assertThrows(IllegalArgumentException.class, () -> edit.paste(edit.copy(), at(10, 0), VALID));
		edit.toggle(1);
		assertThrows(IllegalArgumentException.class, () -> edit.translate(new BlockPos(10, 0, 0), VALID));
		assertEquals(before, edit.snapshot());
	}

	@Test void protectJunctionsRetainsBothLinesOfAnAutomaticCrossing() {
		var edit = line();
		edit.draw(2, false, null, at(20, 12), VALID);
		edit.draw(3, false, null, at(5, 12), VALID);
		edit.draw(4, false, null, at(5, -8), VALID);
		var locks = Set.of(at(5, 0));
		var moved = Orthogonal.move(edit.points, 0, new BlockPos(0, 0, 3), true);
		assertThrows(IllegalArgumentException.class, () -> RouteDraft.protectJunctions(edit.points, moved, locks));
		var detour = Orthogonal.detour(edit.points, 0, 1, new BlockPos(0, 0, 3));
		assertThrows(IllegalArgumentException.class, () -> RouteDraft.protectJunctions(edit.points, detour, locks));
		var extended = Orthogonal.move(edit.points, 0, new BlockPos(-6, 0, 0), false);
		assertDoesNotThrow(() -> RouteDraft.protectJunctions(edit.points, extended, locks));
		assertDoesNotThrow(() -> RouteDraft.protectJunctions(edit.points, moved, Set.of(at(5, 0).up(8))));
	}

	@Test void protectJunctionsHonorsImplicitTurnsAndStrandBoundaries() {
		var edit = line();
		edit.draw(2, false, null, at(20, 8), VALID);
		edit.draw(1, true, null, at(10, 12), VALID);
		edit.insert(at(0, 20), 6);
		var points = edit.points;
		var shifted = Orthogonal.move(points, 6, new BlockPos(2, 0, 0), false);
		assertThrows(IllegalArgumentException.class, () -> RouteDraft.protectJunctions(points, shifted, Set.of(at(0, 16))));
		var main = Orthogonal.move(points, 3, new BlockPos(0, 0, 6), false);
		assertDoesNotThrow(() -> RouteDraft.protectJunctions(points, main, Set.of(at(15, 8), at(10, 0))));
	}
}
