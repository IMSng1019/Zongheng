package zongheng.modid.plan;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.template.*;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoutePlannerTest {
	private static List<Template> defaults;
	private static final Terrain PLAIN = (x, z) -> 63;

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
		defaults = Templates.defaults();
	}

	private static Point point(int x, int z) {
		return new Point(new BlockPos(x, 64, z), false, true, "");
	}

	private static Draft draft(int width, Map<String, String> choices, Point... points) {
		return new Draft("试验线", "default", width, List.of(points), choices, Map.of());
	}

	private static Plan plan(Terrain terrain, Draft draft) {
		return RoutePlanner.plan(draft, defaults, terrain, 200000);
	}

	private static Map<BlockPos, Cell> valid(Plan plan) {
		assertTrue(plan.issues().stream().noneMatch(Issue::blocking), () -> plan.issues().stream().limit(4).toList().toString());
		return plan.cells().stream().collect(Collectors.toMap(Cell::pos, Function.identity()));
	}

	@Test void railTurnsInEveryDirectionAndRepairsBareRoadbed() {
		for (String variant : List.of("直角弯（小）", "直角弯（大）")) {
			for (int i : new int[]{-1, 1}) for (int j : new int[]{-1, 1}) {
				Plan p = plan(PLAIN, draft(0, Map.of("CORNER", variant), point(30 * i, 0), point(0, 0), point(0, 30 * j)));
				var cells = valid(p);
				for (int lane : new int[]{-1, 1}) {
					assertTrue(cells.get(new BlockPos(30 * i, 64, lane)).state().isOf(Blocks.POWERED_RAIL));
					assertTrue(cells.get(new BlockPos(lane, 64, 30 * j)).state().isOf(Blocks.POWERED_RAIL));
				}
				assertTrue(cells.values().stream().anyMatch(c -> c.source().equals(variant) && c.state().isOf(Blocks.RAIL)));
			}
		}
	}

	@Test void slopeKeepsLowAndHighEndpointsAndReportsShortfall() {
		Point high = new Point(new BlockPos(20, 69, 0), false, true, "");
		for (boolean reverse : List.of(true, false)) {
			Plan result = plan(PLAIN, draft(0, Map.of(), reverse ? high : point(0, 0), reverse ? point(0, 0) : high));
			var cells = valid(result);
			for (int i = 0; i <= 20; i++) {
				var c = cells.get(new BlockPos(i, 64 + i / 4, 1));
				assertNotNull(c);
				assertTrue(c.state().getBlock() instanceof AbstractRailBlock);
			}
		}
		Plan p = plan(PLAIN, draft(0, Map.of(), point(4, 0), high));
		assertTrue(p.issues().stream().anyMatch(e -> e.reason().contains("还差 4 格")));
	}

	@Test void standardJunctionPlacesOnlyTwelveRightHandFilters() {
		var center = new Point(new BlockPos(0, 64, 0), false, true, "南湖");
		Plan p = plan(PLAIN, draft(0, Map.of(), point(0, -25), center, point(0, 25)));
		var cells = valid(p);
		assertEquals(32, cells.values().stream().filter(c -> c.state().isOf(Blocks.HOPPER)).count());
		assertEquals(12, p.filters().size());
		for (Direction outward : Piece.SIDES) {
			BlockPos entrance = center.pos().offset(outward, 12).offset(outward.rotateYCounterclockwise());
			for (int n = 0; n < 3; n++) {
				BlockPos hopper = entrance.offset(outward, -n).down();
				assertTrue(cells.get(hopper).state().isOf(Blocks.HOPPER));
				assertTrue(p.filters().contains(new Filter(hopper, List.of("南湖直行", "南湖左转", "南湖右转").get(n))));
			}
		}
	}

	@Test void customStraightDoesNotBorrowTemplates() {
		var t = defaults.stream().filter(v -> v.name().equals("直线")).findFirst().orElseThrow();
		var blocks = new LinkedHashMap<>(t.blocks());
		blocks.keySet().removeIf(pos -> pos.getZ() > 7);
		var shorter = new Template("八格", Kind.STRAIGHT, 0, 5, 2, 8, blocks,
				List.of(new Port(new BlockPos(2, 1, 0), Direction.NORTH), new Port(new BlockPos(2, 1, 7), Direction.SOUTH)),
				false, false, 8, List.of());
		Plan p = RoutePlanner.plan(draft(0, Map.of(), point(0, 0), point(0, 18)), List.of(shorter), PLAIN, 500);
		var cells = valid(p);
		assertEquals(38, cells.values().stream().filter(c -> c.state().isOf(Blocks.POWERED_RAIL)).count());
		assertEquals(6, cells.values().stream().filter(c -> c.derived() && c.state().isOf(Blocks.POWERED_RAIL)).count());
		assertTrue(cells.values().stream().allMatch(c -> c.source().equals("八格")));
	}

	@Test void stationVariantsAreKeptWhole() {
		var station = new Point(new BlockPos(0, 64, 0), true, true, "");
		for (String name : List.of("车站", "铁路车站（含完整红石结构）", "冰道车站")) {
			Plan p = plan(PLAIN, draft(name.contains("冰") ? 7 : 0, Map.of("STATION", name), point(-30, 0), station, point(30, 0)));
			var cells = valid(p);
			assertTrue(cells.values().stream().anyMatch(c -> c.source().equals(name)));
		}
	}

	@Test void iceWidthsAndVariants() {
		for (int width : new int[]{5, 7}) for (String type : List.of("单", "双")) {
			String prefix = "冰道 " + width + "格 ";
			var choices = Map.of("CORNER", prefix + "直角弯 " + type, "STRAIGHT", prefix + "直线 " + type);
			Plan p = plan(PLAIN, draft(width, choices, point(0, 30), point(0, 0), point(30, 0)));
			var cells = valid(p);
			for (int offset = -width / 2; offset <= width / 2; offset++) {
				BlockPos pos = new BlockPos(20, 64, offset);
				assertTrue(cells.get(pos).state().isOf(Blocks.BLUE_ICE));
				for (int i = 1; i <= 3; i++) assertTrue(cells.get(pos.up(i)).state().isAir());
			}
		}
	}

	@Test void piersLandUnderIndependentSpansAndDeckHeightDoesNotMove() {
		Terrain sea = (x, z) -> z < 0 || z >= 26 ? 62 : z < 13 ? 45 : 40;
		Plan p = plan(sea, draft(0, Map.of("BRIDGE", "直线 桥1"), point(0, -5), point(0, 30)));
		var cells = valid(p);
		long logs = defaults.stream().filter(t -> t.name().equals("直线 桥1")).findFirst().orElseThrow()
				.blocks().values().stream().filter(s -> s.isOf(Blocks.OAK_LOG)).count();
		assertEquals(132, cells.values().stream().filter(c -> c.source().equals("直线 桥1")
				&& c.state().isOf(Blocks.OAK_LOG)).count() - 2 * logs);
		for (int z = 0; z < 26; z++) assertTrue(cells.get(new BlockPos(1, 64, z)).state().isOf(Blocks.POWERED_RAIL));
		assertTrue(p.supports().stream().anyMatch(s -> s.getY() == 40));
		assertTrue(p.supports().stream().anyMatch(s -> s.getY() == 45));
	}

	@Test void shoreRequiresConfirmationAndUnsurveyedTerrainBlocksBuilding() {
		Plan p = plan((x, z) -> z < 0 || z > 28 ? 62 : 40, draft(0, Map.of(), point(0, -5), point(0, 24)));
		assertTrue(p.issues().stream().anyMatch(i -> i.blocking() && i.pos().getZ() == 29));
		assertEquals(24, p.centers().get(p.centers().size() - 1).getZ());
		assertTrue(p.cells().stream().anyMatch(c -> c.pos().getZ() == 29 && c.source().startsWith("延伸 · ")));
		assertEquals(10, p.extensionCost().get("minecraft:powered_rail"));
		Plan unknown = plan((x,z) -> Terrain.UNKNOWN, draft(0, Map.of(), point(0, 0), point(2000, 0)));
		assertTrue(unknown.issues().stream().anyMatch(i -> i.blocking() && i.reason().contains("待勘察")));
	}

	@Test void extendingBothEndsUsesTheSamePierLayoutAsTheConfirmedEndpoints() {
		Terrain sea = (x,z) -> z <= 0 || z >= 40 ? 62 : 38;
		Plan preview = plan(sea, draft(0, Map.of(), point(0, 4), point(0, 36)));
		assertEquals(2, preview.issues().stream().filter(i -> i.reason().contains("建议延至")).count());
		Plan accepted = plan(sea, draft(0, Map.of(), point(0, 0), point(0, 40)));
		var exact = valid(accepted);
		assertEquals(accepted.cells().size(), preview.cells().size());
		for (Cell c : preview.cells()) assertSame(exact.get(c.pos()).state(), c.state());
		assertEquals(accepted.supports(), preview.supports());
		assertEquals(16, preview.extensionCost().get("minecraft:powered_rail"));
		assertTrue(preview.extensionCost().get("minecraft:oak_log") > 16);
		assertTrue(accepted.extensionCost().isEmpty());
	}

	@Test void joinsSameLevelRoadsAndPreservesWholeMachine() {
		BlockPos center = point(0, 0).pos();
		Terrain oldRoad = new Terrain() {
			public int ground(int x, int z) { return 63; }
			public Set<Direction> connections(BlockPos pos, int width) {
				return center.equals(pos) ? Set.of(Direction.WEST, Direction.EAST) : Set.of();
			}
		};
		for (int width : new int[]{0, 5, 7}) for (int end : new int[]{0, 20}) {
			var draft = new Draft("接入", "default", width, List.of(point(0, -25), point(0, end)), Map.of(),
					Map.of(center.asLong(), "南湖"));
			Plan p = plan(oldRoad, draft);
			var cells = valid(p);
			assertEquals(List.of(center), p.junctions());
			assertEquals(width == 0 ? 12 : 0, p.filters().size());
			if (width > 0) {
				String source = cells.get(center).source();
				assertTrue(source.contains(end == 0 ? "T字" : "十字"), source);
			}
		}
	}

	@Test void allGradesPassThroughRockWithClearance() {
		Terrain rock = (x, z) -> 90;
		Point high = new Point(new BlockPos(25, 69, 0), false, true, "");
		for (String name : List.of("45度斜坡", "k=0.25斜坡", "k=0.33斜坡", "k=0.5斜坡")) {
			Plan p = plan(rock, draft(0, Map.of("SLOPE", name), point(0, 0), high));
			var cells = valid(p);
			assertTrue(cells.values().stream().anyMatch(c -> c.source().contains("隧道")));
			for (BlockPos axis : p.centers()) for (int lane : new int[]{-1,1}) {
				BlockPos rail = axis.south(lane);
				assertTrue(cells.get(rail).state().getBlock() instanceof AbstractRailBlock);
				assertTrue(cells.get(rail.up(2)).state().isAir());
			}
		}
	}

	@Test void reverseTravelPreservesRailAxisAndDoesNotJoinOtherLevels() {
		Terrain crossing = new Terrain() {
			public int ground(int x, int z) { return 62; }
			public Set<Direction> connections(BlockPos p, int width) {
				return p.equals(point(0,0).pos()) ? Set.of(Direction.EAST, Direction.WEST) : Set.of();
			}
		};
		Point high = new Point(new BlockPos(0, 69, 24), false, true, "");
		Point low = new Point(new BlockPos(0, 69, -24), false, true, "");
		var result = plan(crossing, draft(0, Map.of(), high, low));
		assertTrue(result.junctions().isEmpty());
		var map = valid(result);
		for (int z = -24; z <= 24; z++) for (int lane : new int[]{-1, 1}) {
			var state = map.get(new BlockPos(lane, 69, z)).state();
			assertEquals(net.minecraft.block.enums.RailShape.NORTH_SOUTH,
					state.get(net.minecraft.state.property.Properties.STRAIGHT_RAIL_SHAPE));
		}
	}

	@Test void protectedStraightCannotBeTrimmedToMeetAnEndpoint() {
		var t = defaults.stream().filter(v -> v.name().equals("直线")).findFirst().orElseThrow();
		var locked = new Template("锁定", t.kind(), t.width(), t.sizeX(), t.sizeY(), t.sizeZ(), t.blocks(), t.ports(),
				false, true, t.repeat(), List.of());
		var p = RoutePlanner.plan(draft(0,Map.of(),point(0,0),point(0,18)),List.of(locked),PLAIN,1000);
		assertTrue(p.issues().stream().anyMatch(i -> i.blocking() && i.reason().contains("禁止裁切")));
		assertEquals(point(0,18).pos(), p.centers().get(18));
	}

	@Test void secondBridgeKeepsIndependentBases() {
		Terrain sea = (x,z) -> z < 0 || z >= 25 ? 62 : z < 12 ? 41 : 44;
		var p = plan(sea,draft(0,Map.of("BRIDGE","直线 桥2"),point(0,-8),point(0,35)));
		valid(p);
		assertTrue(p.supports().stream().anyMatch(s -> s.getY() == 41));
		assertTrue(p.supports().stream().anyMatch(s -> s.getY() == 44));
		assertTrue(p.cells().stream().noneMatch(c -> c.pier() && c.pos().getY() >= 60));
	}

	@Test void slopeAtAThroughPointOwnsItsLowCell() {
		Point high = new Point(new BlockPos(30, 69, 0), false, true, "");
		Point next = new Point(new BlockPos(40, 69, 0), false, true, "");
		for (boolean reverse : List.of(true, false)) {
			Plan p = plan(PLAIN, reverse
					? draft(0, Map.of(), next, high, point(10,0), point(0,0))
					: draft(0, Map.of(), point(0,0), point(10,0), high, next));
			var map = valid(p);
			for (int x = 10; x <= 30; x++) {
				BlockPos center = new BlockPos(x, 64 + (x - 10) / 4, 0);
				assertTrue(p.centers().contains(center));
				assertTrue(map.containsKey(center.north()));
				assertTrue(map.containsKey(center.south()));
			}
		}
	}

	@Test void noFootCanBalanceOnOneRaisedRock() {
		var draft = draft(0, Map.of("BRIDGE","直线 桥1"),point(0,-5),point(0,18));
		Terrain sea = (x,z) -> z < 0 || z >= 13 ? 62 : 40;
		BlockPos anchor = plan(sea,draft).supports().stream().filter(p -> p.getY()==40).findFirst().orElseThrow();
		Plan result = plan((x,z) -> x == anchor.getX() && z == anchor.getZ() ? 45 : sea.ground(x,z),draft);
		valid(result);
		assertEquals(45,result.supports().stream().filter(p -> p.getY()==40).count());
		assertEquals(45,result.cells().stream().filter(c -> c.pier() && c.pos().getY()==41).count());
	}

	@Test void checksEachLaneAndLooksBelowElevatedDecks() {
		var draft = draft(0, Map.of(),point(0,0),point(0,35));
		Terrain terrain = new Terrain() {
			public int ground(int x, int z) { return x == 1 && z >= 20 ? 72 : z < 8 ? 74 : 62; }
			public boolean solid(BlockPos p) {
				return p.getZ() < 8 ? p.getY() == 74 || p.getY() <= 62 : Terrain.super.solid(p);
			}
		};
		var map = valid(plan(terrain,draft));
		assertFalse(map.containsKey(new BlockPos(0,68,4)));
		assertTrue(map.get(new BlockPos(0,68,22)).source().contains("隧道"));
	}

	@Test void retainsNamedStationStopsAndRejectsInternalRailGap() {
		var station = new Point(new BlockPos(0,64,0),true,true,"");
		var draft = draft(0,Map.of("STATION","车站"),point(-30,0),station,point(30,0));
		Plan good = plan(PLAIN,draft);
		var cells = valid(good);
		List<BlockPos> stops = good.stationStops().get(station.pos().asLong());
		assertFalse(stops.isEmpty());
		for (BlockPos p : stops) assertTrue(cells.get(p).state().getBlock() instanceof AbstractRailBlock);
		var original = defaults.stream().filter(t -> t.name().equals("车站")).findFirst().orElseThrow();
		var blocks = new LinkedHashMap<>(original.blocks());
		blocks.keySet().removeIf(p -> p.getZ() == 11 && blocks.get(p).getBlock() instanceof AbstractRailBlock);
		var fault = new Template("车站",Kind.STATION,0,original.sizeX(),original.sizeY(),original.sizeZ(),
				blocks,original.ports(),true,true,0,List.of());
		var altered = defaults.stream().map(t -> t == original ? fault : t).toList();
		var p = RoutePlanner.plan(draft,altered,PLAIN,50000);
		assertTrue(p.issues().stream().anyMatch(i -> i.blocking() && i.reason().contains("轨道中断")));
	}

	@Test void partialRunsRequirePowerAndAvoidSplittingTheProtectedRange() {
		var original = defaults.stream().filter(t -> t.name().equals("直线")).findFirst().orElseThrow();
		var blocks = new LinkedHashMap<>(original.blocks());
		blocks.keySet().removeIf(p -> p.getZ() < 12 && blocks.get(p).isOf(Blocks.LEVER));
		var lock = new Template.Zone(new BlockPos(0,0,0),new BlockPos(4,1,7));
		var custom = new Template("带电端",Kind.STRAIGHT,0,5,2,13,blocks,original.ports(),
				false,false,3,List.of(),List.of(lock),List.of(),"",false);
		var p = RoutePlanner.plan(draft(0,Map.of(),point(0,0),point(0,5)),List.of(custom),PLAIN,1000);
		var map = valid(p);
		assertEquals(4,map.values().stream().filter(c -> c.state().isOf(Blocks.LEVER)).count());
	}

	@Test void iceLiftMustBeVerifiedAndUsedWhole() {
		var blocks = new LinkedHashMap<BlockPos,net.minecraft.block.BlockState>();
		for (int z = 0; z < 6; z++) for (int x = 0; x < 5; x++)
			blocks.put(new BlockPos(x,z/3,z),Blocks.BLUE_ICE.getDefaultState());
		var draft = draft(5,Map.of(),point(0,0),new Point(new BlockPos(0,65,5),false,true,""));
		for (boolean verified : List.of(true,false)) {
			var t = new Template("升降",Kind.SLOPE,5,5,2,6,blocks,List.of(
					new Port(new BlockPos(2,0,0),Direction.NORTH),new Port(new BlockPos(2,1,5),Direction.SOUTH)),
					false,true,6,List.of(),List.of(),List.of(),"",verified);
			Plan p = RoutePlanner.plan(draft,List.of(t),PLAIN,500);
			if (verified) {
				assertEquals(30,valid(p).values().stream().filter(c -> c.state().isOf(Blocks.BLUE_ICE)).count());
			} else assertTrue(p.issues().stream().anyMatch(Issue::blocking));
		}
	}

	@Test void lowerBankUsesAnAddedSlopeWithTheOldEndpointRetained() {
		Terrain shore = (x,z) -> z < 0 ? 62 : z >= 20 ? 60 : 35;
		for (boolean first : List.of(false, true)) {
			var start = point(0,-6);
			var end = point(0,12);
			var preview = plan(shore, first ? draft(0, Map.of(), end, start) : draft(0, Map.of(), start, end));
			Issue extension = preview.issues().stream().filter(i -> i.reason().contains("保留原端点")).findFirst().orElseThrow();
			assertEquals(new BlockPos(0,62,20), extension.pos());
			var land = new Point(extension.pos(),false,true,"");
			var fixed = plan(shore, first ? draft(0, Map.of(), land, end, start) : draft(0, Map.of(), start, end, land));
			var cells = valid(fixed);
			assertEquals(cells.size(),preview.cells().size());
			for (var c : preview.cells()) assertSame(cells.get(c.pos()).state(), c.state());
		}
	}

	@Test void bridgeTurnsOnlyOnAnAcceptedSuggestionAndAvoidsReservedArea() {
		Terrain coast = new Terrain() {
			public int ground(int x,int z) { return z < 0 || x <= -17 ? 62 : 32; }
			public boolean blocked(BlockPos p) { return p.getZ() > 29; }
		};
		var base = point(0, -4);
		var end = point(0, 23);
		Plan preview = plan(coast,draft(0, Map.of(),base,end));
		var offer = preview.issues().stream().filter(i -> i.reason().contains("加接弯桥")).findFirst().orElseThrow();
		assertEquals(new BlockPos(-17,64,23), offer.pos());
		assertEquals(end.pos(), preview.centers().get(preview.centers().size()-1));
		var result = plan(coast,draft(0, Map.of(),base,end,point(-17,23)));
		valid(result);
		assertTrue(result.cells().stream().anyMatch(c -> c.source().contains("直角弯 桥")));
		assertFalse(result.cells().stream().anyMatch(c -> coast.blocked(c.pos())));
	}
}
