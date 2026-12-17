package zongheng.modid.template;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.template.BlueprintReader.Region;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static zongheng.modid.template.BlueprintReader.*;

public final class Templates {
	private static final String ROOT = "/data/zongheng/templates/";

	private Templates() {}

	public static List<Template> defaults() {
		return Bundled.ALL;
	}

	private static final class Bundled {
		static final List<Template> ALL = read(load(), List.of());

		private static Map<String, byte[]> load() {
			Map<String, byte[]> files = new TreeMap<>();
			new String(resource("index.txt"), StandardCharsets.UTF_8).lines().filter(n -> !n.isBlank())
					.forEach(name -> files.put(name, resource(name)));
			require(files.size() == 31, "内置投影清单不完整");
			return files;
		}

	}

	static byte[] resource(String name) {
		try (var stream = Templates.class.getResourceAsStream(ROOT + name)) {
			if (stream == null) throw new IllegalStateException("缺少内置模板 " + name);
			return stream.readAllBytes();
		} catch (IOException e) {
			throw new IllegalStateException("读取模板失败 " + name, e);
		}
	}

	public static List<Template> read(Map<String, byte[]> files, List<String> edits) {
		require(files != null && !files.isEmpty() && files.size() <= 64, "每套预设应有 1 至 64 个文件");
		require(edits != null && edits.size() <= 256, "每套最多 256 条校正记录");
		var reader = new BlueprintReader();
		List<Analysis> parts = new ArrayList<>();
		new TreeMap<>(files).forEach((name, bytes) -> {
			for (var region : reader.read(name, bytes)) separate(region, parts);
		});
		int work = 0;
		for (var command : edits) {
			try {
				require(command.length() <= 256, "校正参数太长");
				String[] words = command.trim().split("\\s+");
				int i = Integer.parseInt(words[1]);
				var part = parts.get(i);
				switch (words[0]) {
					case "name" -> {
						part.name = String.join(" ", Arrays.copyOfRange(words, 2, words.length));
						require(!part.name.isBlank() && part.name.length() <= 128 &&
								part.name.chars().noneMatch(Character::isISOControl), "模板名称无效");
					}
					case "kind" -> {
						part.kind = Kind.valueOf(words[2].toUpperCase(Locale.ROOT));
						if (words.length > 3) part.width = Integer.parseInt(words[3]);
						require(Set.of(-1, 0, 5, 7).contains(part.width), "请指定铁路 0 或冰道 5、7");
					}
					case "port", "remove" -> {
						var d = Direction.byName(words[2].toLowerCase(Locale.ROOT));
						require(d != null && d.getAxis().isHorizontal(), "请指定东南西北接口");
						part.ports.removeIf(p -> p.outward() == d);
						if (words[0].equals("port")) part.ports.add(new Port(pos(words, 3), d));
					}
					case "lock" -> {
						if (words.length > 2) {
							var area = zone(words, part);
							part.locks.add(area);
						} else part.locked = true;
					}
					case "stop" -> {
						var p = pos(words, 2);
						require(part.kind == Kind.STATION && inside(p, part.region.size()), "请在车站内选择停靠点");
						part.manualStops.add(p);
					}
					case "lift" -> {
						require(part.width > 0 && (part.kind == Kind.SLOPE || part.kind == Kind.SLOPE_TUNNEL), "请选择冰道升降段");
						part.lift = true;
					}
					case "exclude" -> {
						require((work += part.blocks.size()) <= MAX_VOLUME, "校正工作量过大");
						var area = zone(words, part);
						require(!part.locked && part.locks.stream().noneMatch(z -> overlaps(area,z)), "区域与禁切区相交");
						var data = new LinkedHashMap<>(part.blocks);
						data.entrySet().removeIf(e -> {
							if (!area.contains(e.getKey())) return false;
							require(!Material.machine(e.getValue()) && !(e.getValue().getBlock() instanceof net.minecraft.block.AbstractRailBlock),
									"不可将机器或铁轨排除为环境");
							return true;
						});
						var r = part.region;
						require(!data.isEmpty() && data.size() < part.blocks.size(), "未选中可剔除的环境方块");
						var rest = new Analysis(new Region(r.source(), part.name, r.origin(), r.size(), data,
								r.skipped() + part.blocks.size() - data.size(), r.hadWater()));
						rest.locks.addAll(part.locks);
						parts.set(i, rest);
					}
					case "repeat" -> {
						part.repeat = Integer.parseInt(words[2]);
						require(!part.machine && part.repeat > 0 && part.repeat <= Math.max(part.region.size().getX(),
								part.region.size().getZ()), "无法指定此重复单元");
					}
					case "split" -> {
						require((work += part.blocks.size()) <= MAX_VOLUME, "拆分合并工作量过大");
						require(!part.machine && !part.locked && parts.size() < MAX_PARTS, "受保护或区域过多，无法拆分");
						var axis = Direction.Axis.valueOf(words[2].toUpperCase(Locale.ROOT));
						int cut = Integer.parseInt(words[3]);
						require(part.locks.stream().noneMatch(z -> z.cut(axis,cut)), "切面穿过禁切区");
						List<Region> fragments = partition(part.region, axis, cut);
						Analysis left = new Analysis(fragments.get(0)), right = new Analysis(fragments.get(1));
						for (Template.Zone zone : part.locks) {
							transfer(part, zone, zone.min().getComponentAlongAxis(axis) < cut ? left : right);
						}
						parts.set(i, left);
						parts.add(i + 1, right);
					}
					case "merge" -> {
						int j = Integer.parseInt(words[2]);
						var other = parts.get(j);
						require((work += part.blocks.size() + other.blocks.size()) <= MAX_VOLUME, "拆分合并工作量过大");
						require(i != j && part.region.source().equals(other.region.source()), "只能合并同一文件中不同区域");
						Map<BlockPos, BlockState> merged = new LinkedHashMap<>(part.blocks);
						BlockPos delta = other.region.origin().subtract(part.region.origin());
						other.blocks.forEach((p, s) -> {
							BlockState previous = merged.putIfAbsent(p.add(delta), s);
							require(previous == null || previous == s, "合并区域方块冲突");
						});
						var joint = crop(part.region, part.name, merged);
						Analysis result = new Analysis(new Region(joint.source(), joint.name(), joint.origin(), joint.size(), joint.blocks(),
								part.region.skipped()+other.region.skipped(), part.region.hadWater() || other.region.hadWater()));
						result.locked = part.locked || other.locked;
						for (var zone : part.locks) transfer(part, zone, result);
						for (var zone : other.locks) transfer(other, zone, result);
						parts.set(i, result);
						parts.remove(j);
					}
					default -> throw new IllegalArgumentException("不支持的校正操作");
				}
			} catch (RuntimeException e) {
				throw new IllegalArgumentException("校正失败「" + command + "」" + e.getMessage(), e);
			}
		}
		Set<String> names = new HashSet<>();
		for (var part : parts) {
			String base = part.name;
			for (int n = 2; !names.add(part.name); n++) {
				part.name = base.substring(0, Math.min(base.length(), 122)) + " #" + n;
			}
			if (!part.name.equals(base)) part.notes.add("同名样板已区分为 " + part.name);
		}
		return parts.stream().map(Analysis::build).toList();
	}

	private static BlockPos pos(String[] words, int offset) {
		return new BlockPos(Integer.parseInt(words[offset]), Integer.parseInt(words[offset + 1]),
				Integer.parseInt(words[offset + 2]));
	}

	private static Template.Zone zone(String[] words, Analysis part) {
		var area = new Template.Zone(pos(words, 2), pos(words, 5));
		require(inside(area.min(), part.region.size()) && inside(area.max(), part.region.size()), "范围超出模板");
		return area;
	}

	private static boolean overlaps(Template.Zone a, Template.Zone b) {
		for (var axis : Direction.Axis.values()) {
			if (a.min().getComponentAlongAxis(axis) > b.max().getComponentAlongAxis(axis) ||
					b.min().getComponentAlongAxis(axis) > a.max().getComponentAlongAxis(axis)) return false;
		}
		return true;
	}

	private static void transfer(Analysis old, Template.Zone zone, Analysis next) {
		BlockPos delta = old.region.origin().subtract(next.region.origin());
		var moved = new Template.Zone(zone.min().add(delta), zone.max().add(delta));
		require(inside(moved.min(), next.region.size()) && inside(moved.max(), next.region.size()), "拆合会裁除禁切区边缘");
		next.locks.add(moved);
	}

	// Traverse actual occupied cells. Corner contact keeps hanging details
	// together. A single empty cell between a pair of rails is intentional.
	private static void separate(Region region, List<Analysis> parts) {
		int sx = region.size().getX(), sy = region.size().getY(), sz = region.size().getZ();
		int layer = sx * sz;
		var remaining = new BitSet(layer * sy);
		region.blocks().keySet().forEach(p -> remaining.set(p.getY() * layer + p.getZ() * sx + p.getX()));
		int[] queue = new int[region.blocks().size()];
		int count = 0;
		for (int start = remaining.nextSetBit(0); start >= 0; start = remaining.nextSetBit(start + 1)) {
			require(parts.size() < MAX_PARTS, "模板区域超过 " + MAX_PARTS);
			remaining.clear(start);
			int tail = 1;
			queue[0] = start;
			for (int head = 0; head < tail; head++) {
				int value = queue[head];
				int x = value % sx, y = value / layer, z = (value / sx) % sz;
				for (int dy = -1; dy <= 1; dy++) {
					if (y + dy < 0 || y + dy >= sy) continue;
					for (int dz = -2; dz <= 2; dz++) {
						if (z + dz < 0 || z + dz >= sz || Math.abs(dz) == 2 && dy != 0) continue;
						int distance = Math.abs(dz) == 2 ? 0 : (dy == 0 && dz == 0 ? 2 : 1);
						for (int dx = -distance; dx <= distance; dx++) {
							if (x + dx < 0 || x + dx >= sx) continue;
							int neighbor = value + dy * layer + dz * sx + dx;
							if (!remaining.get(neighbor)) continue;
							remaining.clear(neighbor);
							queue[tail++] = neighbor;
						}
					}
				}
			}
			if (tail == queue.length) {
				parts.add(new Analysis(region));
				return;
			}
			var group = new LinkedHashMap<BlockPos, BlockState>();
			for (int i = 0; i < tail; i++) {
				int k = queue[i];
				BlockPos p = new BlockPos(k % sx, k / layer, (k / sx) % sz);
				group.put(p, region.blocks().get(p));
			}
			parts.add(new Analysis(crop(region, region.name() + " #" + (++count), group)));
		}
	}

	private static List<Region> partition(Region input, Direction.Axis axis, int at) {
		Map<BlockPos, BlockState> a = new LinkedHashMap<>(), b = new LinkedHashMap<>();
		input.blocks().forEach((p, s) -> (p.getComponentAlongAxis(axis) < at ? a : b).put(p, s));
		require(!a.isEmpty() && !b.isEmpty(), "切面两边都需包含方块");
		return List.of(crop(input, input.name() + " A", a), crop(input, input.name() + " B", b));
	}

	private static Region crop(Region r, String name, Map<BlockPos, BlockState> blocks) {
		int x = Integer.MAX_VALUE, y = x, z = x, xx = Integer.MIN_VALUE, yy = xx, zz = xx;
		for (var p : blocks.keySet()) {
			x = Math.min(x, p.getX());
			y = Math.min(y, p.getY());
			z = Math.min(z, p.getZ());
			xx = Math.max(xx, p.getX());
			yy = Math.max(yy, p.getY());
			zz = Math.max(zz, p.getZ());
		}
		BlockPos size = new BlockPos(xx - x + 1, yy - y + 1, zz - z + 1);
		require(valid(size), "合并后选区过大");
		BlockPos origin = new BlockPos(x, y, z);
		Map<BlockPos, BlockState> moved = new LinkedHashMap<>();
		blocks.forEach((p, s) -> moved.put(p.subtract(origin), s));
		return new Region(r.source(), name, r.origin().add(origin), size, moved, r.skipped(), r.hadWater());
	}
}
