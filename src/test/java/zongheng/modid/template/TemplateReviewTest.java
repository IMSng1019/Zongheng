package zongheng.modid.template;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.MultifaceGrowthBlock;
import net.minecraft.nbt.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class TemplateReviewTest {
	@BeforeAll static void setup() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static NbtList vec(int x, int y, int z) {
		NbtList result = new NbtList();
		for (int component : new int[]{x, y, z}) result.add(NbtInt.of(component));
		return result;
	}

	private static byte[] structure(Map<BlockPos, BlockState> cells) throws IOException {
		var root = new NbtCompound();
		root.put("size", vec(16, 8, 16));
		Map<BlockState,Integer> ids = new LinkedHashMap<>();
		NbtList blocks = new NbtList(), palette = new NbtList();
		cells.forEach((pos, state) -> {
			NbtCompound entry = new NbtCompound();
			entry.putInt("state", ids.computeIfAbsent(state, key -> ids.size()));
			entry.put("pos", vec(pos.getX(), pos.getY(), pos.getZ()));
			blocks.add(entry);
		});
		ids.keySet().forEach(s -> palette.add(NbtHelper.fromBlockState(s)));
		root.put("palette", palette);
		root.put("blocks", blocks);
		var result = new ByteArrayOutputStream();
		NbtIo.writeCompressed(root, result);
		return result.toByteArray();
	}

	private static Map<BlockPos,BlockState> station() {
		Map<BlockPos,BlockState> cells = new LinkedHashMap<>();
		for (int z = 0; z < 9; z++) {
			for (int x = 0; x < 5; x++) cells.put(new BlockPos(x,0,z), Blocks.STONE.getDefaultState());
			for (int x : new int[]{1,3}) cells.put(new BlockPos(x,1,z), Blocks.RAIL.getDefaultState());
		}
		return cells;
	}

	private static Template parse(Map<BlockPos,BlockState> cells, String... edits) throws IOException {
		return Templates.read(Map.of("station.nbt", structure(cells)), List.of(edits)).get(0);
	}

	@Test void followsBothRailsAndRejectsMissingMiddleRows() throws IOException {
		var cells = station();
		Template ready = parse(cells, "stop 0 1 1 2");
		assertEquals("", ready.problem());
		assertEquals(List.of(new BlockPos(1,1,2), new BlockPos(3,1,4)), ready.stops());
		cells.remove(new BlockPos(1,1,4));
		assertTrue(parse(cells).problem().contains("断轨"));
		cells.remove(new BlockPos(3,1,4));
		var broken = parse(cells);
		assertEquals(2, broken.ports().size());
		assertTrue(broken.problem().contains("断轨"));
	}

	@Test void defaultStopsUseDetectorsOnEachRightHandEntry() {
		var t = Templates.defaults().stream().filter(a -> a.name().startsWith("铁路车站")).findFirst().orElseThrow();
		assertEquals(List.of(new BlockPos(12,4,12), new BlockPos(14,4,10)), t.stops());
	}

	@Test void rejectsIncompleteJunctionOrReclassifiedOriginal() {
		String file = "红石路口（默认直行）.litematic";
		var raw = Templates.resource(file);
		var region = new BlueprintReader().read(file, raw).get(0);
		var comparator = region.blocks().entrySet().stream().filter(e -> e.getValue().isOf(Blocks.COMPARATOR))
				.findFirst().orElseThrow();
		region.blocks().remove(comparator.getKey());
		Template damaged = new Analysis(region).build();
		assertTrue(damaged.problem().contains("电路"));
		assertTrue(damaged.filters().isEmpty());
		var falseLabel = Templates.read(Map.of(file, raw), List.of("kind 0 STATION 0", "remove 0 east", "remove 0 west")).get(0);
		assertTrue(falseLabel.problem().contains("接口"));
	}

	@Test void chargeEveryAttachedFaceAndRejectEmptyStates() throws IOException {
		var cells = station();
		BlockState empty = Blocks.GLOW_LICHEN.getDefaultState();
		assertThrows(IllegalArgumentException.class, () -> Material.validate(empty));
		BlockState lichen = empty.with(MultifaceGrowthBlock.getProperty(Direction.DOWN), true)
				.with(MultifaceGrowthBlock.getProperty(Direction.NORTH), true);
		cells.put(new BlockPos(0,1,3), Blocks.STONE.getDefaultState());
		cells.put(new BlockPos(0,1,4), lichen);
		var t = parse(cells);
		assertEquals(2, Material.count(t.blocks().get(new BlockPos(0,1,4))));
	}

	@Test void customStoneDeckSurvivesAquaticBackgroundAndSupportsExclusion() throws IOException {
		var cells = station();
		cells.put(new BlockPos(0,1,2), Blocks.WATER.getDefaultState());
		cells.put(new BlockPos(0,1,1), Blocks.SEAGRASS.getDefaultState());
		cells.put(new BlockPos(0,1,3), Blocks.DIRT.getDefaultState());
		var part = parse(cells, "exclude 0 0 1 3 0 1 3");
		assertEquals(45, part.blocks().values().stream().filter(s -> s.isOf(Blocks.STONE)).count());
		assertEquals(63, part.blocks().size());
		assertEquals("", part.problem());
	}

	@Test void separatesNestedSamplesWithNoEmptyPlaneAndPreservesTheirOffsets() throws IOException {
		Map<BlockPos, BlockState> nested = new HashMap<>();
		for (int x = 0; x < 11; x++) for (int z = 0; z < 11; z++)
			if (x == 0 || x == 10 || z == 0 || z == 10 || x == 5 && z == 5)
				nested.put(new BlockPos(x,0,z), Blocks.BRICKS.getDefaultState());
		var files = Map.of("split.nbt", structure(nested));
		assertEquals(2, Templates.read(files,List.of()).size());
		assertEquals(nested, Templates.read(files,List.of("merge 0 1")).get(0).blocks());
	}

	@Test void duplicateNamesAreStableAndLocalLocksPermitOtherCuts() throws IOException {
		var files = Map.of("a.nbt", structure(station()), "b.nbt", structure(station()));
		var pieces = Templates.read(files, List.of("name 0 南湖", "name 1 南湖", "lock 1 0 0 2 4 1 5"));
		assertEquals("南湖 #2", pieces.get(1).name());
		assertFalse(pieces.get(1).protectedCut());
		assertFalse(pieces.get(1).permits(Direction.Axis.Z, 4,0));
		assertTrue(pieces.get(1).permits(Direction.Axis.Z, 5,0));
		assertTrue(pieces.get(1).permits(Direction.Axis.Z, 8,6));
		assertThrows(IllegalArgumentException.class, () -> Templates.read(files,
				List.of("lock 0 0 0 2 4 1 5", "split 0 z 4")));
		var after = Templates.read(files, List.of("lock 0 0 0 2 4 1 5", "split 0 z 2"));
		assertEquals(0, after.get(1).locks().get(0).min().getZ());
	}

	@Test void iceLiftRequiresAttestationFullWidthAndNoWater() throws IOException {
		Map<BlockPos,BlockState> cells = new LinkedHashMap<>();
		for (int z = 0; z < 8; z++) for (int x = 0; x < 5; x++) {
			cells.put(new BlockPos(x,z > 3 ? 1 : 0,z), Blocks.BLUE_ICE.getDefaultState());
		}
		var files = Map.of("升降.nbt", structure(cells));
		var unverified = Templates.read(files, List.of()).get(0);
		assertEquals(Kind.SLOPE, unverified.kind());
		assertFalse(unverified.iceLift());
		assertTrue(unverified.problem().contains("试航"));
		assertTrue(Templates.read(files, List.of("lift 0")).get(0).iceLift());
		cells.put(new BlockPos(5,0,2), Blocks.WATER.getDefaultState());
		var wet = Templates.read(Map.of("升降.nbt", structure(cells)), List.of("lift 0")).get(0);
		assertFalse(wet.iceLift());
		assertTrue(wet.problem().contains("水流"));
		cells.remove(new BlockPos(5,0,2));
		cells.remove(new BlockPos(2,1,5));
		assertFalse(Templates.read(Map.of("升降.nbt", structure(cells)), List.of("lift 0")).get(0).iceLift());
	}
}
