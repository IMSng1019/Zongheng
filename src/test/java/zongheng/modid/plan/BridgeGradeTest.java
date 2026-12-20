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

import static org.junit.jupiter.api.Assertions.*;

class BridgeGradeTest {
	private static List<Template> templates;

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
		templates = Templates.defaults();
	}

	private static Draft line(Map<String,String> choices, BlockPos... positions) {
		return new Draft("跨谷", "default", 0,
				Arrays.stream(positions).map(p -> new Point(p, false, true, "")).toList(), choices, Map.of());
	}

	private static Plan connected(Draft draft, Terrain terrain) {
		var result = RoutePlanner.plan(draft, templates, terrain, 100000);
		assertTrue(result.issues().stream().noneMatch(Issue::blocking), () -> result.issues().stream().limit(3).toList().toString());
		for (int sign : new int[]{1, -1}) {
			var run = RouteSimulation.trace(draft, result, 0, sign);
			assertTrue(run.warnings().isEmpty(), () -> run.warnings().stream().limit(3).map(i -> run.steps().get(i)).toList().toString());
		}
		return result;
	}

	@Test void shortensAndLengthensTheSameBridgeWithoutBuryingItsShoes() {
		var draft = line(Map.of("BRIDGE", "直线 桥1"), new BlockPos(0,64,-4), new BlockPos(0,64,30));
		Terrain valley = (x,z) -> z < 0 || z >= 26 ? 62 : z < 13 ? 52 : 38;
		Plan result = connected(draft, valley);
		for (int bed : new int[]{52,38}) {
			assertEquals(45, result.supports().stream().filter(p -> p.getY() == bed).count());
			assertEquals(45, result.cells().stream().filter(c -> c.pier() && c.pos().getY() == bed + 1
					&& c.state().isOf(Blocks.STONE_BRICKS)).count());
		}
		assertTrue(result.cells().stream().filter(Cell::pier).allMatch(c -> c.pos().getY() > valley.ground(c.pos().getX(),c.pos().getZ())));
	}

	@Test void evenShallowShortAndOneSidedGapsHaveASupport() {
		var draft = line(Map.of(), new BlockPos(0,64,-5), new BlockPos(0,64,35));
		Terrain ground = (x,z) -> z == 0 && x == 1 ? 61 : z >= 4 && z < 10 ? 32 : z >= 13 && z < 30 ? 58 : 62;
		Plan result = connected(draft, ground);
		for (int bed : new int[]{61,32,58}) {
			assertTrue(result.supports().stream().anyMatch(p -> p.getY() == bed && result.cells().stream()
					.anyMatch(c -> c.pier() && c.pos().equals(p.up()))), "没有落在 Y=" + bed + " 的桥墩");
		}
		assertTrue(result.cells().stream().noneMatch(c -> c.pos().getY() <= ground.ground(c.pos().getX(), c.pos().getZ())));
	}

	@Test void blendsNeighbouringGradesAndSpreadsGentleRisesAcrossTheWholeRun() {
		for (int length : new int[]{9,13,17,43}) {
			var a = new BlockPos(0,64,0);
			var b = a.east(length).up(5);
			var result = connected(line(Map.of(),a,b), (x,z) -> 62 + 5 * x / length);
			assertEquals(length + 1, result.centers().size());
			for (int i = 0; i <= length; i++) {
				double expected = 64 + (double)i * 5 / length;
				assertTrue(Math.abs(expected - result.centers().get(i).getY()) < 1, result.centers()::toString);
			}
			if (length < 20) {
				var names = new HashSet<String>();
				for (var c : result.cells()) if (TrackSafety.uphill(c.state()) != null) names.add(c.source().split(" · ")[0]);
				List<String> grades = List.of("45度斜坡","k=0.5斜坡","k=0.33斜坡","k=0.25斜坡");
				assertEquals(Set.of(grades.get(length / 5 - 1), grades.get(length / 5)), names);
			}
		}
	}

	@Test void followsActualRailLevelsAcrossSeveralSlopesAndVaryingBedsInBothDirections() {
		for (Direction dir : Piece.SIDES) {
			var a = new BlockPos(0,68,0);
			var b = a.offset(dir,33).up(10);
			var c = b.offset(dir,15).down(6);
			var d = c.offset(dir,17).up(7);
			Terrain ground = (x,z) -> {
				int n = x * dir.getOffsetX() + z * dir.getOffsetZ();
				return n <= 0 ? 66 : n >= 65 ? 77 : n < 14 ? 44 : n < 43 ? 52 : 39;
			};
			for (boolean reverse : List.of(false,true)) {
				var draft = reverse ? line(Map.of(),d,c,b,a) : line(Map.of(),a,b,c,d);
				var result = connected(draft, ground);
				assertEquals(66, result.centers().size());
				assertTrue(result.centers().containsAll(List.of(a,b,c,d)));
				for (int bed : new int[]{44,52,39}) assertTrue(result.supports().stream().anyMatch(p -> p.getY() == bed),
						() -> "缺少桥墩 " + bed + " " + result.supports());
				assertTrue(result.cells().stream().anyMatch(cell -> cell.pier() && cell.pos().getY() > a.getY()));
				assertTrue(result.cells().stream().noneMatch(cell -> cell.pier() && cell.state().getBlock() instanceof AbstractRailBlock));
			}
		}
	}

	@Test void twoGradesCanShareTheLevelBottomOfAValley() {
		var bottom = new BlockPos(0,64,0);
		var a = bottom.west(10).up(5);
		var b = bottom.east(8).up(4);
		for (boolean reverse : List.of(false,true)) {
			var draft = line(Map.of("SLOPE","k=0.5斜坡"), reverse ? b : a, bottom, reverse ? a : b);
			var result = connected(draft, (x,z) -> 62);
			for (BlockPos p : result.centers()) assertEquals(64 + Math.abs(p.getX())/2, p.getY());
		}
	}

	@Test void steepSideOwnsTheOnlyPossibleValleyRailInEitherDrawingDirection() {
		BlockPos valley = new BlockPos(0,64,0);
		var steep = valley.west(5).up(5);
		var gentle = valley.east(10).up(5);
		for (boolean reverse : List.of(false,true)) {
			var route = line(Map.of(), reverse ? gentle : steep, valley, reverse ? steep : gentle);
			var result = connected(route, (x,z) -> 62);
			for (var cell : result.cells()) {
				if (cell.pos().equals(valley.north())) assertEquals(Direction.WEST, TrackSafety.uphill(cell.state()));
			}
		}
		var impossible = line(Map.of(), steep, valley, valley.east(5).up(5));
		var blocked = RoutePlanner.plan(impossible, templates, (x,z) -> 62, 20000);
		assertTrue(blocked.issues().stream().anyMatch(Issue::blocking));
	}

	@Test void theSeawardApproachHasSeparateLowAndHighPierFoundations() {
		var low = new BlockPos(0,64,0);
		var high = low.south(16).up(14);
		var result = connected(line(Map.of(),low,high), (x,z) -> z == 0 ? 62 : z < 9 ? 48 : 39);
		assertTrue(result.cells().stream().anyMatch(c -> c.source().startsWith("入海 斜坡 接桥")));
		for (int y : new int[]{48,39}) assertTrue(result.supports().stream().anyMatch(p -> p.getY() == y), result.supports()::toString);
	}

	@Test void aShallowTurnIsSupportedAndDoesNotBuryItsDecorations() {
		var turn = new BlockPos(0,64,0);
		Terrain ground = (x,z) -> x <= -25 || z >= 25 ? 62 : 59;
		var result = connected(line(Map.of(), turn.west(25),turn,turn.south(25)),ground);
		assertTrue(result.cells().stream().anyMatch(c -> c.pier() && c.source().startsWith("直角弯 桥")));
		assertTrue(result.cells().stream().noneMatch(c -> c.pos().getY() <= 59));
	}

	@Test void compactPiersCannotCrossAClaimOrStandOverTheVoid() {
		var a = new BlockPos(0,64,0);
		var draft = line(Map.of(),a,a.south(10));
		for (int h : new int[]{Terrain.UNKNOWN,Terrain.VOID,57}) {
			Terrain t = new Terrain() {
				public int ground(int x,int z) { return z == 5 ? h : 62; }
				public boolean blocked(BlockPos p) { return p.getY() == 59 && p.getZ() == 5; }
			};
			var result = RoutePlanner.plan(draft,templates,t,20000);
			assertTrue(result.issues().stream().anyMatch(Issue::blocking));
		}
	}

	@Test void feasibleRunsJoinIncludingShortCapsAndShallowApproaches() {
		for (int length = 1; length <= 20; length++) for (int rise = 1; rise <= length; rise++) {
			var a = new BlockPos(0,64,0);
			var b = a.south(length).up(rise);
			Plan result = connected(line(Map.of(),a,b), (x,z) -> 62);
			assertEquals(length+1,result.centers().size());
			assertEquals(a,result.centers().get(0));
			assertEquals(b,result.centers().get(length));
			assertEquals(2*rise,result.cells().stream().filter(c -> TrackSafety.uphill(c.state()) == Direction.SOUTH).count());
		}
	}

	@Test void upperStructureDoesNotHideTheGroundBelowACompactPier() {
		Terrain terrain = new Terrain() {
			public int ground(int x, int z) { return z < 1 || z > 5 ? 62 : 77; }
			public boolean solid(BlockPos p) {
				if (p.getZ() < 1 || p.getZ() > 5) return Terrain.super.solid(p);
				return p.getY() == 77 || p.getY() <= 53;
			}
		};
		Plan result = connected(line(Map.of(),new BlockPos(0,64,-5),new BlockPos(0,64,10)),terrain);
		assertTrue(result.supports().stream().anyMatch(p -> p.getY() == 53));
	}

	@Test void narrowDeckCrossingUsesABeamAndKeepsTheLowerLaneClear() {
		var draft = line(Map.of(),new BlockPos(0,69,-5),new BlockPos(0,69,18));
		Terrain terrain = new Terrain() {
			public int ground(int x, int z) { return z < 0 || z >= 13 ? 67 : 62; }
			public boolean blocked(BlockPos p) { return Math.abs(p.getZ()-4) <= 2 && p.getY() <= 66; }
		};
		var result = connected(draft,terrain);
		assertTrue(result.cells().stream().noneMatch(c -> terrain.blocked(c.pos())));
		assertTrue(result.cells().stream().anyMatch(Cell::pier));
		for (int z = 2; z <= 6; z++) {
			var beam = new BlockPos(0,67,z);
			assertTrue(result.cells().stream().anyMatch(c -> c.pos().equals(beam) && !c.pier() && c.state().isOf(Blocks.STONE_BRICKS)));
		}
	}

	@Test void validatesTheActualRailAtTheTopOfEachRise() {
		var start = new BlockPos(0,64,0);
		var draft = line(Map.of(),start,start.south(17).up(5));
		var result = connected(draft, (x,z) -> 62);
		var layout = new Layout((x,z) -> 62, 5000);
		result.cells().forEach(c -> layout.targets.put(c.pos(),c));
		var rise = result.cells().stream().filter(c -> TrackSafety.uphill(c.state()) == Direction.SOUTH).findFirst().orElseThrow();
		layout.targets.remove(rise.pos().south().up());
		TrackSafety.inspect(layout,0);
		assertTrue(layout.finish().issues().stream().anyMatch(i -> i.blocking() && i.pos().equals(rise.pos()) && i.reason().contains("接轨")));
	}

	@Test void slopePiersMeetTheSteppedUndersideAndAreBilledOnlyOnce() {
		var start = new BlockPos(0,64,0);
		var draft = line(Map.of("BRIDGE","直线 桥1"),start,start.south(27).up(10));
		Terrain terrain = (x,z) -> z <= 0 ? 62 : z >= 27 ? 72 : z <= 13 ? 39 : 47;
		var planner = RoutePlanner.prepare(draft,Map.of("default",templates),terrain,50000);
		planner.out.price = true;
		var result = planner.build();
		assertTrue(result.issues().stream().noneMatch(Issue::blocking),result.issues()::toString);
		int price = 0;
		for (Cell cell : result.cells()) if (!cell.state().isAir() && cell.pos().getZ() >= 1 && cell.pos().getZ() <= 26) {
			price += Material.count(cell.state()) + Material.extra(cell.state()).values().stream().mapToInt(n -> n).sum();
		}
		assertEquals(price,planner.out.bridgeItems);
		for (int z : new int[]{4,5,9,10,17,18,22,23}) {
			int railY = result.centers().get(z).getY();
			for (int x = -1; x <= 1; x++) {
				for (int y = terrain.ground(x,z)+1; y <= railY-6; y++) {
					var p = new BlockPos(x,y,z);
					var cell = planner.out.targets.get(p);
					assertTrue(cell != null && !cell.state().isAir(),p::toShortString);
					if (y < railY - 6) assertTrue(cell.pier(),p::toShortString);
				}
			}
		}
	}
}
