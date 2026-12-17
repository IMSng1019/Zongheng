package zongheng.modid.template;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.nbt.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TemplatesTest {
	@BeforeAll static void initialize() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private Template find(String name) {
		return Templates.defaults().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
	}

	@Test void allBundledPhysicalInterfaces() {
		assertEquals(31, Templates.defaults().size());
		for (Template t : Templates.defaults()) {
			assertTrue(t.problem().isEmpty(), t.name() + " " + t.problem());
			if (List.of("直角弯（大）", "冰道车站").contains(t.name())) {
				assertTrue(t.ports().isEmpty());
				continue;
			}
			assertNotEquals(Kind.UNKNOWN, t.kind(), t.name());
			assertEquals(t.name().contains("十字") || t.name().contains("红石路口") ? 4 :
					t.name().contains("T字") ? 3 : 2, t.ports().size(), t.name());
			assertEquals(t.name().contains("5格") ? 5 : t.name().contains("7格") ? 7 : 0, t.width(), t.name());
			assertTrue(t.blocks().values().stream().noneMatch(s -> s.isOf(Blocks.WATER) || s.isOf(Blocks.COAL_ORE)));
		}
		assertEquals(4, find("45度斜坡").rise());
		assertEquals(2, find("k=0.25斜坡").rise());
		assertEquals(22, find("铁路车站（含完整红石结构）").run());
		assertEquals(13, find("直线").sizeZ());
		assertEquals(2, find("直线").repeat());
		assertEquals(Kind.BRIDGE_SLOPE, find("入海 斜坡 接桥").kind());
	}

	@Test void recognizesOnlyInboundHoppersOnIntactMachine() {
		Template t = find("红石路口（默认直行）");
		assertEquals(32, t.blocks().values().stream().filter(s -> s.isOf(Blocks.HOPPER)).count());
		assertEquals(12, t.filters().size());
		assertEquals("直行", t.filters().get(new BlockPos(11, 5, 0)));
		assertEquals("左转", t.filters().get(new BlockPos(23, 5, 11)));
		assertEquals("右转", t.filters().get(new BlockPos(13, 5, 22)));
		assertEquals("右转", t.filters().get(new BlockPos(2, 5, 13)));
		assertTrue(t.machine() && t.protectedCut());
		assertTrue(t.blocks().values().stream().map(Material::extra).mapToInt(m -> m.getOrDefault(Items.CAKE, 0)).sum() > 0);
		assertEquals(new BlockPos(101, 64, 0), new Port(new BlockPos(100, 64, 0), Direction.NORTH).outgoing());
	}

	private static NbtList coords(int x, int y, int z) {
		NbtList ints = new NbtList();
		for (int n : new int[]{x,y,z}) ints.add(NbtInt.of(n));
		return ints;
	}

	private static byte[] structure(String block, int width) throws IOException {
		NbtCompound root = new NbtCompound();
		root.put("size", coords(width, 1, 1));
		var list = new NbtList();
		var item = new NbtCompound();
		item.putString("Name", block);
		list.add(item);
		root.put("palette", list);
		var entries = new NbtList();
		for (int i : new int[]{0,width-1}) {
			var entry = new NbtCompound();
			entry.put("pos", coords(i, 0, 0));
			entry.putInt("state", 0);
			entries.add(entry);
		}
		root.put("blocks", entries);
		var bytes = new ByteArrayOutputStream();
		NbtIo.writeCompressed(root, bytes);
		return bytes.toByteArray();
	}

	@Test void separatesAndRegroupsOriginalPositions() throws IOException {
		var files = Map.of("test.nbt", structure("minecraft:stone", 9));
		assertEquals(2, Templates.read(files, List.of()).size());
		Template part = Templates.read(files, List.of("merge 0 1", "lock 0", "name 0 测试")).get(0);
		assertEquals(9, part.sizeX());
		assertEquals(2, part.blocks().size());
		assertEquals("测试", part.name());
		assertTrue(part.protectedCut());
		assertThrows(IllegalArgumentException.class, () ->
				Templates.read(files, List.of("merge 0 1", "lock 0", "split 0 x 2")));
	}

	@Test void refusesUnsafeStructuresAndBadEdits() {
		assertThrows(IllegalArgumentException.class, () ->
				Templates.read(Map.of("test.nbt", structure("minecraft:command_block", 9)), List.of()));
		assertThrows(IllegalArgumentException.class, () ->
				Templates.read(Map.of("test.nbt", structure("minecraft:stone", 513)), List.of()));
		assertThrows(IllegalArgumentException.class, () ->
				Templates.read(Map.of("test.nbt", new byte[]{1,2,3}), List.of()));
		assertThrows(IllegalArgumentException.class, () ->
				Templates.read(Map.of("test.nbt", structure("minecraft:stone", 9)), List.of("port 0 north 0 0 0")));
	}
}
