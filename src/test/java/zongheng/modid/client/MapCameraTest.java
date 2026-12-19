package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MapCameraTest {
	private final MapCamera cam = new MapCamera();
	private final BlockPos point = new BlockPos(-17, 73, -32);

	@Test void adjacentBlockIsFreeEvenAtTheFirstDetailZoom() {
		cam.focus(point);
		cam.zoom = 5;
		cam.layout(285, 198);
		var canvas = new RouteCanvas(null, cam, new RouteDraft(), new Clip(), Map.of());
		assertTrue(canvas.hit(cam.px(point), cam.py(point), point, 0));
		assertFalse(canvas.hit(cam.px(point.east()), cam.py(point), point, 0));
		assertFalse(canvas.hit(cam.px(point), cam.py(point.north()), point, 0));
		assertFalse(canvas.near(cam.px(point), cam.py(point.south()), point.west(), point.east()));
	}

	@Test void detailZoomUsesOneGridSquareAndOneSurfaceSamplePerBlock() {
		cam.layout(960, 540);
		for (var orbit : new boolean[]{false, true}) {
			cam.orbit = orbit;
			cam.layout(960, 540);
			cam.zoom = 5;
			assertEquals(1, cam.gridStep());
			assertEquals(1, cam.surfaceStride());
			cam.zoom = .01;
			assertTrue(cam.gridStep() >= 16);
			assertTrue(cam.surfaceStride() > 1);
		}
	}

	@Test void orbitSnapsOnTheLineButLeavesTheNextRowFree() {
		cam.focus(point);
		cam.orbit = true;
		cam.zoom = 16;
		cam.layout(285, 198);
		cam.rotate(-.68 / .012, -30);
		var canvas = new RouteCanvas(null, cam, new RouteDraft(), new Clip(), Map.of());
		var reference = List.of(point.west(8), point.east(8));
		assertEquals(point, canvas.snapReference(reference, cam.px(point), cam.py(point)));
		assertNull(canvas.snapReference(reference, cam.px(point), cam.py(point.south())));
	}

	@Test void estimatedSlopeKeepsLevelApproachesAndWorksInReverse() {
		var end = point.east(16).up(2);
		for (int i = 0; i <= 16; i++) {
			var expected = point.east(i).up(i < 8 ? 0 : i < 12 ? 1 : 2);
			assertEquals(expected, RouteCanvas.estimate(point, end, 16, 8, i));
			assertEquals(expected, RouteCanvas.estimate(end, point, 16, 8, 16-i));
		}
	}

	@Test void editingPlaneAndBlockEdgesAgreeAfterPanningAndRotating() {
		cam.orbit = true;
		cam.focus(point.down(4));
		cam.zoom = 13.8;
		cam.layout(285, 198);
		cam.pan(17, -9);
		for (int turn = 0; turn < 4; turn++) {
			double z = point.getZ() - .49;
			for (double offset : new double[]{-.51, -.49, .49, .51}) {
				double x = point.getX() + offset;
				assertEquals(point.add((int)Math.round(offset), 0, 0),
					cam.ground(cam.sx(x, z), cam.sy(x, point.getY(), z), point.getY()));
			}
			cam.rotate(Math.PI / .024, 0);
		}
	}
}
