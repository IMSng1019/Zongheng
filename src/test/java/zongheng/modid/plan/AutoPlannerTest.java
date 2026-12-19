package zongheng.modid.plan;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import zongheng.modid.template.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AutoPlannerTest {
	private static Map<String,List<Template>> catalog;
	private static final Terrain FLAT = (x,z) -> 62;

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
		catalog = Map.of("default",Templates.defaults(),"extra",Templates.defaults());
	}

	private static Point p(int x,int z) {
		return new Point(new BlockPos(x,64,z),false,true,"");
	}

	private static Draft line(Point... points) {
		return new Draft("测试","default",0,List.of(points),Map.of(),Map.of());
	}

	private static List<AutoPlanner.Choice> choices(Draft d,Terrain t) {
		return AutoPlanner.search(d,catalog,t,40000,8192);
	}

	private static Plan checked(Draft d,Terrain t) {
		var plan=RoutePlanner.plan(d,catalog,t,40000);
		assertTrue(plan.issues().stream().noneMatch(Issue::blocking),plan.issues()::toString);
		assertTrue(plan.cells().stream().noneMatch(c->t.blocked(c.pos())));
		return plan;
	}

	@Test void routesAroundAProtectedStripWithoutLosingAnyRequiredStop() {
		var terrain=new Terrain() {
			public int ground(int x,int z) { return 62; }
			public boolean blocked(BlockPos pos) {
				return Math.abs(pos.getX())<=4 && pos.getZ()>=27 && pos.getZ()<=43;
			}
		};
		var stop=new Point(p(0,96).pos(),true,true,"");
		var d=new Draft("沿海","default",0,List.of(p(0,0),stop,p(0,155)),
				Map.of("@segment.0","extra","CORNER","直角弯（小）"),Map.of());
		var options=choices(d,terrain);
		assertEquals(5,options.stream().map(AutoPlanner.Choice::goal).distinct().count());
		for (var c:options) {
			var points=c.draft().points();
			assertEquals(d.points().get(0),points.get(0));
			assertEquals(d.points().get(2),points.get(points.size()-1));
			assertTrue(points.indexOf(stop)>1);
			assertEquals("直角弯（小）",c.draft().choices().get("CORNER"));
			for (int i=0;i<points.size()-1;i++) assertEquals(i<points.indexOf(stop)?"extra":"default",c.draft().segment(i));
			checked(c.draft(),terrain);
			assertEquals(c,Wire.JSON.fromJson(Wire.JSON.toJson(c),AutoPlanner.Choice.class));
		}
	}

	@Test void comparesTunnelWithBypassAndCountsBridgeMaterials() {
		Terrain hill=(x,z)->Math.abs(x)<5 && z>=17 && z<43 ? 74 : 62;
		var d=line(p(0,0),p(0,75));
		var options=choices(d,hill);
		var direct=options.stream().filter(c->c.goal().equals("最短距离")).findFirst().orElseThrow();
		var clear=options.stream().filter(c->c.goal().equals("最少挖掘")).findFirst().orElseThrow();
		assertTrue(direct.tunnel()>0 && direct.tunnel()<=direct.materials());
		assertEquals(75,direct.length());
		assertTrue(clear.clearance()<direct.clearance());
		assertTrue(clear.length()>direct.length());
		Terrain sea=(x,z)->z<0 || z>=26 ? 62 : 40;
		var crossing=choices(line(p(0,-5),p(0,30)),sea).stream().filter(c->c.goal().equals("最短距离")).findFirst().orElseThrow();
		assertTrue(crossing.bridge()>100 && crossing.bridge()<=crossing.materials());
		assertEquals(0,crossing.tunnel());
	}

	@Test void gentlerOptionCanAddRunButMustPreserveEndpointHeights() {
		var high=new Point(new BlockPos(32,69,0),false,true,"");
		var d=line(p(0,0),high);
		var gentle=choices(d,FLAT).stream().filter(c->c.goal().equals("最平缓坡度")).findFirst().orElseThrow();
		var plan=checked(gentle.draft(),FLAT);
		assertEquals("GENTLE",gentle.draft().choices().get("@strategy"));
		assertEquals(high.pos(),plan.centers().get(plan.centers().size()-1));
		assertTrue(gentle.grade()<=2,"maximum elevation difference over 8 blocks");
		assertEquals(5,gentle.rise());
	}

	@Test void branchBreakHasNoDistanceGradeOrPresetOfItsOwn() {
		var anchor = new Point(p(0,0).pos(),false,true,"东湖");
		var high = new Point(new BlockPos(0,69,45),false,true,"");
		var branch = new Point(anchor.pos(),false,true,"",true);
		var draft = new Draft("支线","default",0,List.of(p(0,-40),anchor,high,branch,p(35,0)),
				Map.of("@segment.3","extra"),Map.of());
		var options = AutoPlanner.search(draft,catalog,FLAT,40000,125);
		assertEquals(5,options.size());
		for (var option : options) {
			assertEquals(120,option.length());
			assertEquals(5,option.rise());
			assertEquals(draft.points(),option.draft().points());
			assertEquals("extra",option.draft().segment(3));
			assertFalse(option.draft().choices().containsKey("@segment.2"));
			var plan = checked(option.draft(),FLAT);
			assertEquals(high.pos(),plan.centers().get(85));
			assertEquals(anchor.pos(),plan.centers().get(86));
			assertEquals(12,plan.filters().size());
		}
		assertThrows(IllegalArgumentException.class,() -> AutoPlanner.search(draft,catalog,FLAT,40000,124));
	}

	@Test void unknownOrForbiddenTerrainIsNeverPresentedAsAFeasibleOption() {
		var d=line(p(0,0),p(0,60));
		for (Terrain t:List.of((Terrain)(x,z)->Terrain.UNKNOWN,new Terrain() {
			public int ground(int x,int z) { return 62; }
			public boolean blocked(BlockPos pos) { return pos.getZ()==25; }
		})) assertThrows(IllegalArgumentException.class,()->choices(d,t));
		assertThrows(IllegalArgumentException.class,()->AutoPlanner.search(d,catalog,FLAT,40000,59));
	}

	@Test void iceRoadAndNamedMachineKeepTheirGaugeAndLabels() {
		for (int width:List.of(5,7)) {
			var d=new Draft("冰路","default",width,List.of(p(0,0),p(35,45)),Map.of(),Map.of());
			for (var c:choices(d,FLAT)) {
				assertEquals(width,c.draft().width());
				assertEquals(0,c.rise());
				checked(c.draft(),FLAT);
			}
		}
		var center=new Point(p(0,0).pos(),false,true,"站前");
		var d=line(p(0,-35),center,p(0,35));
		for(var c:choices(d,FLAT)) {
			var plan=checked(c.draft(),FLAT);
			assertTrue(c.draft().points().contains(center));
			assertEquals(12,plan.filters().size());
			assertEquals(276+plan.cells().stream().filter(cell->!cell.state().isAir()).mapToInt(cell -> {
				int n=Material.count(cell.state());
				for(var extra:Material.extra(cell.state()).values()) n+=extra;
				return n;
			}).sum(),c.materials());
		}
	}

	@Test void aLongerAlignmentCanSoftenAnOtherwiseSteepDirectClimb() {
		var high=new Point(new BlockPos(20,71,0),false,true,"");
		var d=line(p(0,0),high);
		var options=choices(d,FLAT);
		var direct=options.stream().filter(c->c.goal().equals("最短距离")).findFirst().orElseThrow();
		var gentle=options.stream().filter(c->c.goal().equals("最平缓坡度")).findFirst().orElseThrow();
		assertTrue(gentle.length()>direct.length() && gentle.grade()<direct.grade(),options::toString);
		checked(gentle.draft(),FLAT);
	}

	@Test void longLineHasCompactResultsAndRespectsServerLength() {
		var d=line(p(0,0),p(0,8180));
		long start=System.nanoTime();
		var options=AutoPlanner.search(d,Map.of("default",catalog.get("default")),FLAT,180000,8192);
		long millis=(System.nanoTime()-start)/1_000_000L;
		int bytes=Wire.compress(options).length;
		System.out.printf("AUTO 8180 ms=%d bytes=%d%n",millis,bytes);
		assertEquals(5,options.size());
		assertTrue(options.stream().allMatch(c->c.length()>=8180 && c.length()+c.rise()<=8192));
		assertTrue(bytes<4096,"Only comparison summaries and control points are sent");
	}

	@Test void opposingObstaclesRequireSwitchingSidesBetweenThem() {
		Terrain staggered=new Terrain() {
			public int ground(int x,int z) { return 62; }
			public boolean blocked(BlockPos pos) {
				return pos.getZ()>=18 && pos.getZ()<=30 && pos.getX()>=-4 ||
						pos.getZ()>=52 && pos.getZ()<=62 && pos.getX()<=4 ||
						pos.getZ()>=104 && pos.getZ()<=114 && pos.getX()>=-4;
			}
		};
		var d=line(p(0,0),p(0,150));
		for (var c:choices(d,staggered)) {
			var centers=checked(c.draft(),staggered).centers();
			assertTrue(centers.stream().anyMatch(p->p.getX()<-4));
			assertTrue(centers.stream().anyMatch(p->p.getX()>4));
		}
	}

	@Test void clientBendPricesApplyToTheSelectedDesignOnly() {
		Terrain flat=(x,z)->-60;
		var d=line(new Point(new BlockPos(-19,-58,-2),false,true,""),new Point(new BlockPos(17,-58,18),false,true,""));
		var ordinary=checked(d,flat);
		assertEquals(596,ordinary.cells().size());
		assertEquals(368,ordinary.cells().stream().filter(c->!c.state().isAir()).count());
		for (var choice:choices(d,flat)) {
			var plan=checked(choice.draft(),flat);
			var items=new TreeMap<String,Integer>();
			for(var cell:plan.cells()) {
				var state=cell.state();
				if (state.isAir()) continue;
				items.merge(Material.item(state).toString(),Material.count(state),Integer::sum);
				Material.extra(state).forEach((item,n)->items.merge(item.toString(),n,Integer::sum));
			}
			if (choice.goal().equals("最短距离") || choice.goal().equals("最平缓坡度")) assertEquals(d,choice.draft());
			if (choice.goal().equals("最少材料")) {
				assertEquals("ECONOMY",choice.draft().choices().get("@strategy"));
				assertEquals(345,choice.materials());
			}
			assertEquals(items.values().stream().mapToInt(Integer::intValue).sum(),choice.materials());
		}
	}
}
