package zongheng.modid.plan;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.template.Templates;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RouteSimulationTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private Point p(int x,int y,int z) {
		return new Point(new BlockPos(x,y,z),false,true,"");
	}

	private Draft rail(Point... points) {
		return new Draft("试车","default",0,List.of(points),Map.of(),Map.of());
	}

	private Plan plan(Draft route) {
		var result=RoutePlanner.plan(route,Templates.defaults(),(x,z)->63,180000);
		assertTrue(result.issues().stream().noneMatch(Issue::blocking),result.issues().toString());
		return result;
	}

	@Test void actualRightHandLaneIncludesBendsAndRealGradeInBothDirections() {
		var route=rail(p(0,64,0),p(40,64,0),p(40,64,40),p(40,69,65));
		var plan=plan(route);
		var rails=new HashSet<BlockPos>();
		for (var c:plan.cells()) if (c.state().getBlock() instanceof AbstractRailBlock) rails.add(c.pos());
		for (int sign:new int[]{1,-1}) {
			var run=RouteSimulation.trace(route,plan,40,sign);
			assertTrue(run.warnings().isEmpty(),()->run.warnings().stream().limit(3).map(i->run.steps().get(i)).toList().toString());
			assertTrue(run.steps().stream().anyMatch(RouteSimulation.Step::curve));
			assertTrue(run.steps().stream().anyMatch(RouteSimulation.Step::slope));
			assertTrue(run.steps().stream().allMatch(s->rails.contains(s.tile())));
			assertEquals(new BlockPos(0,64,sign),run.steps().get(0).tile());
			assertEquals(new BlockPos(40-sign,69,65),run.steps().get(run.steps().size()-1).tile());
			assertTrue(Math.abs(40-run.steps().get(run.nearest(40)).center())<3);
		}
	}

	@Test void detectsMissingRailsEvenWhenTheOtherLaneIsIntact() {
		var route=rail(p(0,64,0),p(40,64,0));
		var plan=plan(route);
		var gap=new BlockPos(14,64,1);
		var broken=new Plan(plan.cells().stream().filter(c->!c.pos().equals(gap)).toList(),
			List.of(),List.of(),plan.centers(),List.of());
		var run=RouteSimulation.trace(route,broken,12,1);
		assertTrue(run.steps().stream().anyMatch(s->s.warning().contains("断轨") && s.tile().equals(gap)));
		assertTrue(RouteSimulation.trace(route,broken,12,-1).warnings().isEmpty());
		var unpowered=new Plan(plan.cells().stream().filter(c->!c.state().isOf(Blocks.LEVER)).toList(),
			List.of(),List.of(),plan.centers(),List.of());
		assertTrue(RouteSimulation.trace(route,unpowered,0,1).steps().stream().anyMatch(s->s.warning().contains("电源")));
	}

	@Test void closedLoopTraversesItsSeamAndBothLanes() {
		var route=rail(p(0,64,0),p(40,64,0),p(40,64,40),p(0,64,40),p(0,64,0));
		var plan=plan(route);
		for (int direction:new int[]{1,-1}) {
			var run=RouteSimulation.trace(route,plan,0,direction);
			assertTrue(run.warnings().isEmpty(),()->run.warnings().stream().map(i->run.steps().get(i)).toList().toString());
			var steps=run.steps();
			assertEquals(steps.get(0).tile(),steps.get(steps.size()-1).tile());
			for (int i=1;i<steps.size();i++)
				assertEquals(1,steps.get(i).tile().getManhattanDistance(steps.get(i-1).tile()));
		}
	}

	@Test void controlledSwitchAndStationHaveVisibleChecksNotFalsePowerLosses() {
		var route=rail(new Point(new BlockPos(0,64,-80),true,true,""),
			new Point(new BlockPos(0,64,0),false,true,"南湖"),new Point(new BlockPos(0,64,80),true,true,""));
		var plan=plan(route);
		for (int direction:new int[]{1,-1}) {
			var run=RouteSimulation.trace(route,plan,0,direction);
			assertTrue(run.warnings().isEmpty(),()->run.warnings().stream().map(i->run.steps().get(i)).toList().toString());
			assertTrue(run.steps().stream().anyMatch(RouteSimulation.Step::controlled));
		}
	}

	@Test void selectedStrandControlsTravelRangeAndIceClearance() {
		var at=p(0,64,0);
		var route=new Draft("分岔","default",5,List.of(p(-20,64,0),at,p(20,64,0),
			new Point(at.pos(),false,true,"",true),p(0,64,20)),Map.of(),Map.of());
		var plan=plan(route);
		var run=RouteSimulation.trace(route,plan,41,1);
		assertEquals(21,run.steps().size());
		assertEquals(41,run.steps().get(0).center());
		assertTrue(run.warnings().isEmpty());
		var broken=new Plan(plan.cells().stream().filter(c->!c.pos().equals(at.pos().south(12).east(2))).toList(),
			List.of(),List.of(),plan.centers(),List.of());
		assertFalse(RouteSimulation.trace(route,broken,41,1).warnings().isEmpty());
		assertTrue(RouteSimulation.trace(route,broken,0,1).warnings().isEmpty());
	}
}
