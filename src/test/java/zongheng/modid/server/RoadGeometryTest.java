package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RoadGeometryTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Project project(int width, List<Cell> cells, List<BlockPos> centers) {
		var p = new Project();
		p.dimension = "minecraft:overworld";
		p.plan = new Plan(cells, List.of(), List.of(), centers, List.of());
		p.draft = new Draft("线路", "default", width, List.of(
				new Point(centers.get(0), true, true, ""),
				new Point(centers.get(centers.size() - 1), false, true, "")), Map.of(), Map.of());
		return p;
	}

	@Test void railUsesPhysicalLanesAndSlopeChangesWithoutBridgingAGap() {
		List<Cell> cells = new ArrayList<>();
		List<BlockPos> centers = new ArrayList<>();
		for (int z = 0; z < 8; z++) {
			BlockPos center = new BlockPos(100, z >= 2 ? 65 : 64, z);
			centers.add(center);
			for (int x : new int[]{-1, 1}) cells.add(new Cell(center.add(x, 0, 0),
					Blocks.RAIL.getDefaultState().with(Properties.RAIL_SHAPE,
					z == 1 ? RailShape.ASCENDING_SOUTH : RailShape.NORTH_SOUTH), "轨道", false, false));
		}
		var p = project(0, cells, centers);
		var built = RoadGeometry.build(p);
		assertEquals(2, built.roads().size());
		assertEquals(1, built.stations().size());
		assertEquals(new RoadGeometry.Vertex(99.5, 64.125, 0.5), built.stations().get(0).position());
		assertTrue(built.roads().stream().allMatch(r -> r.points().size() == 4));
		assertEquals(built, RoadGeometry.build(p));
		p.faults.add(centers.get(4).west().asLong());
		var broken = RoadGeometry.build(p);
		assertEquals(3, broken.roads().size());
		assertTrue(broken.roads().stream().noneMatch(r -> r.points().get(0).x() == 99.5 &&
				r.points().get(0).z() < 4.5 && r.points().get(r.points().size() - 1).z() > 4.5));
	}

	@Test void iceRingBecomesTwoOpenPolylines() {
		List<BlockPos> centers = new ArrayList<>();
		for (int x = 0; x < 10; x++) centers.add(new BlockPos(x, 70, 0));
		for (int z = 0; z < 10; z++) centers.add(new BlockPos(10, 70, z));
		for (int x = 10; x > 0; x--) centers.add(new BlockPos(x, 70, 10));
		for (int z = 10; z >= 0; z--) centers.add(new BlockPos(0, 70, z));
		List<Cell> cells = new ArrayList<>();
		for (int x = -3; x <= 13; x++) for (int z = -3; z <= 13; z++)
			cells.add(new Cell(new BlockPos(x, 70, z), Blocks.BLUE_ICE.getDefaultState(), "冰道", false, false));
		for (int width : new int[]{5, 7}) {
			var p = project(width, cells, centers);
			var graph = RoadGeometry.build(p);
			assertEquals(2, graph.roads().size());
			assertEquals(1, graph.stations().size());
			assertEquals(71, graph.stations().get(0).position().y());
			for (var r : graph.roads()) assertNotEquals(r.points().get(0), r.points().get(r.points().size() - 1));
			p.faults.add(new BlockPos(0, 71, 0).asLong());
			assertTrue(RoadGeometry.build(p).stations().isEmpty());
		}
	}

	@Test void branchedIceDoesNotCreateAnEdgeBetweenAdjacentButUnconnectedEnds() {
		var joint=new BlockPos(0,70,0);
		var route=List.of(joint.west(),joint,joint.east(),joint.east().south(),joint.south(),joint,joint.north());
		var cells=new ArrayList<Cell>();
		for (int x=-3;x<=3;x++) for (int z=-3;z<=3;z++)
			cells.add(new Cell(joint.add(x,0,z),Blocks.BLUE_ICE.getDefaultState(),"冰道",false,false));
		var p=project(5,cells,route);
		var points=new ArrayList<Point>();
		for(int i=0;i<route.size();i++) points.add(new Point(route.get(i),false,true,"",i==5));
		p.draft=new Draft("支线","default",5,points,Map.of(),Map.of());
		var graph=RoadGeometry.build(p);
		assertEquals(3,graph.roads().size());
		assertTrue(graph.roads().stream().anyMatch(r->r.points().contains(new RoadGeometry.Vertex(.5,71,1.5))));
		assertTrue(graph.roads().stream().allMatch(r->r.points().contains(new RoadGeometry.Vertex(.5,71,.5))));
	}

	@Test void stationBeforeBranchUsesIncomingLaneAndAllTerminiMustRemainConnected() {
		var joint=new BlockPos(30,80,0);
		var p=new Project();
		p.draft=new Draft("路网","default",0,List.of(new Point(joint.north(80),true,true,""),
			new Point(joint,false,true,""),new Point(joint.south(80),true,true,""),
			new Point(joint,false,true,"",true),new Point(joint.east(80),true,true,"")),Map.of(),Map.of(joint.asLong(),"南湖"));
		p.plan=RoutePlanner.plan(p.draft,Templates.defaults(),(x,z)->78,80000);
		assertTrue(p.plan.issues().stream().noneMatch(Issue::blocking),p.plan.issues().toString());
		assertEquals(List.of(joint),p.plan.junctions());
		assertEquals(12,p.plan.filters().size());
		assertTrue(p.plan.filters().stream().allMatch(f->f.label().startsWith("南湖")));
		RoadGeometry.requirePassage(p);
		var graph=RoadGeometry.build(p);
		assertEquals(3,graph.stations().size());
		assertEquals(29.5,graph.stations().get(1).position().x());
		assertEquals(1.5,graph.stations().get(2).position().z());
		p.faults.add(joint.south(40).west().asLong());
		assertThrows(IllegalArgumentException.class,()->RoadGeometry.requirePassage(p));
		p.faults.clear();
		p.faults.add(joint.east(40).south().asLong());
		assertThrows(IllegalArgumentException.class,()->RoadGeometry.requirePassage(p));
	}

	@Test void defaultJunctionConnectsBothLanesAndBindsThreeStationsInEitherDirection() {
		for (int sign : new int[]{-1, 1}) {
			List<Point> points = List.of(
					new Point(new BlockPos(30, 80, -80 * sign), true, true, ""),
					new Point(new BlockPos(30, 80, -40 * sign), true, true, ""),
					new Point(new BlockPos(30, 80, 0), false, true, "南湖"),
					new Point(new BlockPos(30, 80, 80 * sign), true, true, ""));
			var p = new Project();
			p.draft = new Draft("试车", "default", 0, points, Map.of(), Map.of());
			p.plan = RoutePlanner.plan(p.draft, Templates.defaults(), (x, z) -> 78, 50000);
			assertTrue(p.plan.issues().stream().noneMatch(Issue::blocking), p.plan.issues().toString());
			RoadGeometry.requirePassage(p);
			var graph = RoadGeometry.build(p);
			assertEquals(3, graph.stations().size());
			for (var station : graph.stations()) {
				assertEquals(30.5 - sign, station.position().x());
				var road = graph.roads().stream().filter(r -> r.id().equals(station.roadId())).findFirst().orElseThrow();
				assertTrue(road.points().stream().allMatch(pt -> pt.x() == 30.5 - sign));
				DoubleSummaryStatistics range = road.points().stream().mapToDouble(RoadGeometry.Vertex::z).summaryStatistics();
				assertTrue(range.getMin() <= station.position().z() && station.position().z() <= range.getMax());
			}
			// Incidence at branch endpoints must connect the two through tracks
			// without publishing lower activator rails as passenger roads.
			Map<RoadGeometry.Vertex, Set<RoadGeometry.Vertex>> nodes = new HashMap<>();
			for (var road : graph.roads()) {
				assertTrue(road.points().stream().allMatch(v -> v.y() == 80.125));
				var a = road.points().get(0);
				var b = road.points().get(road.points().size() - 1);
				nodes.computeIfAbsent(a, k -> new HashSet<>()).add(b);
				nodes.computeIfAbsent(b, k -> new HashSet<>()).add(a);
			}
			Set<RoadGeometry.Vertex> seen = new HashSet<>();
			Queue<RoadGeometry.Vertex> next = new ArrayDeque<>();
			next.add(nodes.keySet().iterator().next());
			while (!next.isEmpty()) {
				var v = next.remove();
				if (seen.add(v)) next.addAll(nodes.get(v));
			}
			assertEquals(nodes.keySet(), seen);
			assertEquals(4, seen.stream().filter(v -> Math.abs(v.z()) >= 80).count());
			for (Cell c:p.plan.cells()) {
				if (c.source().contains("车站") && zongheng.modid.template.Material.machine(c.state())
						&& !(c.state().getBlock() instanceof net.minecraft.block.AbstractRailBlock)) p.faults.add(c.pos().asLong());
			}
			assertFalse(p.faults.isEmpty());
			assertTrue(RoadGeometry.build(p).stations().isEmpty());
		}
	}
}
