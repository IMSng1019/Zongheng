package zongheng.modid.client;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.Cell;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Cell stone(BlockPos p) {
		return new Cell(p, Blocks.STONE.getDefaultState(), "路基", false, false);
	}

	@Test void topDownPickOwnsJustOneColumnAtGridEdges() {
		var origin = new BlockPos(-17, 63, -15);
		var west = stone(origin);
		var east = stone(origin.east());
		var above = stone(east.pos().up());
		var plan = new Blueprint(List.of(west, east, above));
		var cam = new MapCamera();
		cam.focus(origin);
		cam.layout(300, 200);
		cam.zoom = 16;
		var clip = new Clip();
		double x = cam.px(origin) + 8, y = cam.py(origin);
		assertEquals(east.pos(), cam.ground(x, y, 63));
		assertEquals(List.of(above, east), plan.pick(cam, x, y, clip, false, true, null));
		clip.cutAt(63);
		assertEquals(List.of(east), plan.pick(cam, x, y, clip, false, true, null));
		assertEquals(List.of(west), plan.pick(cam, x - .01, y, clip, false, true, null));
	}

	@Test void closeViewRetainsAllVisibleBlocksOfDensePlans() {
		var cells = IntStream.range(0, 81 * 84)
			.mapToObj(i -> stone(new BlockPos(i % 81, 64, i / 81))).toList();
		var scene = new Blueprint(cells);
		var cam = new MapCamera();
		cam.focus(new BlockPos(40, 64, 42));
		cam.layout(960, 720);
		cam.zoom = 8;
		var clip = new Clip();
		assertEquals(cells.size(), scene.collect(cam, 960, 720, clip, false, false).size());
		cam.zoom = .8;
		assertTrue(scene.collect(cam, 960, 720, clip, false, false).size() < cells.size());
	}

	@Test void denseSolidsCullOnlyBuriedCellsAndRespectCutawaysAndPlayback() {
		var cells = IntStream.range(0, 18 * 18 * 18)
			.mapToObj(i -> stone(new BlockPos(i % 18, i / 324, i / 18 % 18))).toList();
		var scene = new Blueprint(cells);
		var cam = new MapCamera();
		cam.focus(new BlockPos(9, 9, 9));
		cam.layout(500, 500);
		cam.zoom = 8;
		var clip = new Clip();
		var top = scene.collect(cam, 500, 500, clip, false, false);
		assertEquals(324, top.size());
		assertTrue(top.stream().allMatch(c -> c.pos().getY() == 17));
		assertEquals(18, scene.pick(cam, cam.px(BlockPos.ORIGIN), cam.py(BlockPos.ORIGIN), clip, false, true, null).size());
		clip.cutAt(15);
		assertTrue(scene.collect(cam, 500, 500, clip, false, false).stream().allMatch(c -> c.pos().getY() == 15));
		assertEquals(16 * 324, scene.collect(cam, 500, 500, clip, false, true).size());
		clip.reset();
		cam.orbit = true;
		cam.layout(500, 500);
		var front = scene.collect(cam, 500, 500, clip, false, false);
		assertEquals(18 * 18 * 18 - 17 * 17 * 17, front.size());
		assertTrue(front.stream().allMatch(c -> c.pos().getX() == 17 || c.pos().getY() == 17 || c.pos().getZ() == 17));
		cam.rotate(Math.PI / .012, 0);
		var back = scene.collect(cam, 500, 500, clip, false, false);
		assertTrue(back.stream().allMatch(c -> c.pos().getX() == 0 || c.pos().getY() == 17 || c.pos().getZ() == 0));
	}

	@Test void statusCubeAndNativeModelUseTheirOwnHitGeometry() {
		var p = new BlockPos(4, 75, 21);
		var post = new Cell(p, Blocks.OAK_FENCE.getDefaultState(), "护栏", false, false);
		var road = stone(p.down());
		var scene = new Blueprint(List.of(road, post));
		var cam = new MapCamera();
		cam.focus(p);
		cam.layout(285, 198);
		cam.zoom = 20;
		var clip = new Clip();
		int x = cam.px(p) + 8, y = cam.py(p);
		assertEquals(List.of(road), scene.pick(cam, x, y, clip, false, true, null));
		assertEquals(List.of(post, road), scene.pick(cam, x, y, clip, false, false, null));
	}
}
