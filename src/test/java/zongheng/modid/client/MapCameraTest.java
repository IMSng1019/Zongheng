package zongheng.modid.client;

import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.math.BlockPos;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MapCameraTest {
	private final MapCamera cam = new MapCamera();
	private final BlockPos point = new BlockPos(-17, 73, -32);

	@Test void pinnedOffCenterPointKeepsItsScreenPositionThroughTurnsAndBookmarks() {
		cam.orbit=true;
		cam.focus(point.north(4).down(3));
		cam.layout(111,332,190);
		cam.zoom=11;
		cam.pin(point);
		for (boolean perspective:new boolean[]{false,true}) {
			int px=cam.px(point),py=cam.py(point);
			cam.projection(perspective);
			assertEquals(px,cam.px(point));
			assertEquals(py,cam.py(point));
			cam.pan(17,-5);
			assertEquals(px+17,cam.px(point));
			assertEquals(py-5,cam.py(point));
			cam.wheel(273,123,2);
			double x=cam.sx(point.getX(),point.getY(),point.getZ());
			double y=cam.sy(point.getX(),point.getY(),point.getZ());
			var state=cam.snapshot();
			cam.rotate(55,-43);
			assertEquals(x,cam.sx(point.getX(),point.getY(),point.getZ()),1e-8);
			assertEquals(y,cam.sy(point.getX(),point.getY(),point.getZ()),1e-8);
			for (int axis=0;axis<3;axis++) for (int sign:new int[]{1,-1}) {
				cam.align(axis,sign);
				cam.finishTransition();
				assertEquals(x,cam.sx(point.getX(),point.getY(),point.getZ()),1e-8);
				assertEquals(y,cam.sy(point.getX(),point.getY(),point.getZ()),1e-8);
				assertEquals(axis==0?sign:0,cam.facingX());
				assertEquals(axis==1?sign:0,cam.facingY());
				assertEquals(axis==2?sign:0,cam.facingZ());
				assertEquals(axis!=1,cam.side());
				assertEquals(axis==1,cam.canProject(x,y,point.getY()));
			}
			cam.focus(point.down(40));
			assertNull(cam.pivot());
			cam.restore(state);
			assertEquals(state,cam.snapshot());
			assertEquals(point,cam.pivot());
			assertEquals(x,cam.sx(point.getX(),point.getY(),point.getZ()),1e-8);
			assertEquals(y,cam.sy(point.getX(),point.getY(),point.getZ()),1e-8);
		}
	}

	@Test void workshopPanKeepsGridElevationAndTopViewKeepsTheBlockUnderThePointer() {
		cam.focus(point);
		cam.zoom=8;
		for (boolean orbit:new boolean[]{true,false}) {
			cam.orbit=orbit;
			cam.layout(300,240);
			int x=cam.px(point),y=cam.py(point);
			cam.pan(12,-7);
			assertEquals(point.getY(),cam.y);
			assertEquals(x+12,cam.px(point));
			assertEquals(y-7,cam.py(point));
			cam.wheel(x+12,y-7,2);
			assertEquals(point.getY(),cam.y);
			assertEquals(point,cam.ground(x+12,y-7,point.getY()));
		}
	}

	@Test void repeatedShortcutsAndProjectionTogglesPreserveThePinnedPosition() {
		cam.focus(point);
		cam.zoom=14;
		cam.orbit=true;
		cam.projection(true);
		cam.layout(300,220);
		var p=point.south(3).east(2);
		cam.pin(p);
		int u=cam.px(p),v=cam.py(p);
		cam.align(2,1);
		cam.align(0,-1);
		cam.finishTransition();
		assertEquals(-1,cam.facingX());
		assertEquals(u,cam.px(p));
		assertEquals(v,cam.py(p));
		for (boolean orbit:new boolean[]{false,true}) {
			cam.orbit=orbit;
			cam.layout(300,220);
			assertEquals(u,cam.px(p));
			assertEquals(v,cam.py(p));
		}
	}

	@Test void nearPlaneClipsWholeCellsAndFarPointsDoNotWrapBackOnScreen() {
		cam.layout(220,146);
		cam.focus(point);
		cam.orbit=true;
		cam.projection(true);
		cam.zoom=58;
		cam.align(2,1);
		cam.finishTransition();
		assertTrue(cam.visibleCell(point.south(3)));
		assertTrue(cam.visible(point.south(4)));
		assertFalse(cam.visibleCell(point.south(4)));
		cam.projection(false);
		cam.zoom=64;
		cam.focus(new BlockPos(-29_999_990,75,0));
		assertTrue(cam.px(new BlockPos(29_999_990,75,0))>cam.width());
	}

	@Test void secondaryViewUsesGlobalCoordinatesAndIndependentVisibilityKeys() {
		cam.focus(point);
		cam.layout(223,223,160);
		assertEquals(334,cam.px(point));
		assertTrue(cam.inside(223,ToolScreen.HEADER));
		assertFalse(cam.inside(222,ToolScreen.HEADER));
		assertFalse(cam.inside(446,ToolScreen.HEADER));
		var secondary=cam.view(60);
		cam.layout(223,160);
		assertNotEquals(secondary,cam.view(60));
		assertEquals(111,cam.px(point));
	}

	@Test void perspectiveMeshCentersMatchRaysAndGroundAtLargeCoordinates() {
		var origin=new BlockPos(29_999_872,-48,-29_999_888);
		var p=origin.add(11,7,14);
		cam.focus(p.north(5).up(3));
		cam.orbit=true;
		cam.projection(true);
		cam.layout(171,320,196);
		cam.zoom=16;
		for (int i=0;i<4;i++) {
			double mx=cam.sx(p.getX(),p.getY(),p.getZ()),my=cam.sy(p.getX(),p.getY(),p.getZ());
			var projected=cam.transform(new Matrix4f(),origin,false).transformProject(new Vector3f(11.5f,7.5f,14.5f));
			assertEquals(mx,projected.x,.001);
			assertEquals(my,projected.y,.001);
			var ray=cam.ray(mx,my,cam.depth(p));
			assertEquals(p.getX()+.5,ray.x,1e-6);
			assertEquals(p.getY()+.5,ray.y,1e-6);
			assertEquals(p.getZ()+.5,ray.z,1e-6);
			assertEquals(p,cam.ground(mx,my,p.getY()));
			assertEquals(new BlockPos(2,0,0),cam.planarOffset(p,cam.sx(p.getX()+2,p.getY(),p.getZ())-mx,
				cam.sy(p.getX()+2,p.getY(),p.getZ())-my));
			cam.rotate(Math.PI/.024,0);
		}
	}

	@Test void perspectiveUsesDepthForSegmentPickingAndRejectsTheBackOfTheCamera() {
		cam.layout(320,192);
		cam.focus(point);
		cam.orbit=true;
		cam.projection(true);
		cam.zoom=20;
		cam.align(2,1);
		cam.finishTransition();
		assertFalse(cam.visible(point.south(24)));
		var a=point.north(8).west(4);
		var b=point.south(8).east(4);
		assertTrue(cam.scaleAt(b)>cam.scaleAt(a));
		double ax=cam.sx(a.getX(),a.getY(),a.getZ()),bx=cam.sx(b.getX(),b.getY(),b.getZ());
		assertEquals(.5,cam.segmentFraction(a,b,(cam.px(point)-ax)/(bx-ax)),1e-8);
		cam.fit(List.of(a,b,point.south(24)));
		for (var p:List.of(a,b,point.south(24))) {
			assertTrue(cam.visible(p));
			assertTrue(cam.inside(cam.px(p),cam.py(p)));
		}
	}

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

	@Test void sectionMatrixMatchesBlockCentersAndFlatTerrainAtLargeCoordinates() {
		var origin=new BlockPos(29_999_872,-48,-29_999_888);
		var p=origin.add(11,7,14);
		cam.focus(p.up(3));
		cam.zoom=19.7;
		for (boolean orbit:new boolean[]{false,true}) {
			cam.orbit=orbit;
			cam.layout(285,198);
			cam.pan(-15,12);
			for (int i=0;i<4;i++) {
				var center=new Vector3f(11.5f,7.5f,14.5f);
				cam.transform(new Matrix4f(),origin,false).transformPosition(center);
				assertEquals(cam.sx(p.getX(),p.getZ()),center.x,1e-3);
				assertEquals(cam.sy(p.getX(),p.getY(),p.getZ()),center.y,1e-3);
				assertEquals(140+cam.depth(p)*.08,center.z,1e-3);
				var top=new Vector3f(11.5f,8,14.5f);
				cam.transform(new Matrix4f(),origin,true).transformPosition(top);
				assertEquals(center.x,top.x,1e-3);
				assertEquals(cam.sy(p.getX(),p.getY()+.5,p.getZ()),top.y,1e-3);
				assertEquals(0,top.z,1e-3);
				cam.rotate(Math.PI/.024,0);
			}
		}
	}

	@Test void statusMeshEmitsOneTopFaceOrThreeVisibleFacesPerCell() {
		cam.focus(point);
		cam.zoom=16;
		var buffer=new BufferBuilder(256);
		for (boolean orbit:new boolean[]{false,true}) {
			cam.orbit=orbit;
			cam.layout(300,200);
			buffer.begin(VertexFormat.DrawMode.QUADS,VertexFormats.POSITION_COLOR);
			cam.voxel(buffer,new Matrix4f(),point,ToolScreen.RED);
			var data=buffer.end();
			try {
				assertEquals(orbit?12:4,data.getParameters().vertexCount());
				if (!orbit) {
					assertEquals(cam.px(point)+7.5,data.getVertexBuffer().getFloat(0),.001);
					assertEquals(cam.py(point)+7.5,data.getVertexBuffer().getFloat(4),.001);
				}
			} finally {
				data.release();
			}
		}
		buffer.close();
	}
}
