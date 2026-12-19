package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.client.Inference.*;
import zongheng.modid.client.RoutePattern.Turn;
import zongheng.modid.client.RouteTools.Axis;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ModelingTest {
	private final MapCamera cam=new MapCamera();
	private final RouteDraft edit=new RouteDraft();
	private final Clip clip=new Clip();
	private final RouteCanvas canvas=new RouteCanvas(null,cam,edit,clip,Map.of());
	private final RouteLayers layers=canvas.layers;
	private final Inference inference=layers.modeling.inference;
	private final RouteSelection selection=new RouteSelection(edit,layers,clip);
	private final RouteTools tools=new RouteTools(edit,cam,canvas,clip);

	@BeforeEach void layout() {
		cam.zoom=10;
		cam.focus(at(0,0));
		cam.layout(640,460);
	}

	private static BlockPos at(int x,int z) { return new BlockPos(x,64,z); }
	private void line(BlockPos... positions) {
		for (var p:positions) edit.insert(p,edit.points.size());
	}
	private RouteTools.Stroke pen(BlockPos p) {
		return tools.stroke(cam.px(p),cam.py(p),edit.selected,64,true,true,null,null);
	}

	@Test void undoRestoresMainTerminusWhenBranchFollowsAndRedoRestoresNewPoint() {
		line(at(0,0),at(12,0),at(22,0));
		edit.draw(1,true,null,at(12,14),p->true);
		edit.select(2,false);
		var base=edit.snapshot();
		edit.remember(base);
		edit.drawSnapped(2,false,null,at(28,0),-1,p->true);
		edit.changed(base);
		assertEquals(3,edit.selected);
		assertTrue(edit.restore(false));
		assertEquals(2,edit.selected);
		assertEquals(at(22,0),edit.points.get(edit.selected).pos());
		assertTrue(edit.restore(true));
		assertEquals(3,edit.selected);
		edit.toggle(2);
		var next=edit.snapshot();
		edit.remember(next);
		edit.delete();
		edit.rollback(next);
		assertEquals(2,edit.selected);
		assertTrue(edit.includes(3));
	}

	@Test void removingNamedBranchDropsOnlyItsObsoleteAutomaticLock() {
		line(at(0,0),at(10,0),at(20,0));
		edit.names.put(at(10,0).asLong(),"中心");
		edit.names.put(at(4,0).asLong(),"外部接口");
		edit.draw(1,true,null,at(10,12),p->true);
		edit.draw(1,true,null,at(10,-12),p->true);
		edit.selectBranch(6);
		edit.delete();
		assertTrue(edit.names.containsKey(at(10,0).asLong()));
		edit.selectBranch(4);
		edit.delete();
		assertEquals(Map.of(at(4,0).asLong(),"外部接口"),edit.names);
	}

	@Test void directMovePasteAndOffsetCannotRetraceExistingRun() {
		line(at(0,0),at(20,0),at(20,30),at(10,30),at(10,10),at(0,10));
		var old=edit.snapshot();
		var move=new RouteTools.Move(old,0,0,Axis.Z,true,-1,Set.of());
		assertThrows(IllegalArgumentException.class,()->move.apply(new BlockPos(0,0,10),p->true));
		edit.select(0,false);
		edit.toggle(1);
		assertThrows(IllegalArgumentException.class,()->edit.translate(new BlockPos(0,0,10),p->true));
		assertEquals(old,edit.snapshot());
		var copy=edit.copy();
		var target=new RouteDraft();
		target.paste(copy,at(0,0),p->true);
		assertThrows(IllegalArgumentException.class,()->target.paste(copy,at(0,0),p->true));
		assertEquals(2,target.points.size());
	}

	@Test void boxSelectionStaysWithinOriginatingViewportAndCanIgnoreCoveredHandles() {
		cam.layout(220,230,200,200);
		line(at(0,0),at(15,0),at(15,15),at(0,15),at(0,0).up(7));
		canvas.selectBox(300,300,620,520,false);
		assertEquals(2,edit.size());
		assertTrue(edit.includes(0));
		assertTrue(edit.includes(4));
		layers.modeling.through=false;
		canvas.selectBox(300,300,620,520,false);
		assertEquals(1,edit.size());
		assertEquals(4,edit.selected);
	}

	@Test void lockedBranchesRejectGlobalStyleChangesButAllowOtherSegments() {
		line(at(0,0),at(10,0),at(20,0));
		edit.draw(1,true,null,at(10,12),p->true);
		layers.toggleLock(4);
		var old=edit.snapshot();
		for (var key:List.of("@strategy","@prefer.CORNER","CORNER")) {
			edit.choices.put(key,"a");
			assertThrows(IllegalArgumentException.class,()->layers.validate(old,edit.snapshot()));
			edit.choices.clear();
		}
		edit.select(0,true);
		edit.choosePreset("custom",true);
		assertDoesNotThrow(()->layers.validate(old,edit.snapshot()));
	}

	@Test void addingAnImplicitCrossingCannotTurnAHiddenSpanIntoAJunction() {
		line(at(0,0),at(20,0),at(20,20));
		edit.draw(0,true,null,at(0,10),p->true);
		layers.toggleHidden(4);
		var base=edit.snapshot();
		edit.draw(2,false,at(-4,20),at(-4,5),p->true);
		assertDoesNotThrow(()->layers.validate(base,edit.snapshot()));
		edit.draw(4,false,null,at(8,5),p->true);
		assertThrows(IllegalArgumentException.class,()->layers.validate(base,edit.snapshot()));
		edit.points.set(4,new Point(at(-4,5).up(4),false,true,""));
		edit.points.set(5,new Point(at(8,5).up(4),false,true,""));
		assertDoesNotThrow(()->layers.validate(base,edit.snapshot()));
	}

	@Test void stylesSurviveInsertionPresetChangeDeletionAndWindowConversion() {
		line(at(0,0),at(10,0),at(20,0));
		edit.draw(1,true,null,at(10,12),p->true);
		edit.draw(1,true,null,at(10,-12),p->true);
		layers.customize(0,"城际",0xff70f2c4);
		layers.customize(4,"南",0xff987654);
		layers.customize(6,"北",0xff216083);
		edit.selectBranch(4);
		edit.delete();
		edit.choosePreset("tunnel",false);
		edit.insert(at(5,0),1);
		assertEquals("城际",layers.label(0));
		assertEquals("北",layers.label(5));
		assertEquals(0xff216083,layers.color(5));
		edit.select(5,false);
		var local=edit.window();
		assertEquals("北",local.choices().get("@label.0"));
		assertEquals(2,local.choices().size());
		assertDoesNotThrow(local::presets);
		assertDoesNotThrow(edit.snapshot()::presets);
	}

	@Test void isolatedPortionUsesItsGlobalControlPointOffset() {
		line(at(-12,0),at(0,0),at(12,0));
		edit.draw(1,true,null,at(0,10),p->true);
		layers.enterLocal(cam,3,4,false);
		var p=at(0,7);
		var summary=new Summary("test","","",edit.window(),1,Stage.DRAFT,true,false,"","",0,0);
		var plan=new Plan(List.of(new Cell(p,null,"直线",false,false)),List.of(),List.of(),
			List.of(at(0,0),p),List.of());
		var view=new View(summary,plan,null,Map.of(),Map.of(),Map.of(),Map.of(),Set.of(),Set.of(),Set.of(),Set.of(),0,0,List.of());
		layers.prepare(view,3);
		assertTrue(layers.modelClip().contains(p));
		layers.prepare(view,0);
		assertFalse(layers.modelClip().contains(p));
	}

	@Test void snappingUsesMidpointsFeetAndExtendedIntersectionsOnWorkingLayer() {
		line(at(-12,-6),at(12,-6),at(12,14),at(5,14));
		var mid=pen(at(0,-6));
		assertTrue(mid.match().contains("中点"));
		assertEquals(at(0,14),mid.corner());
		assertEquals(0,mid.targetLeg());
		var foot=pen(at(5,-6));
		assertTrue(foot.match().contains("垂足"));
		assertNull(foot.corner());
		inference.enabled.clear();
		inference.enabled.addAll(EnumSet.of(Snap.CROSS,Snap.EXTEND));
		edit.draw(0,true,null,at(-12,-14),p->true);
		var crossing=pen(at(-12,14));
		assertEquals(at(-12,14),crossing.to());
		assertEquals(-1,crossing.targetLeg());
		assertTrue(crossing.match().contains("交点"));
		inference.enabled.remove(Snap.CROSS);
		assertFalse(pen(at(-12,14)).match().contains("交点"));
	}

	@Test void endOnlyModeAndAdjustableRadiusRespectTargetElevationAndClip() {
		line(at(-10,8),at(-10,0),at(0,0));
		inference.enabled.clear();
		inference.enabled.add(Snap.END);
		assertEquals("",pen(at(-10,0)).match());
		inference.radius=4;
		assertNull(pen(at(-9,8)).corner());
		inference.radius=12;
		assertEquals(at(-10,8),pen(at(-9,8)).to());
		clip.max[2]=5;
		assertNull(pen(at(-9,8)).corner());
	}

	@Test void guidesAreLocalAndIgnoreLockedMutationWithMeasuredConversion() {
		line(at(-12,0),at(12,0));
		var base=edit.snapshot();
		inference.parallel(8);
		assertTrue(pen(at(4,8)).match().contains("辅助线"));
		inference.visible=false;
		assertFalse(pen(at(4,8)).match().contains("辅助线"));
		inference.ruler(new Rulers.Span(at(-4,2),at(-4,9)));
		assertEquals(2,inference.guides.size());
		inference.ruler(new Rulers.Span(at(1,7),at(2,9).up()));
		assertEquals(4,inference.guides.size());
		inference.locked=true;
		assertThrows(IllegalArgumentException.class,()->inference.parallel(16));
		assertEquals(base,edit.snapshot());
		layers.reset();
		assertTrue(inference.guides.isEmpty());
	}

	@Test void rotationAndMirroringTransformImplicitBendWithoutLosingGradeOrStation() {
		line(at(0,0),at(10,14).up(2));
		edit.points.set(0,new Point(at(0,0),true,true,""));
		edit.select(0,true);
		var rotated=RoutePattern.turn(edit,Turn.RIGHT,null,Set.of(),p->true);
		assertEquals(at(-14,10).up(2),rotated.points.get(1).pos());
		assertEquals(at(0,10),RouteTools.elbow(rotated.points,0));
		assertTrue(rotated.points.get(0).station());
		var reflected=RoutePattern.turn(edit,Turn.MIRROR_X,at(0,4),Set.of(),p->true);
		assertEquals(at(10,-6).up(2),reflected.points.get(1).pos());
		assertTrue(reflected.segment);
		assertEquals(at(10,14).up(2),edit.points.get(1).pos());
		assertThrows(IllegalArgumentException.class,()->RoutePattern.turn(edit,Turn.LEFT,null,Set.of(),p->p.getZ()>=0));
	}

	@Test void parallelArrayOffsetsCornersAndConnectsCopiesWithoutRetracing() {
		line(at(0,0),at(24,0),at(24,20));
		edit.select(1,true);
		edit.choosePreset("deck",true);
		edit.selectAll();
		var base=edit.snapshot();
		var result=RoutePattern.array(edit,4,2,Set.of(),p->true);
		assertEquals(11,result.points.size());
		assertEquals(at(20,4),result.points.get(5).pos());
		assertEquals(at(16,8),result.points.get(9).pos());
		assertEquals("deck",result.presetAt(9));
		assertEquals(at(0,4),result.points.get(7).pos());
		assertTrue(result.points.get(7).branchStart());
		assertDoesNotThrow(result.snapshot()::validateBranches);
		assertThrows(IllegalArgumentException.class,()->RoutePattern.array(edit,10,2,Set.of(),p->true));
		assertThrows(IllegalArgumentException.class,()->RoutePattern.array(edit,4,2,Set.of(),p->p.getZ()<8));
		assertEquals(base,edit.snapshot());
	}

	@Test void advancedSelectionUsesExactAnchorsAndSkipsDisconnectedScreenCrossings() {
		line(at(0,0),at(12,0),at(24,0),at(24,14));
		edit.draw(1,true,null,at(12,14),p->true);
		selection.straight(0);
		assertEquals(3,edit.size());
		edit.select(3,false);
		edit.toggle(5);
		selection.linked(true);
		assertEquals(5,edit.size());
		assertFalse(edit.includes(0));
		selection.linked(false);
		assertEquals(6,edit.size());
		edit.select(1,false);
		selection.grow(true);
		assertTrue(edit.includes(4));
		assertFalse(edit.includes(5));
		selection.invert();
		assertEquals(2,edit.size());
		layers.toggleHidden(5);
		edit.select(0,false);
		selection.linked(false);
		assertEquals(4,edit.size());
	}
}
