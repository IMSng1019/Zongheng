package zongheng.modid.template;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.MultifaceGrowthBlock;
import net.minecraft.util.BlockRotation;
import zongheng.modid.plan.StateRotation;
import net.minecraft.nbt.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;

import static org.junit.jupiter.api.Assertions.*;

class TemplateInspectionTest {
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
		root.put("size", vec(27, 23, 27));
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


	@Test void sameGzipPayloadDifferentHeaderKeepsShoreMask() {
		String name = "入海 斜坡 接桥.litematic";
		byte[] bytes = Templates.resource(name);
		var original = Templates.read(Map.of(name, bytes), List.of()).get(0);
		bytes[4] ^= 1; // Only the GZIP timestamp changes.
		var same = Templates.read(Map.of(name, bytes), List.of()).get(0);
		assertNotEquals(original.sourceHash(), same.sourceHash());
		assertEquals(original.identity(), same.identity());
		assertEquals(original.blocks().size(), same.blocks().size(), "same selection, extra coal " +
				same.blocks().values().stream().filter(s -> s.isOf(Blocks.COAL_ORE)).count());
	}

	@Test void everyOriginalRetainsIdentityAndInterfacesThroughFourRotationsAndReencoding() throws IOException {
		int count = 0;
		for (Template reference : Templates.defaults()) {
			String file = reference.name() + ".litematic";
			byte[] bytes = Templates.resource(file);
			bytes[4] ^= 1;
			var renamed = Templates.read(Map.of("无名.litematic", bytes), List.of("name 0 新样板")).get(0);
			assertEquals(reference.kind(), renamed.kind(), file);
			assertEquals(reference.blocks(), renamed.blocks(), file);
			assertEquals(reference.quarterSlope(),renamed.quarterSlope(),file);
			var raw = new BlueprintReader(true).read(file, bytes).get(0);
			for (BlockRotation turn : BlockRotation.values()) {
				Map<BlockPos,BlockState> transformed = new LinkedHashMap<>();
				var dx = raw.size().getX()-1;
				var dz = raw.size().getZ()-1;
				BlockPos delta = switch(turn) {
					case NONE -> new BlockPos(1,1,1);
					case CLOCKWISE_90 -> new BlockPos(1+dz,1,1);
					case CLOCKWISE_180 -> new BlockPos(1+dx,1,1+dz);
					case COUNTERCLOCKWISE_90 -> new BlockPos(1,1,1+dx);
				};
				raw.blocks().forEach((p,s) -> transformed.put(p.rotate(turn).add(delta),StateRotation.rotate(s,turn)));
				var candidate = Templates.read(Map.of("test.nbt", structure(transformed)),List.of());
				String description = file + " " + turn;
				assertEquals(1,candidate.size(),description);
				var t = candidate.get(0);
				assertEquals("",t.problem(),description);
				assertEquals(reference.name(),t.identity().name(),description);
				assertEquals(reference.kind(), t.kind(),description);
				assertEquals(reference.width(), t.width(),description);
				assertEquals(reference.blocks().size(),t.blocks().size(),description);
				reference.blocks().forEach((p,s) -> assertEquals(StateRotation.rotate(s,turn),
						t.blocks().get(p.rotate(turn).add(delta)),description));
				for (Port p : reference.ports())
					assertTrue(t.ports().contains(new Port(p.center().rotate(turn).add(delta),turn.rotate(p.outward()))),description);
				assertEquals(reference.filters().size(),t.filters().size(),description);
				reference.filters().forEach((p,label) -> assertEquals(label,t.filters().get(p.rotate(turn).add(delta)),description));
				count++;
			}
		}
		assertEquals(124,count);
	}

	@Test void workshopActuallyPlansAndReportsMissingVariants() {
		var set = Templates.defaults();
		var line = set.stream().filter(t -> t.name().equals("直线")).findFirst().orElseThrow();
		for (var test : List.of(TrialAssembly.Test.SPLICE, TrialAssembly.Test.SHORT, TrialAssembly.Test.TURN,
				TrialAssembly.Test.STATION, TrialAssembly.Test.CROSS)) {
			var plan = TrialAssembly.run(set,line,test,29);
			assertFalse(plan.cells().isEmpty(),test.toString());
			assertTrue(plan.issues().stream().noneMatch(Issue::blocking),test+" "+plan.issues());
		}
		var missing = TrialAssembly.run(List.of(line),line,TrialAssembly.Test.TURN,24);
		assertTrue(missing.issues().stream().anyMatch(Issue::blocking));
	}

	@Test void airBorderOnUnchangedJunctionKeepsFilterRecipe() throws IOException {
		Template machine = Templates.defaults().stream().filter(t -> !t.filters().isEmpty()).findFirst().orElseThrow();
		Map<BlockPos,BlockState> padded = new LinkedHashMap<>();
		machine.blocks().forEach((p,s) -> padded.put(p.add(1,1,1), s));
		Template t = Templates.read(Map.of("road.nbt", structure(padded)), List.of()).get(0);
		assertEquals(4, t.ports().size());
		assertEquals(1532, t.blocks().size());
		assertEquals("", t.problem());
		assertEquals(12, t.filters().size());
	}

	@Test void exclusionMustKeepStopOutsideExcludedRegion() throws IOException {
		var cells = station();
		cells.put(new BlockPos(0,1,5),Blocks.DIRT.getDefaultState());
		var before = parse(cells, "stop 0 1 1 2");
		var after = parse(cells, "stop 0 1 1 2", "exclude 0 0 1 5 0 1 5");
		assertEquals(before.stops(), after.stops());
	}

	@Test void parallelSamplesNeedSplitOrAmbiguityWarning() throws IOException {
		var cells = station();
		station().forEach((p,s) -> cells.put(p.east(6),s));
		var pieces = Templates.read(Map.of("station.nbt", structure(cells)),List.of());
		var piece = pieces.get(0);
		assertTrue(pieces.size() == 2 || !piece.problem().isBlank(),
				"single accepted sample x=" + piece.sizeX() + " blocks=" + piece.blocks().size() + " ports=" + piece.ports());
	}

	@Test void bottomSlabCannotSupportTrack() throws IOException {
		var cells = station();
		cells.put(new BlockPos(1,0,3), Blocks.STONE_SLAB.getDefaultState());
		Template template = parse(cells);
		assertFalse(template.problem().isBlank(), "accepted bottom slab as rail support");
	}

	@Test void userSetPackedIceDoesNotIntroduceBlueIce() throws IOException {
		Map<BlockPos,BlockState> line = new LinkedHashMap<>();
		for (int z=0;z<8;z++) {
			for (int x=1;x<=5;x++) line.put(new BlockPos(x,0,z), Blocks.PACKED_ICE.getDefaultState());
			for (int x:new int[]{0,6}) line.put(new BlockPos(x,1,z), Blocks.OAK_PLANKS.getDefaultState());
		}
		String station = "冰道车站.litematic";
		var pieces = Templates.read(Map.of("ice.nbt",structure(line), station, Templates.resource(station)),List.of());
		assertTrue(pieces.stream().flatMap(t -> t.blocks().values().stream()).noneMatch(s -> s.isOf(Blocks.BLUE_ICE)));
		Draft draft = new Draft("packed","custom",5,List.of(new Point(new BlockPos(0,64,-28),false,true,""),
				new Point(new BlockPos(0,64,0),true,true,""),new Point(new BlockPos(0,64,28),false,true,"")),Map.of(),Map.of());
		var plan = RoutePlanner.plan(draft,pieces,(x,z) -> 63,50000);
		assertTrue(plan.issues().stream().noneMatch(Issue::blocking),plan.issues().toString());
		assertEquals(0, plan.cells().stream().filter(c -> c.state().isOf(Blocks.BLUE_ICE)).count());
	}

	@Test void validStationVariantIsPreferredOverBrokenVariant() throws IOException {
		var broken = station();
		broken.remove(new BlockPos(1,1,4));
		var pieces = Templates.read(Map.of("a-station.nbt",structure(broken),"b-station.nbt",structure(station()),
				"直线.litematic",Templates.resource("直线.litematic")),List.of());
		assertEquals(1,pieces.stream().filter(t -> t.kind()==Kind.STATION && t.problem().isEmpty()).count());
		Draft draft = new Draft("rail","custom",0,List.of(new Point(new BlockPos(0,64,-28),false,true,""),
				new Point(new BlockPos(0,64,0),true,true,""),new Point(new BlockPos(0,64,28),false,true,"")),Map.of(),Map.of());
		var plan = RoutePlanner.plan(draft,pieces,(x,z) -> 63,50000);
		assertTrue(plan.issues().stream().noneMatch(Issue::blocking),plan.issues().toString());
	}
}
