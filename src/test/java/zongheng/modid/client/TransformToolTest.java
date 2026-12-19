package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.Point;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class TransformToolTest {
	private final RouteDraft edit=new RouteDraft();
	private final TransformTool tool=new TransformTool();

	private static BlockPos p(int x,int z) { return new BlockPos(x,64,z); }

	private void line(BlockPos... points) {
		for (var point:points) edit.insert(point,edit.points.size());
	}

	private void start(boolean duplicate) {
		tool.begin(edit,duplicate,50,70,Set.of(),p->true,i->true);
	}

	private void type(int... keys) {
		for (var key:keys) tool.key(key,false);
	}

	@Test void movingSeveralCornersPreservesDirectionAndRejectsPartialDistances() {
		line(p(-4,0),p(0,0),p(0,10),p(4,10),p(4,18),p(24,18));
		edit.select(1,false);
		edit.toggle(3);
		var base=edit.snapshot();
		start(false);
		type(GLFW_KEY_X,GLFW_KEY_2,GLFW_KEY_4);
		assertTrue(tool.invalid());
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		assertTrue(tool.active());
		type(GLFW_KEY_BACKSPACE,GLFW_KEY_BACKSPACE,GLFW_KEY_KP_1,GLFW_KEY_KP_0);
		assertEquals(base,edit.snapshot());
		tool.commit(edit);
		assertFalse(tool.active());
		assertEquals(List.of(p(-4,0),p(10,0),p(10,10),p(14,10),p(14,18),p(24,18)),
			edit.points.stream().map(Point::pos).toList());
		assertEquals(3,edit.selected);
		assertEquals(2,edit.size());
		assertTrue(edit.includes(1));
		assertTrue(edit.changed(base));
		assertTrue(edit.restore(false));
		assertEquals(base,edit.snapshot());
		assertFalse(edit.restore(false));
	}

	@Test void segmentHeightAndHorizontalPointerMovementKeepOriginalSelection() {
		line(p(-8,0),p(0,0),p(0,10),p(8,10));
		edit.select(1,true);
		start(false);
		type(GLFW_KEY_Y,GLFW_KEY_MINUS,GLFW_KEY_5);
		tool.commit(edit);
		assertEquals(List.of(p(-8,0),p(0,0).down(5),p(0,10).down(5),p(8,10)),
			edit.points.stream().map(Point::pos).toList());
		assertTrue(edit.segment);
		assertEquals(1,edit.selected);
		var cam=new MapCamera();
		cam.zoom=10;
		cam.focus(p(0,0));
		cam.layout(400,360);
		var clip=new Clip();
		var tools=new RouteTools(edit,cam,new RouteCanvas(null,cam,edit,clip,Map.of()),clip);
		start(false);
		type(GLFW_KEY_X,GLFW_KEY_3);
		tool.key(GLFW_KEY_Y,true);
		tool.pointer(tools,30,100);
		tool.commit(edit);
		assertEquals(List.of(p(-8,3),p(-2,3).down(5),p(-2,13).down(5),p(8,13)),
			edit.points.stream().map(Point::pos).toList());
	}

	@Test void layerAndWorldLimitsApplyToUnselectedNeighborsToo() {
		line(p(0,0),p(10,0),p(10,12));
		edit.select(1,false);
		var base=edit.snapshot();
		tool.begin(edit,false,0,0,Set.of(),p->true,i->i!=2);
		type(GLFW_KEY_X,GLFW_KEY_4);
		assertTrue(tool.invalid());
		tool.cancel();
		assertFalse(tool.active());
		tool.begin(edit,false,0,0,Set.of(),p->p.getZ()!=12,i->true);
		type(GLFW_KEY_X,GLFW_KEY_4);
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		tool.cancel();
		tool.begin(edit,false,0,0,Set.of(p(10,9)),p->true,i->true);
		type(GLFW_KEY_X,GLFW_KEY_4);
		assertTrue(tool.invalid());
		assertEquals(base,edit.snapshot());
	}

	@Test void duplicateShowsAndCreatesOneLocalConnectionRetainingLegPresetsAndHistory() {
		line(p(0,0),p(10,0),p(10,12),p(120,12));
		edit.select(0,true);
		edit.choosePreset("viaduct",true);
		var base=edit.snapshot();
		start(true);
		assertTrue(tool.invalid());
		type(GLFW_KEY_Z,GLFW_KEY_KP_SUBTRACT,GLFW_KEY_8);
		assertTrue(tool.caption().contains("接入点 1"));
		assertEquals(base,edit.snapshot());
		tool.commit(edit);
		var next=edit.snapshot();
		assertEquals(base.points(),next.points().subList(0,4));
		assertEquals(List.of(p(0,0),p(0,-8),p(10,-8)),
			next.points().subList(4,7).stream().map(Point::pos).toList());
		assertTrue(edit.points.get(4).branchStart());
		assertEquals(5,edit.first());
		assertEquals(6,edit.last());
		assertEquals("viaduct",edit.presetAt(5));
		assertEquals(edit.preset,edit.presetAt(4));
		assertTrue(edit.changed(base));
		assertTrue(edit.restore(false));
		assertEquals(base,edit.snapshot());
		assertTrue(edit.restore(true));
		assertEquals(next,edit.snapshot());
	}

	@Test void aMovingEndpointCannotAttachToAHiddenControlPoint() {
		line(p(-10,0),p(0,0),p(8,0));
		edit.draw(2,true,null,p(8,12),a->true);
		edit.draw(4,false,p(-20,12),p(-20,0),a->true);
		edit.select(0,false);
		tool.begin(edit,false,0,0,Set.of(),p->true,i->i<3);
		type(GLFW_KEY_X,GLFW_KEY_MINUS,GLFW_KEY_1,GLFW_KEY_0);
		assertTrue(tool.invalid());
		assertTrue(tool.caption().contains("隐藏"));
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		assertEquals(p(-10,0),edit.points.get(0).pos());
	}

	@Test void exactJoinContinuesEndpointOrStartsNewStrandAtExistingControl() {
		line(p(0,0),p(10,0));
		edit.select(0,true);
		start(true);
		type(GLFW_KEY_X,GLFW_KEY_1,GLFW_KEY_0);
		tool.commit(edit);
		assertEquals(List.of(p(0,0),p(10,0),p(20,0)),edit.points.stream().map(Point::pos).toList());
		line(p(20,12),p(0,12),p(0,20),p(0,30));
		edit.select(0,true);
		start(true);
		type(GLFW_KEY_Z,GLFW_KEY_2,GLFW_KEY_0);
		tool.commit(edit);
		edit.snapshot().validateBranches();
		assertEquals(9,edit.points.size());
		assertTrue(edit.points.get(7).branchStart());
		assertEquals(5,edit.owner(7));
		assertEquals(p(10,20),edit.points.get(8).pos());
	}

	@Test void copyCanConnectAtTheOtherEndWithoutFlippingElbowsOrLegStyles() {
		line(p(0,0),p(8,5),p(20,5),p(20,0));
		edit.select(0,true);
		edit.choosePreset("raised",true);
		edit.selectAll();
		start(true);
		type(GLFW_KEY_X,GLFW_KEY_MINUS,GLFW_KEY_2,GLFW_KEY_0);
		tool.commit(edit);
		assertTrue(edit.points.get(4).branchStart());
		assertEquals(p(0,0),edit.points.get(4).pos());
		assertEquals(p(-20,0),edit.points.get(7).pos());
		assertEquals(p(-12,0),RouteCanvas.bend(edit.points.get(6),edit.points.get(7),false));
		assertEquals("raised",edit.presetAt(6));
	}

	@Test void cannotCommitRetracingOrAnOutdatedPreview() {
		line(p(0,0),p(10,0));
		edit.select(0,true);
		var base=edit.snapshot();
		start(true);
		type(GLFW_KEY_X,GLFW_KEY_3);
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		type(GLFW_KEY_Z);
		assertFalse(tool.invalid());
		tool.cancel();
		assertEquals(base,edit.snapshot());
		start(false);
		type(GLFW_KEY_Z,GLFW_KEY_3);
		edit.route="renamed";
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		assertFalse(tool.active());
		assertEquals("renamed",edit.route);
		assertEquals(base.points(),edit.points);
	}

	@Test void branchesAndStationsStayLockedDuringKeyboardTransforms() {
		line(p(0,0),p(10,0),p(20,0));
		edit.draw(1,true,null,p(10,-8),p->true);
		edit.select(1,false);
		start(false);
		type(GLFW_KEY_X,GLFW_KEY_1);
		assertTrue(tool.invalid());
		tool.cancel();
		edit.points.set(0,new Point(p(0,0),true,true,""));
		edit.select(0,false);
		start(false);
		type(GLFW_KEY_KP_2,GLFW_KEY_Y);
		assertThrows(IllegalArgumentException.class,()->tool.commit(edit));
		assertEquals(p(0,0),edit.points.get(0).pos());
	}
}
