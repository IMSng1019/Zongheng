package zongheng.modid.template;

import net.minecraft.block.BlockState;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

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
		boolean protectedCut, int repeat, List<String> notes, List<Zone> locks,
		List<BlockPos> stops, String problem, boolean iceLift, Identity identity, int grade, String sourceHash) {
	public record Identity(String name, BlockRotation rotation, BlockPos offset) {
		static final Identity UNKNOWN = new Identity("", BlockRotation.NONE, BlockPos.ORIGIN);
	}

	public Template(String name, Kind kind, int width, int sizeX, int sizeY, int sizeZ,
			Map<BlockPos, BlockState> blocks, List<Port> ports, boolean machine,
			boolean protectedCut, int repeat, List<String> notes, List<Zone> locks,
			List<BlockPos> stops, String problem, boolean iceLift) {
		this(name, kind, width, sizeX, sizeY, sizeZ, blocks, ports, machine, protectedCut, repeat, notes,
				locks, stops, problem, iceLift, Fingerprints.match(blocks), 0, "");
	}

	public boolean quarterSlope() {
		return identity.name().equals("k=0.25斜坡");
	}

	public boolean bundledIceStation() {
		return identity.name().equals("冰道车站");
	}

	public BlockRotation originalRotation() {
		return identity.rotation();
	}

	public BlockPos fromOriginal(BlockPos pos) {
		return pos.rotate(identity.rotation()).add(identity.offset());
	}

	public record Zone(BlockPos min, BlockPos max) {
		public Zone {
			BlockPos a = min, b = max;
			min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
			max = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
		}

		public boolean contains(BlockPos p) {
			return p.getX() >= min.getX() && p.getX() <= max.getX() && p.getY() >= min.getY() && p.getY() <= max.getY() &&
					p.getZ() >= min.getZ() && p.getZ() <= max.getZ();
		}

		boolean cut(Direction.Axis axis, int boundary) {
			return min.getComponentAlongAxis(axis) < boundary && max.getComponentAlongAxis(axis) >= boundary;
		}
	}

	public Template(String name, Kind kind, int width, int sizeX, int sizeY, int sizeZ,
			Map<BlockPos, BlockState> blocks, List<Port> ports, boolean machine,
			boolean protectedCut, int repeat, List<String> notes) {
		this(name, kind, width, sizeX, sizeY, sizeZ, blocks, ports, machine, protectedCut, repeat, notes,
				List.of(), List.of(), "", false);
	}

	public Template {
		blocks = Collections.unmodifiableMap(new LinkedHashMap<>(blocks));
		ports = List.copyOf(ports);
		notes = List.copyOf(notes);
		locks = List.copyOf(locks);
		stops = List.copyOf(stops);
	}

	/** Inclusive interval in local selection coordinates, in either orientation. */
	public boolean permits(Direction.Axis axis, int from, int to) {
		int low = Math.min(from, to), high = Math.max(from, to);
		int length = axis.choose(sizeX, sizeY, sizeZ);
		if (low < 0 || high >= length) return false;
		if (low == 0 && high == length - 1) return true;
		if (machine || protectedCut || iceLift) return false;
		return locks.stream().noneMatch(zone -> zone.cut(axis, low) || zone.cut(axis, high + 1));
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
