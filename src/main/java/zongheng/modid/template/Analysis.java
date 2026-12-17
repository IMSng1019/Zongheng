package zongheng.modid.template;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

/** Recognizes physical exits independently of the file's name or selection margins. */
final class Analysis {
	static final List<Direction> SIDES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	final BlueprintReader.Region region;
	final Map<BlockPos, BlockState> blocks;
	final List<Port> ports = new ArrayList<>();
	final List<String> notes = new ArrayList<>();
	final List<Template.Zone> locks = new ArrayList<>();
	final List<BlockPos> manualStops = new ArrayList<>();
	final Set<Direction> ambiguous = EnumSet.noneOf(Direction.class);
	final Set<Direction> corrected = EnumSet.noneOf(Direction.class);
	boolean customKind, customPeriod;
	final Template.Identity identity;
	int grade;
	final boolean machine;
	Kind kind;
	String name;
	int width;
	int repeat;
	boolean locked;
	boolean lift;

	Analysis(BlueprintReader.Region region) {
		this.region = region;
		name = region.name();
		blocks = region.blocks();
		identity = Fingerprints.match(blocks);
		machine = blocks.values().stream().anyMatch(Material::machine);
		if (blocks.values().stream().anyMatch(Analysis::rail)) findRailPorts();
		else if (blocks.values().stream().anyMatch(Analysis::ice)) findIcePorts();
		else if (identity.name().equals("冰道车站") || name.contains("冰") && name.contains("站")) width = -1;
		kind = classify();
		repeat = period();
		if (region.skipped() != 0) notes.add("已排除环境方块 " + region.skipped() + " 格");
	}

	Template build() {
		return build("");
	}

	Template build(String sourceHash) {
		Material.validatePairs(blocks);
		for (var port : ports) BlueprintReader.require(valid(port), name + " · 无效接口 " + port.center().toShortString());
		if (ports.isEmpty() && kind == Kind.CORNER) notes.add("缺少轨道，须沿轨基补轨并试车");
		else if (width == -1) notes.add("缺少冰面，须补齐冰道并试航");
		else if (ports.size() < 2) notes.add("未识别完整接口，请合并或校正");
		if (machine) notes.add("整机保护，禁止裁切或镜像");
		if (width > 0 && blocks.keySet().stream().anyMatch(p -> ice(blocks.get(p.down())))) {
			notes.add("冰面上存在护栏或分隔，须复查净空");
		}
		var size = region.size();
		var check = new Passage(this);
		String problem = check.inspect();
		if (!problem.isEmpty()) notes.add(problem);
		boolean verified = lift && problem.isEmpty() && width > 0 && (kind == Kind.SLOPE || kind == Kind.SLOPE_TUNNEL);
		if (verified) notes.add("作者已确认试航，升降段整件保留");
		return new Template(name, kind, width, size.getX(), size.getY(), size.getZ(), blocks,
				ports, machine, locked || machine || verified, repeat, notes, locks, check.stops, problem, verified,
				identity, grade, sourceHash);
	}

	boolean valid(Port port) {
		if (!BlueprintReader.inside(port.center(), region.size())) return false;
		if (width == 0) return aligns(blocks.get(port.incoming()), port.outward()) &&
				aligns(blocks.get(port.outgoing()), port.outward());
		if (width < 0) return false;
		Direction right = port.outward().rotateYClockwise();
		for (int i = -width / 2; i <= width / 2; i++) {
			BlockPos p = port.center().offset(right, i);
			if (!ice(blocks.get(p)) || i != 0 && blocks.containsKey(p.up())) return false;
		}
		return true;
	}

	static boolean rail(BlockState s) {
		return s != null && s.getBlock() instanceof AbstractRailBlock;
	}

	static boolean aligns(BlockState s, Direction d) {
		if (!rail(s)) return false;
		RailShape shape = s.get(((AbstractRailBlock) s.getBlock()).getShapeProperty());
		return switch (shape) {
			case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> d.getAxis() == Direction.Axis.Z;
			case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> d.getAxis() == Direction.Axis.X;
			default -> false;
		};
	}

	static boolean ice(BlockState s) {
		return s != null && (s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE));
	}

	private void findRailPorts() {
		for (Direction d : SIDES) {
			Port best = null;
			for (var entry : blocks.entrySet()) {
				BlockPos p = entry.getKey();
				if (!aligns(entry.getValue(), d)) continue;
				Port candidate = new Port(p.offset(d.rotateYClockwise()), d);
				if (!valid(candidate) || continues(p, d) || continues(candidate.outgoing(), d)) continue;
				if (best == null || score(candidate) > score(best)) {
					ambiguous.remove(d);
					best = candidate;
				} else if (score(candidate) == score(best)) ambiguous.add(d);
			}
			if (best != null) ports.add(best);
		}
	}

	private boolean continues(BlockPos p, Direction d) {
		p = p.offset(d);
		return rail(blocks.get(p)) || rail(blocks.get(p.down())) || rail(blocks.get(p.up()));
	}

	private static int score(Port port) {
		return port.center().getX() * port.outward().getOffsetX() + port.center().getZ() * port.outward().getOffsetZ();
	}

	private void findIcePorts() {
		List<Port> best = List.of();
		int selected = -1;
		for (int w : new int[]{7, 5}) {
			width = w;
			List<Port> candidates = new ArrayList<>();
			for (Direction d : SIDES) {
				Direction across = d.rotateYClockwise();
				Port edge = null;
				for (var entry : blocks.entrySet()) {
					BlockPos p = entry.getKey();
					if (!ice(entry.getValue()) || ice(blocks.get(p.offset(d))) || blocks.containsKey(p.offset(d).up()) ||
							ice(blocks.get(p.offset(across, w / 2 + 1))) ||
							ice(blocks.get(p.offset(across, -w / 2 - 1)))) continue;
					Port port = new Port(p, d);
					if (valid(port) && (edge == null || score(port) > score(edge))) edge = port;
				}
				if (edge != null) candidates.add(edge);
			}
			if (candidates.size() > best.size()) {
				best = candidates;
				selected = w;
			}
		}
		width = selected;
		ports.addAll(best);
	}

	private Kind classify() {
		String name = identity.name().isEmpty() ? this.name : identity.name();
		if (ports.isEmpty() && name.contains("直角弯")) return Kind.CORNER;
		if (ports.size() == 4) return Kind.JUNCTION;
		if (ports.size() == 3) return Kind.TEE;
		if (name.contains("车站") || name.contains("station") ||
				blocks.values().stream().anyMatch(s -> s.isOf(Blocks.LECTERN))) return Kind.STATION;
		if (ports.size() != 2) return Kind.UNKNOWN;
		Port a = ports.get(0), b = ports.get(1);
		boolean slope = a.center().getY() != b.center().getY();
		int min = Math.min(a.center().getY(), b.center().getY());
		int max = Math.max(a.center().getY(), b.center().getY());
		boolean bridge = name.contains("桥") || blocks.keySet().stream().anyMatch(p -> p.getY() < min - 4);
		if (a.outward() != b.outward().getOpposite()) return bridge ? Kind.BRIDGE_CORNER : Kind.CORNER;
		if (bridge) return slope ? Kind.BRIDGE_SLOPE : Kind.BRIDGE;
		boolean tunnel = name.contains("隧道") || blocks.keySet().stream().anyMatch(p -> p.getY() > max + 2 &&
				(a.outward().getAxis() == Direction.Axis.X ? p.getZ() == a.center().getZ() : p.getX() == a.center().getX()));
		if (tunnel) return slope ? Kind.SLOPE_TUNNEL : Kind.TUNNEL;
		return slope ? Kind.SLOPE : Kind.STRAIGHT;
	}

	private int period() {
		if (ports.size() != 2 || ports.get(0).outward() != ports.get(1).outward().getOpposite()) return 0;
		boolean z = ports.get(0).outward().getAxis() == Direction.Axis.Z;
		int length = z ? region.size().getZ() : region.size().getX();
		if (machine || kind != Kind.STRAIGHT) return length;
		List<Map<BlockPos, BlockState>> slices = new ArrayList<>();
		for (int i = 0; i < length; i++) slices.add(new HashMap<>());
		blocks.forEach((p, state) -> slices.get(z ? p.getZ() : p.getX()).put(
				new BlockPos(z ? p.getX() : p.getZ(), p.getY(), 0), state));
		// Prefix function also recognizes a truncated final repetition.
		int[] prefix = new int[length];
		for (int i = 1; i < length; i++) {
			int j = prefix[i - 1];
			while (j != 0 && !slices.get(i).equals(slices.get(j))) j = prefix[j - 1];
			if (slices.get(i).equals(slices.get(j))) j++;
			prefix[i] = j;
		}
		return length - prefix[length - 1];
	}
}
