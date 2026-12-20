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

	@Test void alternatingPanesKeepIndependentVisibilityAndPickCaches() {
		var p=new BlockPos(16,64,-15);
		var low=stone(p);
		var high=stone(p.up());
		var plan=new Blueprint(List.of(low,high));
		var left=new MapCamera();
		left.layout(140,192);
		left.focus(p);
		left.zoom=9;
		var right=new MapCamera();
		right.layout(144,140,192);
		right.focus(p);
		right.zoom=9;
		right.align(1,-1);
		right.finishTransition();
		var clip=new Clip();
		var top=plan.collect(left,140,192,clip,false,false);
		var hit=plan.pick(left,left.px(p),left.py(p),clip,false,true,null);
		var bottom=plan.collect(right,140,192,clip,false,false);
		assertEquals(low,plan.pick(right,right.px(p),right.py(p),clip,false,true,null).get(0));
		assertEquals(List.of(high),top);
		assertEquals(List.of(low),bottom);
		assertSame(top,plan.collect(left,140,192,clip,false,false));
		assertSame(hit,plan.pick(left,left.px(p),left.py(p),clip,false,true,null));
	}

	@Test void splitViewportPicksNearToFarFromBelowAndFromTheSide() {
		var p=new BlockPos(15,65,-15);
		var a=stone(p);
		var b=stone(p.east());
		var c=stone(p.down());
		var plan=new Blueprint(List.of(a,b,c));
		var cam=new MapCamera();
		cam.layout(360,264,192);
		cam.focus(p);
		cam.zoom=14;
		var clip=new Clip();
		for (boolean perspective:new boolean[]{false,true}) {
			cam.projection(perspective);
			cam.align(0,1);
			cam.finishTransition();
			var east=plan.collect(cam,264,192,clip,false,false);
			assertTrue(east.contains(b));
			if (!perspective) assertFalse(east.contains(a));
			assertEquals(List.of(b,a),plan.pick(cam,cam.px(p),cam.py(p),clip,false,true,null));
			cam.align(1,-1);
			cam.finishTransition();
			var bottom=plan.collect(cam,264,192,clip,false,false);
			assertTrue(bottom.contains(c));
			if (!perspective) assertFalse(bottom.contains(a));
			assertEquals(List.of(c,a),plan.pick(cam,cam.px(p),cam.py(p),clip,false,true,null));
		}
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

	@Test void orbitKeepsDenseModelsAndTheirOutlinePicksWhenZoomedOut() {
		var cells=new java.util.ArrayList<Cell>();
		for (int z=-33;z<=33;z++) for (int x=-33;x<=33;x++)
			cells.add(stone(new BlockPos(x,64,z)));
		var p=new BlockPos(0,65,0);
		cells.add(new Cell(p,Blocks.OAK_FENCE.getDefaultState(),"护栏",false,false));
		var scene=new Blueprint(cells);
		var cam=new MapCamera();
		cam.focus(p);
		cam.align(1,1);
		cam.finishTransition();
		cam.layout(480,360);
		cam.zoom=2.5;
		var clip=new Clip();
		assertTrue(cam.orbit);
		assertEquals(cells.size(),scene.collect(cam,480,360,clip,false,false).size());
		// A hit in the empty part of the fence cube must reach the floor.
		var hits=scene.pick(cam,cam.px(p)+1,cam.py(p),clip,false,true,null);
		assertEquals(List.of(stone(p.down())),hits);
	}

	@Test void threeTimesFartherStillShowsDenseModelsAndPicksThroughFenceGaps() {
		var cells=new java.util.ArrayList<Cell>();
		for (int z=-75;z<=75;z++) for (int x=-75;x<=75;x++)
			cells.add(stone(new BlockPos(x,64,z)));
		var p=new BlockPos(0,65,0);
		cells.add(new Cell(p,Blocks.OAK_FENCE.getDefaultState(),"护栏",false,false));
		var scene=new Blueprint(cells);
		var cam=new MapCamera();
		cam.focus(p);
		cam.align(1,1);
		cam.finishTransition();
		cam.layout(480,360);
		cam.zoom=2.5/3;
		var clip=new Clip();
		for (boolean perspective:new boolean[]{false,true}) {
			cam.projection(perspective);
			assertEquals(cells.size(),scene.collect(cam,480,360,clip,false,false).size());
			var hits=scene.pick(cam,cam.px(p)+cam.zoom*.4,cam.py(p),clip,false,true,null);
			assertEquals(List.of(stone(p.down())),hits);
		}
		cam.zoom=2.5/8;
		assertTrue(scene.collect(cam,480,360,clip,false,false).size()<cells.size());
		cam.detailDistance=8;
		assertEquals(cells.size(),scene.collect(cam,480,360,clip,false,false).size());
		assertEquals(65536,Blueprint.modelLimit(cam));
		cam.orbit=false;
		assertEquals(4096,Blueprint.modelLimit(cam));
		assertFalse(cam.modelScale());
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

	@Test void smallPlansCullAcrossSectionBoundariesWithoutLosingLowerPicks() {
		var bottom=stone(new BlockPos(-1,63,-1));
		var top=stone(bottom.pos().up());
		var scene=new Blueprint(List.of(bottom,top));
		var cam=new MapCamera();
		cam.focus(bottom.pos());
		cam.layout(300,200);
		cam.zoom=16;
		var clip=new Clip();
		assertEquals(List.of(top),scene.collect(cam,300,200,clip,false,false));
		assertEquals(List.of(top,bottom),scene.pick(cam,cam.px(top.pos()),cam.py(top.pos()),clip,false,true,null));
		assertEquals(List.of(bottom,top),scene.collect(cam,300,200,clip,false,true));
		clip.cutAt(63);
		assertEquals(List.of(bottom),scene.collect(cam,300,200,clip,false,false));
		clip.reset();
		cam.orbit=true;
		cam.layout(300,200);
		assertEquals(List.of(bottom,top),scene.collect(cam,300,200,clip,false,false));
	}

	@Test void transparentAndPartialBlocksNeverHideTheFloor() {
		var base=stone(new BlockPos(0,63,0));
		var cam=new MapCamera();
		cam.layout(300,200);
		cam.zoom=16;
		for (var block:List.of(Blocks.GLASS,Blocks.OAK_FENCE,Blocks.RAIL)) {
			var above=new Cell(base.pos().up(),block.getDefaultState(),"测试",false,false);
			var scene=new Blueprint(List.of(base,above));
			assertEquals(List.of(base,above),scene.collect(cam,300,200,new Clip(),false,false));
		}
	}

	@Test void meshCandidatesIncludeOnlyExposedStaticModelsInsideTheSlice() {
		var p=new BlockPos(-16,63,0);
		var floor=stone(p);
		var cap=stone(p.up());
		var rail=new Cell(p.east(),Blocks.RAIL.getDefaultState(),"铁轨",false,false);
		var chest=new Cell(p.east(2),Blocks.CHEST.getDefaultState(),"设备",false,false);
		var glass=new Cell(p.east(3),Blocks.BLUE_STAINED_GLASS.getDefaultState(),"染色玻璃",false,false);
		var scene=new Blueprint(List.of(floor,cap,rail,chest,glass));
		var cam=new MapCamera();
		cam.layout(300,200);
		cam.focus(p);
		cam.zoom=16;
		var clip=new Clip();
		var cells=new java.util.ArrayList<Cell>();
		scene.collect(cam,300,200,clip,false,false);
		for (var section:scene.activeSections()) cells.addAll(scene.staticModels(section,cam,clip));
		assertEquals(List.of(rail,cap),cells);
		cells.clear();
		clip.cutAt(63);
		clip.max[0]=p.getX();
		scene.collect(cam,300,200,clip,false,false);
		for (var section:scene.activeSections()) cells.addAll(scene.staticModels(section,cam,clip));
		assertEquals(List.of(floor),cells);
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

	@Test void crossingAQuadrantOnlyChangesTheBatchWhoseFacesAreRevealed() {
		var p=new BlockPos(3,3,3);
		var lower=stone(p);
		var isolated=stone(p.east(16));
		var scene=new Blueprint(List.of(lower,stone(p.up()),stone(p.east()),stone(p.south()),isolated));
		var cam=new MapCamera();
		cam.orbit=true;
		cam.layout(500,500);
		cam.zoom=8;
		var clip=new Clip();
		scene.collect(cam,500,500,clip,false,false);
		var a=scene.activeSections().get(0);
		var b=scene.activeSections().get(1);
		var first=scene.staticModels(a,cam,clip);
		var second=scene.staticModels(b,cam,clip);
		assertFalse(first.contains(lower));
		assertEquals(List.of(isolated),second);
		cam.rotate(Math.PI/.012,0);
		assertTrue(scene.staticModels(a,cam,clip).contains(lower));
		assertEquals(second,scene.staticModels(b,cam,clip));
	}
}
