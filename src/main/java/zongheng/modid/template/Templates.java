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

		private static byte[] resource(String name) {
			try (var stream = Templates.class.getResourceAsStream(ROOT + name)) {
				if (stream == null) throw new IllegalStateException("缺少内置模板 " + name);
				return stream.readAllBytes();
			} catch (IOException e) {
				throw new IllegalStateException("读取模板失败 " + name, e);
			}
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
							var a = pos(words, 2);
							var b = pos(words, 5);
							require(inside(a, part.region.size()) && inside(b, part.region.size()), "保护区超出模板");
							part.notes.add("禁切 " + a.toShortString() + " 至 " + b.toShortString() + "，整段保留");
						}
						part.locked = true;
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
						List<Region> fragments = partition(part.region, axis, cut);
						parts.set(i, new Analysis(fragments.get(0)));
						parts.add(i + 1, new Analysis(fragments.get(1)));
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
						Analysis result = new Analysis(crop(part.region, part.name, merged));
						result.locked = part.locked || other.locked;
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
		for (var part : parts) require(names.add(part.name), "模板重名，请校正 " + part.name);
		return parts.stream().map(Analysis::build).toList();
	}

	private static BlockPos pos(String[] words, int offset) {
		return new BlockPos(Integer.parseInt(words[offset]), Integer.parseInt(words[offset + 1]),
				Integer.parseInt(words[offset + 2]));
	}

	// A one-cell gap may be a pair of rails or a machine channel. Split only
	// across wider empty planes. Keep every component for explicit regrouping.
	private static void separate(Region region, List<Analysis> parts) {
		ArrayDeque<Region> queue = new ArrayDeque<>();
		queue.add(region);
		while (!queue.isEmpty()) {
			require(queue.size() + parts.size() <= MAX_PARTS, "模板区域超过 " + MAX_PARTS);
			Region sample = queue.removeFirst();
			boolean separated = false;
			for (Direction.Axis axis : Direction.Axis.values()) {
				BitSet occupied = new BitSet();
				sample.blocks().keySet().forEach(p -> occupied.set(p.getComponentAlongAxis(axis)));
				int best = -1;
				int middle = occupied.length() / 2;
				for (int a = occupied.nextSetBit(0); a >= 0; ) {
					int b = occupied.nextSetBit(a + 1);
					if (b - a >= 3 && (best < 0 || Math.abs(b - middle) < Math.abs(best - middle))) best = b;
					a = b;
				}
				if (best < 0) continue;
				queue.addAll(partition(sample, axis, best));
				separated = true;
				break;
			}
			if (!separated) parts.add(new Analysis(sample));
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
		return new Region(r.source(), name, r.origin().add(origin), size, moved, r.skipped());
	}
}
