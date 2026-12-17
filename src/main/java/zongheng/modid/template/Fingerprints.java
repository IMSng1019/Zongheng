package zongheng.modid.template;

import net.minecraft.block.BlockState;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.plan.StateRotation;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Match occupied cells exactly; no dependence on compressed bytes, palette order or air margins. */
final class Fingerprints {
	private record Shape(String name, BlockRotation turn, BlockPos min, Map<BlockPos,BlockState> cells) {}
	private static final Map<Integer,List<Shape>> CATALOGUE = load();

	private Fingerprints() {}

	private static Map<Integer,List<Shape>> load() {
		var catalogue = new HashMap<Integer,List<Shape>>();
		for (String file : new String(Templates.resource("index.txt"), StandardCharsets.UTF_8).lines().toList()) {
			if (file.isBlank()) continue;
			var raw = new BlueprintReader(true).read(file, Templates.resource(file)).get(0);
			var cleaned = new LinkedHashMap<>(raw.blocks());
			BlueprintReader.stripEnvironment(raw.name(), cleaned);
			for (BlockRotation turn : BlockRotation.values()) {
				index(catalogue, raw.name(), turn, raw.blocks());
				if (raw.blocks().size() != cleaned.size()) index(catalogue, raw.name(), turn, cleaned);
			}
		}
		return catalogue;
	}

	private static void index(Map<Integer,List<Shape>> index, String name, BlockRotation turn, Map<BlockPos,BlockState> blocks) {
		var cells = new HashMap<BlockPos,BlockState>();
		blocks.forEach((pos,state) -> cells.put(pos.rotate(turn), StateRotation.rotate(state, turn)));
		index.computeIfAbsent(cells.size(), k -> new ArrayList<>()).add(new Shape(name, turn, minimum(cells), cells));
	}

	private static BlockPos minimum(Map<BlockPos,BlockState> cells) {
		int x = Integer.MAX_VALUE, y = x, z = x;
		for (BlockPos p : cells.keySet()) {
			x = Math.min(x, p.getX());
			y = Math.min(y, p.getY());
			z = Math.min(z, p.getZ());
		}
		return new BlockPos(x, y, z);
	}

	static Template.Identity match(Map<BlockPos,BlockState> cells) {
		var candidates = CATALOGUE.get(cells.size());
		if (candidates == null) return Template.Identity.UNKNOWN;
		BlockPos min = minimum(cells);
		outer: for (Shape shape : candidates) {
			var offset = min.subtract(shape.min());
			for (var sample : shape.cells().entrySet())
				if (cells.get(sample.getKey().add(offset)) != sample.getValue()) continue outer;
			return new Template.Identity(shape.name(), shape.turn(), offset);
		}
		return Template.Identity.UNKNOWN;
	}
}
