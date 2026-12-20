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
	// Legacy saves have no submission marker. Never infer consent from cancellation.
	Boolean submitted;
	boolean beforeSubmitted, beforePublic;
	Set<UUID> beforeInvites=Set.of();
	long survey;
	Audit audit = new Audit();
	Crew crew=new Crew();
	DesignOffice design=new DesignOffice();
	Phases phases;
	int supersededVersion;
	private transient Set<Long> footings;
	Filter filling;
	boolean recover;
	transient Repair repair;
	transient int repairOffset;
	transient List<BlockPos> mapPath;
	transient Set<Integer> mapBreaks;

	boolean reviewed() {
		return submitted!=null ? submitted : stage!=Stage.DRAFT && stage!=Stage.CANCELLED;
	}

	boolean historyVisible(UUID user,boolean op) {
		return before!=null && beforeVersion>0 && (owner.equals(user) || beforePublic || beforeInvites.contains(user) || op && beforeSubmitted);
	}

	void previousPlan(Project old) {
		before=old.draft;
		beforeVersion=old.version;
		beforeSubmitted=old.reviewed();
		beforePublic=old.stage==Stage.OPEN;
		beforeInvites=Set.copyOf(old.invites);
		previous=old.need;
	}

	Stage stage=Stage.DRAFT;
	Map<String,Integer> need = new TreeMap<>(), previous = new TreeMap<>();
	Ledger ledger = new Ledger();
	Map<Long,String> filled = new HashMap<>();
	Set<Long> pending = new HashSet<>();
	// A prepared batch has reserved inventory, but only confirmed placements are charged.
	Set<Long> prepared = new LinkedHashSet<>();
	// Payment for the last batch, including a pending hopper fill. Never grants permission for new work.
	boolean freeBatch;
	long sequence;
	Map<String,String> registered = new HashMap<>();
	Map<String,String> pendingRegistration = new HashMap<>();
	Set<Long> removed = new HashSet<>();
	Set<Long> surveyed = new HashSet<>();
	transient Plan plan;
	transient Set<Long> keep = new HashSet<>(), blocked = new HashSet<>(), unknown = new HashSet<>();
	transient List<Issue> problems = new ArrayList<>();
	transient int delay, monitor, foundation, waitingTicks, inspection;
	transient boolean busy;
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
		return owner.equals(user) || invites.contains(user) || design.editor(this,user) || stage==Stage.OPEN ||
			(op && reviewed());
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
		return new Summary(id,ownerName,dimension,draft,version,stage,owner.equals(user),invites.contains(user),note,network+Atp.status(this),cursor,plan.cells().size(),operating!=null?operating.version:stage==Stage.OPEN?version:0);
	}

	View view(UUID user) { return view(user,false,false); }

	View view(UUID user,boolean op,boolean materialsOnly) {
		Plan displayed=null;
		if (!materialsOnly) {
			List<Issue> all=new ArrayList<>(plan.issues());
			all.addAll(problems);
			all.addAll(Atp.issues(this,128));
			displayed=new Plan(plan.cells(),List.copyOf(all),plan.filters(),plan.centers(),plan.supports(),plan.junctions(),
				plan.extensionCost(),plan.stationStops(),plan.controlledRails());
		}
		boolean history=historyVisible(user,op);
		// Published plans and survey sets are replaced as units, never edited in place.
		return new View(info(user),displayed,history?before:null,before==null || history?Map.copyOf(previous):Map.of(),
			Map.copyOf(need),ledger.net(null),ledger.net(user),materialsOnly?null:keep,materialsOnly?null:blocked,
			materialsOnly?null:unknown,materialsOnly?null:underwater,added,released,List.of(),history?beforeVersion:0,
			Map.of(),List.of(),survey,crew.snapshot(this,user,op));
	}

	static View history(Summary info,int version,Plan plan) {
		return new View(info,null,null,Map.of(),Map.of(),Map.of(),Map.of(),null,null,null,null,0,0,
			plan.cells(),version,plan.stationStops(),plan.filters());
	}

	Map<Long,Cell> index() {
		if (index == null) {
			index=new HashMap<>();
			for (Cell c:plan.cells()) index.put(c.pos().asLong(),c);
		}
		return index;
	}

	boolean reserves(long key) {
		if (index().containsKey(key)) return true;
		if (footings==null) {
			footings=new HashSet<>();
			for (var pos:plan.supports()) footings.add(pos.asLong());
		}
		return footings.contains(key);
	}

	String file() { return id+"-"+version+".plan"; }
}
