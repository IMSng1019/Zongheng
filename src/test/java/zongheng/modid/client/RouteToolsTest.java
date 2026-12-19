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

class RouteToolsTest {
	private final MapCamera cam = new MapCamera();
	private final Clip clip = new Clip();
	private final RouteDraft edit = new RouteDraft();
	private final RouteCanvas canvas = new RouteCanvas(null, cam, edit, clip, Map.of());
	private final RouteTools tools = new RouteTools(edit, cam, canvas, clip);

	@BeforeEach void setup() {
		cam.orbit = true;
		cam.zoom = 12;
		cam.focus(pos(0,0));
		cam.layout(640,400);
	}

	private static BlockPos pos(int x, int z) { return new BlockPos(x,64,z); }
	private static Point point(BlockPos p) { return new Point(p,false,true,""); }

	private RouteTools.Stroke pen(BlockPos p, boolean snap, boolean xFirst) {
		return tools.stroke(cam.px(p),cam.py(p),edit.points.size()-1,64,snap,xFirst,null,null);
	}

	@Test void freePenClickUsesOneWorldAxisEvenAfterRotatingTheView() {
		cam.rotate(85,23);
		var start = pen(pos(-2,4),true,true);
		assertNull(start.source());
		assertEquals(pos(-2,4),start.to());
		edit.points.add(point(start.to()));
		var x = pen(pos(11,6),true,false);
		var z = pen(pos(-3,-7),true,true);
		assertEquals(pos(11,4),x.to());
		assertEquals(pos(-2,-7),z.to());
		assertNull(x.corner());
		assertNull(z.corner());
	}

	@Test void onlyAnEnabledSnapOnTheSameLayerOffersBothElbows() {
		BlockPos target = pos(14,9);
		edit.points.addAll(List.of(point(target),point(pos(18,9)),point(pos(18,-7)),point(pos(0,-7)),point(pos(0,0))));
		for (boolean xFirst : List.of(true,false)) {
			var stroke = pen(target,true,xFirst);
			assertEquals(target,stroke.to());
			assertEquals(xFirst ? pos(14,0) : pos(0,9),stroke.corner());
			assertEquals(-1,stroke.targetLeg());
		}
		assertNull(pen(target,false,true).corner());
		assertEquals(pos(14,0),pen(target,false,true).to());
		edit.points.set(0,point(target.up(4)));
		var separate = pen(target.up(4),true,true);
		assertNull(separate.corner());
		assertEquals(64,separate.to().getY());
		assertEquals(-1,separate.targetLeg());
	}

	@Test void axisDragsIgnorePerpendicularJitterAndPlaneDragInvertsBothCoordinates() {
		cam.pan(40,-13);
		for (int i=0;i<4;i++) {
			cam.rotate(117,3);
			for (var axis : List.of(Axis.X,Axis.Z)) {
				BlockPos delta = axis==Axis.X ? new BlockPos(-6,0,0) : new BlockPos(0,0,7);
				double dx = cam.sx(delta.getX(),delta.getZ())-cam.sx(0,0);
				double dy = cam.sy(delta.getX(),64,delta.getZ())-cam.sy(0,64,0);
				assertEquals(delta,tools.displacement(axis,dx-dy*.3,dy+dx*.3));
			}
			assertEquals(new BlockPos(0,3,0),tools.displacement(Axis.Y,27,-3*cam.pixelsPerHeight()));
			assertEquals(new BlockPos(4,0,-8),tools.displacement(Axis.PLANE,
					cam.sx(4,-8)-cam.sx(0,0),cam.sy(4,64,-8)-cam.sy(0,64,0)));
		}
	}

	@Test void hoverStaysOnTheCornerWhileMovingFromItsCenterOntoEachArrow() {
		edit.points.addAll(List.of(point(pos(-10,0)),point(pos(0,0)),point(pos(0,12))));
		int x = cam.px(pos(0,0)), y = cam.py(pos(0,0));
		var node = tools.active(x,y);
		assertEquals(new RouteTools.Node(1,pos(0,0),false),node);
		assertEquals(Axis.PLANE,tools.pickAxis(node,x,y));
		for (var axis : List.of(Axis.X,Axis.Y,Axis.Z)) {
			double dx = axis==Axis.Y ? 0 : cam.axisX(axis==Axis.X);
			double dy = axis==Axis.Y ? -1 : cam.axisY(axis==Axis.X);
			// Positive Z is occupied by the next leg. The handle points outwards.
			double scale = (axis==Axis.Z?-28:28)/Math.hypot(dx,dy);
			double u = x+dx*scale, v = y+dy*scale;
			assertEquals(node,tools.active(u,v));
			assertEquals(axis,tools.pickAxis(node,u,v));
		}
		assertNull(tools.active(x+80,y-90));
		assertEquals(node,tools.active(x,y));
		clip.cutAt(63);
		assertNull(tools.active(x,y-25));
	}

	@Test void bothArmsOfAnImplicitCornerHaveIndependentNormalsAndSnapPositions() {
		var a = pos(-12,-9);
		var b = pos(12,9);
		edit.points.addAll(List.of(point(a),point(b)));
		for (boolean xFirst : List.of(true,false)) {
			edit.points.set(0,new Point(a,false,xFirst,""));
			cam.rotate(105,11);
			BlockPos c = xFirst ? pos(12,-9) : pos(-12,9);
			assertEquals(new RouteTools.Node(0,c,true),tools.nearest(cam.px(c),cam.py(c),64));
			for (boolean second : List.of(false,true)) {
				var from = second ? c : a;
				var to = second ? b : c;
				var p = pos((from.getX()+to.getX())/2,(from.getZ()+to.getZ())/2);
				var hit = tools.pick(null,cam.px(p),cam.py(p),64,false);
				assertEquals(new RouteTools.Hit(0,p,from,to,second,false),hit);
				assertEquals(xFirst==second ? Axis.X : Axis.Z,hit.normal());
				assertTrue(hit.insertable());
				assertEquals(0,pen(p,true,true).targetLeg());
			}
		}
	}

	@Test void strandBreakHasNeitherPickableArmsNorAnImplicitCorner() {
		var anchor = pos(0,0);
		edit.points.addAll(List.of(point(anchor),point(pos(14,0)),point(pos(14,12)),
				new Point(anchor,false,true,"",true),point(pos(-12,0))));
		assertNull(RouteTools.elbow(edit.points,2));
		var centers = new ArrayList<BlockPos>();
		for (int x=0;x<=14;x++) centers.add(pos(x,0));
		for (int z=1;z<=12;z++) centers.add(pos(14,z));
		for (int x=0;x>=-12;x--) centers.add(pos(x,0));
		var view = preview(centers);
		for (var p : List.of(pos(0,12),pos(6,12),pos(0,6))) {
			assertNull(tools.nearest(cam.px(p),cam.py(p),64));
			assertNull(tools.pick(view,cam.px(p),cam.py(p),64,false));
		}
		var p = pos(-7,0);
		assertEquals(new RouteTools.Hit(3,p,anchor,pos(-12,0),false,true),
				tools.pick(view,cam.px(p),cam.py(p),64,false));
	}

	@Test void aSlopedArmOnlyAcceptsInsertionOnItsSurveyedGrade() {
		var start = pos(-8,0);
		var end = pos(8,0).up(4);
		edit.points.addAll(List.of(point(start),point(end)));
		var midpoint = pos(0,0).up(2);
		var pending = tools.pick(null,cam.px(midpoint),cam.py(midpoint),64,false);
		assertNotNull(pending);
		assertFalse(pending.insertable());
		var centers = new ArrayList<BlockPos>();
		for (int x=-8;x<=8;x++) centers.add(pos(x,0).up(Math.max(0,x/2)));
		var view = preview(centers);
		var actual = pos(0,0);
		var hit = tools.pick(view,cam.px(actual),cam.py(actual),64,true);
		assertEquals(new RouteTools.Hit(0,actual,start,end,false,true),hit);
		assertTrue(hit.insertable());
	}

	private View preview(List<BlockPos> centers) {
		var summary = new Summary("test","","",edit.snapshot(),1,Stage.DRAFT,true,false,"","",0,0);
		var plan = new Plan(List.of(),List.of(),List.of(),centers,List.of());
		return new View(summary,plan,null,Map.of(),Map.of(),Map.of(),Map.of(),Set.of(),Set.of(),Set.of(),
				Set.of(),0,0,List.of());
	}
}
