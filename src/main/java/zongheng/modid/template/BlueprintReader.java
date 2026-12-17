package zongheng.modid.template;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.*;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** No block entity, entity, scheduled tick or item NBT ever leaves the reader. */
final class BlueprintReader {
	static final int MAX_SIDE = 512;
	static final int MAX_VOLUME = 2_000_000;
	static final int MAX_BLOCKS = 150_000;
	static final int MAX_PARTS = 128;
	private static final int MAX_EXPANDED = 16 * 1024 * 1024;
	private static final Set<Block> AQUATIC = Set.of(Blocks.WATER, Blocks.KELP, Blocks.KELP_PLANT,
			Blocks.SEAGRASS, Blocks.TALL_SEAGRASS, Blocks.SHORT_GRASS);
	private static final Set<Block> BANK = Set.of(Blocks.DIRT, Blocks.STONE, Blocks.GRASS_BLOCK,
			Blocks.CLAY, Blocks.GRAVEL, Blocks.SAND, Blocks.COAL_ORE);

	private int remainingBytes = MAX_EXPANDED;
	private int remainingVolume = MAX_VOLUME;
	private int remainingBlocks = MAX_BLOCKS;
	private int remainingParts = MAX_PARTS;
	private boolean knownBank;
	private boolean knownBridge;

	record Region(String source, String name, BlockPos origin, BlockPos size, Map<BlockPos, BlockState> blocks,
			int skipped, boolean hadWater) {}

	// Environmental masks are safe only for the exact supplied selections.
	// A renamed copy still matches, but a different shore with a stone deck does not.
	private static final class Originals {
		static final byte[] APPROACH = Templates.resource("入海 斜坡 接桥.litematic");
		static final byte[] STATION = Templates.resource("铁路车站（含完整红石结构）.litematic");
		static final byte[] BRIDGE = Templates.resource("直线 桥2.litematic");
	}

	List<Region> read(String file, byte[] bytes) {
		try {
			require(file.length() <= 128 && !file.isBlank() &&
					!file.matches(".*[/\\\\:]+.*") && file.chars().noneMatch(Character::isISOControl), "非法文件名");
			int dot = file.lastIndexOf('.');
			require(dot > 0, "文件扩展名错误");
			String name = file.substring(0, dot);
			String ext = file.substring(dot).toLowerCase(Locale.ROOT);
			require(bytes != null && bytes.length >= 3 && bytes.length <= 4 * 1024 * 1024, "单个文件应在 4 MiB 以内");
			knownBank = Arrays.equals(bytes, Originals.APPROACH) || Arrays.equals(bytes, Originals.STATION);
			knownBridge = Arrays.equals(bytes, Originals.BRIDGE);
			boolean gzip = bytes[0] == (byte) 0x1f && bytes[1] == (byte) 0x8b;
			byte[] data;
			try (var stream = new ByteArrayInputStream(bytes);
					InputStream input = gzip ? new GZIPInputStream(stream) : stream) {
				data = input.readNBytes(remainingBytes + 1);
			}
			remainingBytes -= data.length;
			require(remainingBytes >= 0, "整套解压后超过 16 MiB");
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
			NbtCompound root = NbtIo.readCompound(in, new NbtSizeTracker(48 * 1024 * 1024, 64));
			require(in.available() == 0, "NBT 末尾包含多余数据");
			return switch (ext) {
				case ".litematic" -> litematic(file, name, root);
				case ".nbt" -> List.of(structure(file, name, root));
				default -> throw new IllegalArgumentException("需使用 .litematic 或 .nbt 文件");
			};
		} catch (IOException | RuntimeException bad) {
			String reason = bad instanceof IllegalArgumentException ? bad.getMessage() : "NBT 数据损坏或超过限制";
			throw new IllegalArgumentException(file + " · " + reason, bad);
		}
	}

	private List<Region> litematic(String file, String name, NbtCompound root) {
		int version = root.getInt("Version");
		require(version >= 4 && version <= 7, "不支持的投影格式版本 " + version);
		NbtCompound regions = root.getCompound("Regions");
		require(!regions.isEmpty() && regions.getSize() <= remainingParts, "缺少区域或区域数量过多");
		List<Region> result = new ArrayList<>();
		for (String key : new TreeSet<>(regions.getKeys())) {
			NbtCompound area = regions.getCompound(key);
			BlockPos relative = xyz(area.getCompound("Position"));
			BlockPos extent = xyz(area.getCompound("Size"));
			BlockPos size = new BlockPos(Math.abs(extent.getX()), Math.abs(extent.getY()), Math.abs(extent.getZ()));
			int volume = reserve(size);
			// Signed sizes are inclusive. Packed cells already start at the minimum corner.
			BlockPos origin = relative.add(Math.min(0, extent.getX() + 1), Math.min(0, extent.getY() + 1),
					Math.min(0, extent.getZ() + 1));
			checkOffset(origin);
			List<BlockState> palette = palette(area.getList("BlockStatePalette", NbtElement.COMPOUND_TYPE));
			long[] words = area.getLongArray("BlockStates");
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
			require(words.length == (volume * bits + 63) / 64, "方块位流长度与区域尺寸不匹配");
			Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
			for (int i = 0; i < volume; i++) {
				int offset = bits * i;
				int word = offset >>> 6;
				int shift = offset & 63;
				long value = words[word] >>> shift;
				if (shift + bits > 64) value |= words[word + 1] << (64 - shift);
				int state = (int) (value & ((1L << bits) - 1));
				require(state < palette.size(), "方块调色板索引越界");
				if (palette.get(state).isAir()) continue;
				int x = i % size.getX();
				int z = i / size.getX() % size.getZ();
				int y = i / size.getX() / size.getZ();
				put(blocks, new BlockPos(x, y, z), palette.get(state));
			}
			for (var entry : area.getList("TileEntities", NbtElement.COMPOUND_TYPE)) inspect((NbtCompound) entry);
			String partName = regions.getSize() > 1 ? name + " #" + (result.size() + 1) : name;
			result.add(finish(file, partName, origin, size, blocks));
		}
		return result;
	}

	private Region structure(String file, String name, NbtCompound root) {
		BlockPos size = tuple(root.getList("size", NbtElement.INT_TYPE));
		int volume = reserve(size);
		NbtList variants = root.getList("palettes", NbtElement.LIST_TYPE);
		require(variants.size() <= 1, "多套随机调色板无法固定计价，请另存单一版本");
		List<BlockState> palette = palette(variants.isEmpty() ?
				root.getList("palette", NbtElement.COMPOUND_TYPE) : variants.getList(0));
		NbtList entries = root.getList("blocks", NbtElement.COMPOUND_TYPE);
		require(entries.size() <= volume, "结构方块数超过选区体积");
		BitSet seen = new BitSet(volume);
		Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
		for (var entry : entries) {
			NbtCompound tag = (NbtCompound) entry;
			require(tag.contains("state", NbtElement.INT_TYPE), "缺少方块状态索引");
			int index = tag.getInt("state");
			require(index >= 0 && index < palette.size(), "结构调色板索引越界");
			BlockPos p = tuple(tag.getList("pos", NbtElement.INT_TYPE));
			require(inside(p, size), "结构位置越界");
			int offset = (p.getY() * size.getZ() + p.getZ()) * size.getX() + p.getX();
			require(!seen.get(offset), "结构位置重复");
			seen.set(offset);
			inspect(tag.getCompound("nbt"));
			if (!palette.get(index).isAir()) put(blocks, p, palette.get(index));
		}
		return finish(file, name, BlockPos.ORIGIN, size, blocks);
	}

	private static void inspect(NbtCompound tag) {
		require(!tag.contains("Command") && !tag.contains("LootTable") && !tag.contains("Book") &&
				!tag.contains("RecordItem") && (!tag.contains("Items") ||
				tag.get("Items") instanceof NbtList items && items.isEmpty()), "不允许携带物品、书籍、战利品表或命令");
	}

	private Region finish(String file, String name, BlockPos origin, BlockPos size, Map<BlockPos, BlockState> blocks) {
		int before = blocks.size();
		boolean wet = blocks.values().stream().anyMatch(s -> s.isOf(Blocks.WATER));
		blocks.values().removeIf(s -> AQUATIC.contains(s.getBlock()) ||
				knownBank && BANK.contains(s.getBlock()) || knownBridge && s.isOf(Blocks.GRASS_BLOCK));
		require(!blocks.isEmpty(), "未找到可施工方块");
		return new Region(file, name, origin, size, blocks, before - blocks.size(), wet);
	}

	private void put(Map<BlockPos, BlockState> blocks, BlockPos p, BlockState state) {
		require(--remainingBlocks >= 0, "整套超过 " + MAX_BLOCKS + " 个非空气方块");
		blocks.put(p, state);
	}

	private int reserve(BlockPos size) {
		require(--remainingParts >= 0, "区域过多");
		require(valid(size), "选区边长应为 1 至 " + MAX_SIDE + "，体积不超过 " + MAX_VOLUME);
		int volume = size.getX() * size.getY() * size.getZ();
		remainingVolume -= volume;
		require(remainingVolume >= 0, "整套选区体积超过 " + MAX_VOLUME);
		return volume;
	}

	static boolean valid(BlockPos size) {
		return size.getX() > 0 && size.getX() <= MAX_SIDE && size.getY() > 0 && size.getY() <= MAX_SIDE &&
				size.getZ() > 0 && size.getZ() <= MAX_SIDE && size.getX() * size.getY() * size.getZ() <= MAX_VOLUME;
	}

	static boolean inside(BlockPos p, BlockPos size) {
		return p.getX() >= 0 && p.getX() < size.getX() && p.getY() >= 0 && p.getY() < size.getY() &&
				p.getZ() >= 0 && p.getZ() < size.getZ();
	}

	private static void checkOffset(BlockPos p) {
		require(Math.abs((long) p.getX()) <= 1_000_000 && Math.abs((long) p.getY()) <= 1_000_000 &&
				Math.abs((long) p.getZ()) <= 1_000_000, "子区域偏移过大");
	}

	private static BlockPos xyz(NbtCompound value) {
		require(value.contains("x", NbtElement.INT_TYPE) && value.contains("y", NbtElement.INT_TYPE) &&
				value.contains("z", NbtElement.INT_TYPE), "缺少 XYZ 位置或尺寸");
		return new BlockPos(value.getInt("x"), value.getInt("y"), value.getInt("z"));
	}

	private static BlockPos tuple(NbtList list) {
		require(list.size() == 3, "坐标需要三个整数");
		return new BlockPos(list.getInt(0), list.getInt(1), list.getInt(2));
	}

	private static List<BlockState> palette(NbtList list) {
		require(!list.isEmpty() && list.size() <= 4096, "方块调色板为空或过大");
		List<BlockState> result = new ArrayList<>();
		for (var entry : list) {
			require(entry instanceof NbtCompound, "调色板格式错误");
			NbtCompound tag = (NbtCompound) entry;
			Identifier id = Identifier.tryParse(tag.getString("Name"));
			require(id != null && Registries.BLOCK.containsId(id), "无法识别方块 " + id);
			Block block = Registries.BLOCK.get(id);
			BlockState state = block.getDefaultState();
			require(!tag.contains("Properties") || tag.contains("Properties", NbtElement.COMPOUND_TYPE), "方块属性格式错误");
			NbtCompound properties = tag.getCompound("Properties");
			for (String key : properties.getKeys()) {
				Property<?> property = block.getStateManager().getProperty(key);
				require(property != null && properties.contains(key, NbtElement.STRING_TYPE), id + " 不支持属性 " + key);
				state = apply(state, property, properties.getString(key));
			}
			if (!state.isAir() && !AQUATIC.contains(block)) Material.validate(state);
			result.add(state);
		}
		return result;
	}

	private static <T extends Comparable<T>> BlockState apply(BlockState state, Property<T> property, String value) {
		return state.with(property, property.parse(value).orElseThrow(() ->
				new IllegalArgumentException("无效方块属性 " + property.getName() + "=" + value)));
	}

	static void require(boolean condition, String message) {
		if (!condition) throw new IllegalArgumentException(message);
	}
}
