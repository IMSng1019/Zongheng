package zongheng.modid.template;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable, origin-relative selection. Width is 0 for rail, 5/7 for ice,
 * and -1 for an ice station without pavement. Empty cells are never placed.
 */
public record Template(String name, Kind kind, int width, int sizeX, int sizeY, int sizeZ,
		Map<BlockPos, BlockState> blocks, List<Port> ports, boolean machine,
		boolean protectedCut, int repeat, List<String> notes) {
	public Template {
		blocks = Collections.unmodifiableMap(new LinkedHashMap<>(blocks));
		ports = List.copyOf(ports);
		notes = List.copyOf(notes);
	}

	public Map<BlockPos, String> filters() {
		return kind == Kind.JUNCTION && width == 0 ? Junction.filters(this) : Map.of();
	}

	public int rise() {
		return ports.size() == 2 ? Math.abs(ports.get(0).center().getY() - ports.get(1).center().getY()) : 0;
	}

	public int run() {
		if (ports.size() != 2) return 0;
		BlockPos delta = ports.get(1).center().subtract(ports.get(0).center());
		return Math.abs(delta.getX()) + Math.abs(delta.getZ());
	}
}
