package zongheng.modid;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Model {
	public record Point(BlockPos pos, boolean station, boolean xFirst, String junction) {}
	public record Draft(String title, String preset, int width, List<Point> points, Map<String,String> choices, Map<Long,String> names) {
		public String segment(int start) {
			return choices.getOrDefault("@segment."+start,preset);
		}

		public Set<String> presets() {
			var ids=new java.util.LinkedHashSet<String>();
			ids.add(preset);
			int segments=0;
			for (var entry:choices.entrySet()) {
				String key=entry.getKey();
				if (!key.startsWith("@segment.")) continue;
				int index=Integer.parseInt(key.substring(9));
				if (index<0 || index>=points.size()-1 || !key.equals("@segment."+index) || entry.getValue().isBlank())
					throw new IllegalArgumentException("无效的分段套装");
				ids.add(entry.getValue());
				segments++;
			}
			if (ids.size()>8 || choices.size()-segments>32) throw new IllegalArgumentException("线路最多使用 8 套预设和 32 项选项");
			return ids;
		}
	}
	public record Cell(BlockPos pos, BlockState state, String source, boolean derived, boolean pier) {}
	public record Issue(BlockPos pos, String reason, boolean blocking) {}
	public record Filter(BlockPos pos, String label) {}
	public record Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
			List<BlockPos> junctions, Map<String,Integer> extensionCost, Map<Long,List<BlockPos>> stationStops, Set<Long> controlledRails) {
		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
				List<BlockPos> junctions, Map<String,Integer> extensionCost, Map<Long,List<BlockPos>> stationStops) {
			this(cells,issues,filters,centers,supports,junctions,extensionCost,stationStops,Set.of());
		}
		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
				List<BlockPos> junctions, Map<String,Integer> extensionCost) {
			this(cells, issues, filters, centers, supports, junctions, extensionCost, Map.of());
		}

		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
				List<BlockPos> junctions) {
			this(cells, issues, filters, centers, supports, junctions, Map.of());
		}

		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports) {
			this(cells, issues, filters, centers, supports, List.of());
		}

		public Plan {
			if (junctions == null) junctions = List.of();
			if (extensionCost == null) extensionCost = Map.of();
			if (stationStops == null) stationStops = Map.of();
			if (controlledRails == null) {
				// Pre-1.2 plans only stored the stop positions and machine centres.
				// Restore the old footprint without replanning, repricing or writing the world.
				var anchors=new java.util.HashSet<>(junctions);
				stationStops.values().forEach(anchors::addAll);
				for (Filter f:filters) anchors.add(f.pos());
				var sources=new java.util.HashSet<String>();
				for (Cell c:cells) if (anchors.contains(c.pos())) sources.add(c.source());
				var rails=new java.util.HashSet<Long>();
				for (Cell c:cells) if (sources.contains(c.source()) && c.state().isOf(net.minecraft.block.Blocks.POWERED_RAIL))
					rails.add(c.pos().asLong());
				controlledRails=Set.copyOf(rails);
			}
		}
	}

	public enum Action {
		LIST, GET, PREVIEW, SAVE, SUBMIT, APPROVE, AMEND, RETURN, REJECT, ACCEPT, INVITE, GIVE, CHECK,
		START, PAUSE, CANCEL, CLAIM, TAG, VERIFY, RETIRE, UPLOAD, DOWNLOAD, PUBLISH, ALLOW, DENY, HISTORY, ARCHIVES, AUDIT,
		MAP, AUTO, TEAM, REPAIR, SHELVE, RESTORE_PRESET
	}
	public enum Stage {
		DRAFT, REVIEW, RETURNED, REJECTED, WAITING, READY, BUILDING, PAUSED, BUILT, LOADED, OPEN, CANCELLED, RETIRED
	}
	// id = project or preset id. text = comment, invited name, tag label or upload title.
	private static final java.util.concurrent.atomic.AtomicLong NEXT = new java.util.concurrent.atomic.AtomicLong();
	public record Request(Action action, String id, int version, Draft draft, String text, Map<String,byte[]> files, List<String> edits, long sequence) {
		public Request(Action action,String id,int version,Draft draft,String text,Map<String,byte[]> files,List<String> edits) {
			this(action,id,version,draft,text,files,edits,NEXT.incrementAndGet());
		}
	}
	public record Preset(String id, String title, String owner, int version, boolean published, boolean pending, boolean mine, boolean shelved) {
		public Preset(String id,String title,String owner,int version,boolean published,boolean pending,boolean mine) {
			this(id,title,owner,version,published,pending,mine,false);
		}
	}
	public record Summary(String id, String owner, String dimension, Draft draft, int version, Stage stage, boolean mine, boolean invited,
		String note, String atp, int completed, int total, int operatingVersion) {
		public Summary(String id,String owner,String dimension,Draft draft,int version,Stage stage,boolean mine,boolean invited,
				String note,String atp,int completed,int total) {
			this(id,owner,dimension,draft,version,stage,mine,invited,note,atp,completed,total,stage==Stage.OPEN?version:0);
		}
	}
	public record Line(Summary info,List<BlockPos> path,Map<Long,String> cities,List<BlockPos> junctions,
			List<BlockPos> faults,int faultCount,List<BlockPos> jams,String traffic) {}
	public record Member(String id,String name,String role,int given,int used,boolean self) {}
	public record Contract(int segment,String member,boolean complete) {}
	public record Repair(String token,List<Cell> cells,Map<String,Integer> cost,List<Issue> manual,int remaining) {}
	public record Team(List<Member> members,List<Contract> contracts,Map<String,Integer> stock,List<String> log,
			boolean supervisor,Repair repair,Map<Long,String> cities,String traffic) {}

	// Material keys are item IDs. Positions in sets are BlockPos.asLong().
	public record View(Summary info, Plan plan, Draft before, Map<String,Integer> previous, Map<String,Integer> need,
		Map<String,Integer> given, Map<String,Integer> mine, Set<Long> keep, Set<Long> blocked, Set<Long> unknown,
		Set<Long> underwater, int added, int released, List<Cell> beforeCells, int beforeVersion,
		Map<Long,List<BlockPos>> beforeStops, List<Filter> beforeFilters, long survey, Team team) {
		public View(Summary info,Plan plan,Draft before,Map<String,Integer> previous,Map<String,Integer> need,
				Map<String,Integer> given,Map<String,Integer> mine,Set<Long> keep,Set<Long> blocked,Set<Long> unknown,
				Set<Long> underwater,int added,int released,List<Cell> beforeCells,int beforeVersion,
				Map<Long,List<BlockPos>> beforeStops,List<Filter> beforeFilters,long survey) {
			this(info,plan,before,previous,need,given,mine,keep,blocked,unknown,underwater,added,released,beforeCells,
				beforeVersion,beforeStops,beforeFilters,survey,null);
		}
		public View(Summary info, Plan plan, Draft before, Map<String,Integer> previous, Map<String,Integer> need,
				Map<String,Integer> given, Map<String,Integer> mine, Set<Long> keep, Set<Long> blocked, Set<Long> unknown,
				Set<Long> underwater, int added, int released, List<Cell> beforeCells, int beforeVersion,
				Map<Long,List<BlockPos>> beforeStops, List<Filter> beforeFilters) {
			this(info,plan,before,previous,need,given,mine,keep,blocked,unknown,underwater,added,released,
				beforeCells,beforeVersion,beforeStops,beforeFilters,0);
		}
		public View(Summary info, Plan plan, Draft before, Map<String,Integer> previous, Map<String,Integer> need,
				Map<String,Integer> given, Map<String,Integer> mine, Set<Long> keep, Set<Long> blocked, Set<Long> unknown,
				Set<Long> underwater, int added, int released, List<Cell> beforeCells) {
			this(info,plan,before,previous,need,given,mine,keep,blocked,unknown,underwater,added,released,
				beforeCells,0,Map.of(),List.of());
		}
		public View {
			if (beforeStops==null) beforeStops=Map.of();
			if (beforeFilters==null) beforeFilters=List.of();
		}
	}
	public record Reply(Action action, String message, boolean op, List<Summary> projects, List<Preset> presets, View view,
		Map<String,Integer> refunds, Map<String,byte[]> files, List<String> edits, long sequence,
		List<zongheng.modid.plan.AutoPlanner.Choice> routes,List<Line> lines,boolean more,List<String> dimensions) {
		public Reply(Action action,String message,boolean op,List<Summary> projects,List<Preset> presets,View view,
				Map<String,Integer> refunds,Map<String,byte[]> files,List<String> edits,long sequence) {
			this(action,message,op,projects,presets,view,refunds,files,edits,sequence,List.of(),List.of(),false,List.of());
		}

		public Reply catalog(List<Summary> projects,List<Preset> presets) {
			return new Reply(action,message,op,projects,presets,view,refunds,files,edits,sequence,routes,lines,more,dimensions);
		}
	}
}
