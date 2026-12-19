package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.client.RouteTools.Axis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RouteLayersTest {
	private final MapCamera camera=new MapCamera();
	private final RouteDraft edit=new RouteDraft();
	private final Clip clip=new Clip();
	private final RouteCanvas canvas=new RouteCanvas(null,camera,edit,clip,Map.of());
	private final RouteLayers layers=canvas.layers;
	private final RouteTools tools=new RouteTools(edit,camera,canvas,clip);
	private final BlockPos origin=new BlockPos(0,64,0);

	private Point point(BlockPos p) { return new Point(p,false,true,""); }

	@BeforeEach void setup() {
		camera.focus(origin);
		camera.zoom=12;
		camera.layout(0,640,400);
		edit.points.addAll(List.of(point(origin.west(10)),point(origin),new Point(origin.east(10),true,true,""),
			new Point(origin,false,true,"",true),point(origin.south(10))));
	}

	private View plan() {
		var centers=new ArrayList<BlockPos>();
		for (int i=-10;i<=10;i++) centers.add(origin.add(i,0,0));
		for (int i=0;i<=10;i++) centers.add(origin.south(i));
		var station=origin.east(10);
		String source="站台 · 旋转90° · "+station.toShortString()+" · 站道取自 直线";
		var cells=List.of(new Cell(origin.west(6),null,"主线",false,false),
			new Cell(origin.south(7),null,"支线",false,false),
			new Cell(origin,null,"道岔 · 旋转0° · "+origin.toShortString(),false,false),
			new Cell(station,null,source,false,false),new Cell(station.south(8),null,source,false,false));
		var plan=new Plan(cells,List.of(),List.of(),centers,List.of(),List.of(origin));
		var summary=new Summary("test","","",edit.snapshot(),1,Stage.DRAFT,true,false,"","",0,0);
		return new View(summary,plan,null,Map.of(),Map.of(),Map.of(),Map.of(),Set.of(),Set.of(),Set.of(),Set.of(),0,0,List.of());
	}

	@Test void hiddenStrandsAreExcludedFromGeometryPicksAndBlueprintButNotWorldProjection() {
		var view=plan();
		var onBranch=origin.south(7);
		int x=camera.px(onBranch),y=camera.py(onBranch);
		assertEquals(3,tools.pick(view,x,y,64,false).leg());
		var visibleKey=layers.modelClip().key();
		layers.toggleHidden(4);
		layers.prepare(view);
		assertNull(tools.pick(view,x,y,64,false));
		assertNull(tools.pick(null,x,y,64,false));
		assertFalse(layers.handle(4));
		assertFalse(layers.leg(3));
		assertNotEquals(visibleKey,layers.modelClip().key());
		assertFalse(layers.modelClip().contains(onBranch));
		assertTrue(clip.contains(onBranch));
		assertTrue(layers.modelClip().contains(origin));
		assertTrue(layers.modelClip().contains(origin.west(6)));
		layers.selectAll();
		assertEquals(3,edit.size());
		layers.toggleHidden(4);
		layers.prepare(view);
		assertTrue(layers.modelClip().contains(onBranch));
		assertEquals(visibleKey,layers.modelClip().key());
	}

	@Test void protectedBranchSurvivesInsertionsOnMainAndRejectsIndirectChanges() {
		layers.toggleLock(4);
		var original=edit.snapshot();
		edit.insert(origin.west(5),1);
		assertDoesNotThrow(()->layers.validate(original,edit.snapshot()));
		layers.changed();
		assertTrue(layers.locked(5));
		assertFalse(layers.locked(3));
		var inserted=edit.snapshot();
		edit.points.set(5,point(origin.south(11)));
		assertThrows(IllegalArgumentException.class,()->layers.validate(inserted,edit.snapshot()));
	}

	@Test void isolationKeepsOneMachineAndRestoresOriginalCameraAndSeparateCutawayCeiling() {
		var view=plan();
		var station=origin.east(10);
		clip.max[1]=77;
		clip.cutAt(65);
		camera.pin(origin.west(10));
		var saved=camera.snapshot();
		var state=clip.snapshot();
		layers.enterLocal(camera,2,2,true);
		layers.prepare(view);
		assertTrue(layers.handle(2));
		assertFalse(layers.leg(1));
		assertFalse(layers.junction(origin));
		assertTrue(layers.modelClip().contains(station.south(8)));
		assertFalse(layers.modelClip().contains(origin.west(6)));
		assertFalse(layers.modelClip().contains(origin));
		camera.pan(234,123);
		layers.leaveLocal();
		layers.prepare(view);
		assertEquals(state,clip.snapshot());
		assertEquals(saved,camera.snapshot());
		assertTrue(layers.modelClip().contains(origin.west(6)));
	}

	@Test void isolatedLegExcludesOtherArmsAndIncomingBranch() {
		layers.enterLocal(camera,0,1,false);
		layers.prepare(plan());
		assertTrue(layers.leg(0));
		assertFalse(layers.leg(1));
		assertFalse(layers.leg(3));
		assertTrue(layers.modelClip().contains(origin.west(6)));
		assertFalse(layers.modelClip().contains(origin.south(7)));
		assertFalse(layers.modelClip().contains(origin.east(10)));
		assertTrue(layers.modelClip().contains(origin));
	}

	@Test void insertionAndUndoKeepBothEndsOfAnIsolatedLegAndNeverExposeItsNeighbors() {
		layers.enterLocal(camera,0,1,false);
		var initial=edit.snapshot();
		edit.insert(origin.west(5),1);
		assertDoesNotThrow(()->layers.validate(initial,edit.snapshot()));
		layers.changed();
		assertTrue(layers.leg(0));
		assertTrue(layers.leg(1));
		assertFalse(layers.leg(2));
		assertFalse(layers.handle(3));
		var inserted=edit.snapshot();
		edit.points.set(3,point(origin.east(13)));
		assertThrows(IllegalArgumentException.class,()->layers.validate(inserted,edit.snapshot()));
		edit.load(initial);
		layers.changed();
		assertTrue(layers.isolated());
		assertTrue(layers.leg(0));
		assertFalse(layers.leg(1));
		assertTrue(layers.handle(edit.selected));
	}

	@Test void appendingNewBranchReleasesIsolationAndLockProtectsAutomaticIntersectionNames() {
		var initial=edit.snapshot();
		layers.enterLocal(camera,0,1,false);
		edit.points.add(new Point(origin,false,true,"",true));
		edit.points.add(point(origin.north(10)));
		assertDoesNotThrow(()->layers.validate(initial,edit.snapshot()));
		layers.changed();
		assertFalse(layers.isolated());
		assertTrue(layers.leg(5));
		layers.toggleHidden(3);
		var withBranch=edit.snapshot();
		edit.names.put(origin.south(7).asLong(),"中途接入");
		assertThrows(IllegalArgumentException.class,()->layers.validate(withBranch,edit.snapshot()));
	}

	@Test void pickingAndMovingAccountForPerspectiveAndOffsetViewport() {
		camera.orbit=true;
		camera.layout(280,380,360);
		camera.projection(true);
		BlockPos p=origin.west(7);
		assertEquals(p,tools.pick(null,camera.px(p),camera.py(p),64,false).pos());
		assertEquals(p,canvas.snapReference(List.of(origin.west(14),origin.east(14)),camera.px(p),camera.py(p)));
		for (var a:Axis.values()) {
			var offset=a==Axis.PLANE?new BlockPos(4,0,3):RouteTools.vector(a,5);
			var q=p.add(offset);
			double dx=camera.sx(q.getX(),q.getY(),q.getZ())-camera.sx(p.getX(),p.getY(),p.getZ());
			double dy=camera.sy(q.getX(),q.getY(),q.getZ())-camera.sy(p.getX(),p.getY(),p.getZ());
			assertEquals(offset,tools.displacement(a,dx,dy,p));
		}
	}

	@Test void trueSideViewPicksPitchedGeometryWithoutGroundInversion() {
		camera.align(2,1);
		camera.finishTransition();
		assertTrue(camera.side());
		edit.points.set(0,point(origin.west(10).up(4)));
		var grade=origin.west(5).up(2);
		assertEquals(grade,tools.pick(null,camera.px(grade),camera.py(grade),64,false).pos());
		assertEquals(BlockPos.ORIGIN,tools.displacement(Axis.Z,200,200,grade));
		assertEquals(new BlockPos(2,0,0),tools.displacement(Axis.X,24,12,grade));
	}
}
