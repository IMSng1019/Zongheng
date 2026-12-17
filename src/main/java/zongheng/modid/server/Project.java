package zongheng.modid.server;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;

final class Project {
	String id = UUID.randomUUID().toString(), ownerName, dimension, note="", atp="未通车";
	UUID owner;
	int version, cursor, wake, added, released;
	Set<Long> underwater=new HashSet<>();
	Set<UUID> invites = new HashSet<>();
	Draft draft, before;
	Project operating;
	int nextVersion, beforeVersion;
	transient List<Cell> beforeCells=List.of();
	transient Map<Long,List<BlockPos>> beforeStops=Map.of();
	transient List<Filter> beforeFilters=List.of();

	void previousPlan(int version,Plan previousPlan) {
		beforeVersion=version;
		beforeCells=previousPlan.cells();
		beforeStops=previousPlan.stationStops();
		beforeFilters=previousPlan.filters();
	}
	Stage stage=Stage.DRAFT;
	Map<String,Integer> need = new TreeMap<>(), previous = new TreeMap<>();
	Ledger ledger = new Ledger();
	Map<Long,String> filled = new HashMap<>();
	Set<Long> pending = new HashSet<>();
	// A prepared batch has reserved inventory, but only confirmed placements are charged.
	Set<Long> prepared = new LinkedHashSet<>();
	long sequence;
	Map<String,String> registered = new HashMap<>();
	Map<String,String> pendingRegistration = new HashMap<>();
	Set<Long> removed = new HashSet<>();
	Set<Long> surveyed = new HashSet<>();
	transient Plan plan;
	transient Set<Long> keep = new HashSet<>(), blocked = new HashSet<>(), unknown = new HashSet<>();
	transient List<Issue> problems = new ArrayList<>();
	transient int delay, monitor, foundation, waitingTicks, inspection;
	transient boolean busy, recover;
	transient Map<Long,Cell> index;
	Set<Long> faults = new HashSet<>();
	transient boolean auditChanged;
	transient int nextAudit;
	long atpRevision = -1;
	transient long checkedRevision = -1;

	boolean active() {
		return switch(stage) {
			case WAITING, READY, BUILDING, PAUSED, BUILT, LOADED, OPEN -> true;
			default -> false;
		};
	}

	boolean canSee(UUID user,boolean op) {
		return owner.equals(user) || invites.contains(user) || stage==Stage.OPEN ||
			(op && stage!=Stage.DRAFT);
	}

	boolean canGive(UUID user) {
		return (stage==Stage.READY || stage==Stage.PAUSED) && (owner.equals(user)||invites.contains(user));
	}

	void requireVersion(int v) {
		if (version!=v) throw new IllegalArgumentException("工程版本已变化，请重新打开");
	}

	void require(Stage... stages) {
		if (!Arrays.asList(stages).contains(stage)) throw new IllegalArgumentException("当前工程状态不允许此操作，请刷新");
	}

	Summary info(UUID user) {
		String network=operating==null?atp:"运营 v"+operating.version+" · "+operating.atp;
		return new Summary(id,ownerName,dimension,draft,version,stage,owner.equals(user),invites.contains(user),note,network,cursor,plan.cells().size());
	}

	View view(UUID user) {
		List<Issue> all=new ArrayList<>(plan.issues());
		all.addAll(problems);
		var displayed=new Plan(plan.cells(),all,plan.filters(),plan.centers(),plan.supports(),plan.junctions(),plan.extensionCost(),plan.stationStops(),plan.controlledRails());
		return new View(info(user),displayed,before,previous,need,ledger.totals(null),ledger.totals(user),keep,blocked,unknown,
			underwater,added,released,beforeCells,beforeVersion,beforeStops,beforeFilters);
	}

	Map<Long,Cell> index() {
		if (index == null) {
			index=new HashMap<>();
			for (Cell c:plan.cells()) index.put(c.pos().asLong(),c);
		}
		return index;
	}

	String file() { return id+"-"+version+".plan"; }
}
