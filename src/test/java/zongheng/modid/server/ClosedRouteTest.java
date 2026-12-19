package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ClosedRouteTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Point p(int x,int z) {
		return new Point(new BlockPos(x,64,z),false,true,"");
	}

	private static Project ring(int width,String corner,boolean reverse,boolean middle) {
		var points=new ArrayList<>(List.of(middle?p(20,0):p(0,0),p(40,0),p(40,40),p(0,40),p(0,0)));
		if (middle) points.add(points.get(0));
		if (reverse) Collections.reverse(points);
		var project=new Project();
		project.draft=new Draft("环线","default",width,points,corner.isBlank()?Map.of():Map.of("CORNER",corner),Map.of());
		project.plan=RoutePlanner.plan(project.draft,Templates.defaults(),(x,z)->63,180000);
		assertEquals(points.get(0).pos(),project.plan.centers().get(0));
		assertEquals(161,project.plan.centers().size());
		assertTrue(project.plan.issues().stream().noneMatch(Issue::blocking),project.plan.issues().toString());
		return project;
	}

	@Test void ringCanStartAtCornerOrStraightWithoutChangingLayout() {
		for (String corner:List.of("","直角弯（小）","直角弯（大）")) for (boolean reverse:List.of(false,true)) {
			var a=ring(0,corner,reverse,false);
			var b=ring(0,corner,reverse,true);
			RoadGeometry.requirePassage(a);
			RoadGeometry.requirePassage(b);
			assertEquals(a.index().keySet(),b.index().keySet());
			for (var cell:a.plan.cells()) assertSame(cell.state(),b.index().get(cell.pos().asLong()).state());
		}
	}

	@Test void eitherLaneOrAnIceGapBreaksThePhysicalCircuit() {
		for (int width:new int[]{0,5,7}) for (int side:new int[]{-1,1}) {
			var p=ring(width,"",false,false);
			RoadGeometry.requirePassage(p);
			var missing=new BlockPos(13,64,40+side);
			p.faults.add(missing.asLong());
			assertThrows(IllegalArgumentException.class,()->RoadGeometry.requirePassage(p));
			p.faults.clear();
			var cells=p.plan.cells().stream().filter(c->!c.pos().equals(missing)).toList();
			p.plan=new Plan(cells,List.of(),List.of(),p.plan.centers(),List.of());
			p.index=null;
			assertThrows(IllegalArgumentException.class,()->RoadGeometry.requirePassage(p));
		}
	}
}
