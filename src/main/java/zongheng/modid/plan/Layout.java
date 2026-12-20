package zongheng.modid.plan;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.template.Material;

import java.util.*;

/** The single source of truth for previews, reservations, pricing and placement. */
final class Layout {
	final Terrain terrain;
	final int maxCells;
	final Map<BlockPos, Cell> targets = new LinkedHashMap<>();
	final Set<BlockPos> supports = new LinkedHashSet<>();
	final List<BlockPos> centers = new ArrayList<>();
	final List<BlockPos> junctions = new ArrayList<>();
	final Map<Long, List<BlockPos>> stationStops = new LinkedHashMap<>();
	final List<Filter> filters = new ArrayList<>();
	final Set<Long> controlledRails = new LinkedHashSet<>();
	private final Set<Issue> warnings = new LinkedHashSet<>();
	private final Set<Issue> problems = new LinkedHashSet<>();
	private final Set<Long> unknown = new HashSet<>();
	private int operations;
	// Candidate pricing records the first insertion of each physical block. A renamed
	// custom template cannot move an item between categories by changing its title.
	enum Section { ROAD, BRIDGE, TUNNEL }
	Section section = Section.ROAD;
	boolean price;
	int materials, bridgeItems, tunnelItems;

	Layout(Terrain terrain, int maxCells) {
		this.terrain = terrain;
		this.maxCells = maxCells;
	}

	void warn(BlockPos at, String note) {
		if (warnings.size() < 128) warnings.add(new Issue(at, note, false));
	}

	void error(BlockPos at, String note) {
		if (problems.size() < 256) problems.add(new Issue(at, note, true));
	}

	int ground(BlockPos at) {
		int y = terrain.ground(at.getX(), at.getZ());
		if (y == Terrain.UNKNOWN && unknown.add(BlockPos.asLong(at.getX() >> 4, 0, at.getZ() >> 4))) {
			error(at, "待勘察 · 到现场查看地形后重新预览");
		}
		return y;
	}

	/** Look beneath the roadbed, even if another deck is the highest surface. */
	int bed(BlockPos rail) {
		int top = ground(rail);
		int y = rail.getY() - 2;
		if (top <= y) return top;
		for (; y >= terrain.bottom(); y--) if (terrain.solid(rail.withY(y))) return y;
		return Terrain.VOID;
	}

	void put(BlockPos pos, BlockState state, String name, boolean derived, boolean pier) {
		if (pier && terrain.blocked(pos)) error(pos, "墩位侵占保护区或已有道路，请调整桥跨");
		if (++operations > maxCells * 4L) throw new IllegalArgumentException("结构重叠过多，请拆分路线");
		Cell old = targets.putIfAbsent(pos, new Cell(pos, state, name, derived, pier));
		if (price && old == null && !state.isAir()) {
			int count = Material.count(state);
			for (int n : Material.extra(state).values()) count += n;
			materials += count;
			if (section == Section.BRIDGE) bridgeItems += count;
			if (section == Section.TUNNEL) tunnelItems += count;
		}
		if (old != null && old.state() != state) {
			String reason = old.state().isAir() || state.isAir() ? "净空被占用" : "结构冲突";
			error(pos, reason + " · " + name + " / " + old.source() + "，请拉开间距或调整高度");
		}
		if (targets.size() > maxCells) throw new IllegalArgumentException("方案超出 " + maxCells + " 格，请拆分工程");
	}

	void clear(BlockPos p, String name, boolean derived, int height) {
		for (int i = 1; i <= height; i++) put(p.up(i), Blocks.AIR.getDefaultState(), name, derived, false);
	}

	void rail(BlockPos p, BlockState state, String name, boolean derived) {
		put(p, state, name, derived, false);
		if (state.getBlock() instanceof AbstractRailBlock rail) {
			clear(p, name, derived, state.get(rail.getShapeProperty()).isAscending() ? 3 : 2);
		}
	}

	Plan finish() {
		List<Issue> issues = new ArrayList<>(problems);
		issues.addAll(warnings);
		return new Plan(List.copyOf(targets.values()), List.copyOf(issues), List.copyOf(filters),
				List.copyOf(centers), List.copyOf(supports), List.copyOf(junctions), Map.of(), Map.copyOf(stationStops),Set.copyOf(controlledRails));
	}
}
