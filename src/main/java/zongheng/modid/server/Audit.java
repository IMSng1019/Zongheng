package zongheng.modid.server;

import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.Issue;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Persistent results belong to the operating version. Partial passes stay in memory. */
final class Audit {
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
	static final int CONFIRM_TICKS = 20;

	enum Result {
		UNKNOWN(""), OK(""),
		POWER("牵引段动力铁轨断电，请检查电源和轨道接缝"),
		HOPPER("识别漏斗异常，请核对漏斗和槽内物品"),
		FOUNDATION("桥墩基础失去支撑"),
		CLEARANCE("通行净空被占用"),
		STRUCTURE("方块与运营方案不符，请按原设计修复");

		final String label;
		Result(String label) { this.label = label; }
	}

	private long completed;
	private int checked;
	// Existing saves already store the coordinates of confirmed faults on Project.
	private final Map<Long, Result> reasons = new HashMap<>();
	private transient Map<Long, Integer> suspect = Map.of();
	private transient Map<Long, Integer> pending = new LinkedHashMap<>();
	private transient final Map<Long, Result> changes = new HashMap<>();
	private transient int tested;
	transient boolean requested;
	transient Set<SharedJunctions.Source> sources=Set.of();
	transient Map<Long,Project> owners=Map.of();
	transient Set<Long> held=Set.of();

	// A change of responsibility invalidates partial samples and any open quote.
	// Confirmed faults stay visible until we have rechecked the physical cell.
	void restart(Project p) {
		suspect=Map.of();
		pending.clear();
		changes.clear();
		tested=p.monitor=0;
		p.repair=null;
		Atp.request(p);
	}

	private static int total(Project p) {
		return p.plan.cells().size() + p.plan.supports().size();
	}

	boolean inspect(ServerWorld world, Project p, int budget) {
		var cells = p.plan.cells();
		int count = total(p);
		int tick = world.getServer().getTicks();
		while (p.monitor < count && budget-- > 0) {
			Cell cell = p.monitor < cells.size() ? cells.get(p.monitor) : null;
			BlockPos pos = cell != null ? cell.pos() : p.plan.supports().get(p.monitor - cells.size());
			Result result = check(world, p, cell, pos);
			sample(p, pos.asLong(), result, tick);
			p.monitor++;
		}
		if (p.monitor < count) return false;
		commit(p);
		return true;
	}

	static Result check(ServerWorld world, Project p, Cell cell, BlockPos pos) {
		if (!Site.loaded(world, pos)) return Result.UNKNOWN;
		var actual = world.getBlockState(pos);
		if (cell == null) return actual.isSolidBlock(world, pos) ? Result.OK : Result.FOUNDATION;
		long key = pos.asLong();
		var owner=p.audit.owners.get(key);
		if (owner!=null) {
			p=owner;
			cell=owner.index().get(key);
		}
		boolean intact = Construction.intact(world, p, cell, actual);
		String label = p.filled.get(key);
		if (label != null && (!intact || !(world.getBlockEntity(pos) instanceof HopperBlockEntity hopper) ||
				!Construction.working(hopper, label))) return Result.HOPPER;
		if (!intact) return cell.state().isAir() ? Result.CLEARANCE : Result.STRUCTURE;
		if (actual.isOf(Blocks.POWERED_RAIL) && !p.plan.controlledRails().contains(key)) {
			return switch (Traction.check(world, pos, actual)) {
				case UNKNOWN -> Result.UNKNOWN;
				case OFF -> Result.POWER;
				case ON -> Result.OK;
			};
		}
		return Result.OK;
	}

	void sample(Project p, long key, Result result, int tick) {
		// An unloaded chunk neither repairs nor breaks a line. The next outage
		// needs two fresh observations if the previous one could not be checked.
		if (result == Result.UNKNOWN) return;
		tested++;
		boolean failed = p.faults.contains(key);
		if (result == Result.POWER && !failed) {
			int first = suspect.getOrDefault(key, tick);
			if (tick - first < CONFIRM_TICKS) {
				pending.put(key, first);
				return;
			}
		}
		Result old = failed ? reasons.getOrDefault(key, Result.STRUCTURE) : Result.OK;
		if (old != result) changes.put(key, result);
	}

	void commit(Project p) {
		for (var entry : changes.entrySet()) {
			long key = entry.getKey();
			Result result = entry.getValue();
			if (result == Result.OK) p.faults.remove(key);
			else p.faults.add(key);
			if (result == Result.OK || result == Result.STRUCTURE) reasons.remove(key);
			else reasons.put(key, result);
		}
		p.auditChanged |= !changes.isEmpty();
		changes.clear();
		suspect = pending;
		pending = new LinkedHashMap<>();
		checked = tested;
		tested = p.monitor = 0;
		completed = System.currentTimeMillis();
		requested = false;
	}

	int interval() {
		return suspect.isEmpty() ? 100 : CONFIRM_TICKS;
	}

	String status(Project p) {
		String last = completed == 0 ? "暂无记录" : TIME.format(Instant.ofEpochMilli(completed)) + " 覆盖 " + checked + "/" + total(p);
		String progress = p.monitor > 0 ? " · 正在巡检 " + p.monitor + "/" + total(p) : requested ? " · 已排队" : "";
		String warnings = suspect.isEmpty() ? "" : " · 断电待核 " + suspect.size();
		return " · 巡检 " + last + " · 异常 " + p.faults.size() + warnings + progress;
	}

	List<Issue> issues(Project p, int limit) {
		var issues = new ArrayList<Issue>();
		String prefix = "运营 v" + p.version + " · ";
		for (long key : p.faults) {
			if (issues.size() >= limit) break;
			String reason=held.contains(key)?"共用路口，请由接入工程复核维修":reasons.getOrDefault(key, Result.STRUCTURE).label;
			issues.add(new Issue(BlockPos.fromLong(key), prefix + reason, true));
		}
		for (long key : suspect.keySet()) {
			if (issues.size() >= limit) break;
			issues.add(new Issue(BlockPos.fromLong(key), prefix + "动力轨断电，等待复查", false));
		}
		return List.copyOf(issues);
	}
}
