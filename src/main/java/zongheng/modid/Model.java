package zongheng.modid;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Model {
	// A branch starts at an existing control point. No edge runs from the previous terminus to this point.
	public record Point(BlockPos pos, boolean station, boolean xFirst, String junction, boolean branchStart) {
		public Point(BlockPos pos, boolean station, boolean xFirst, String junction) {
			this(pos,station,xFirst,junction,false);
		}
	}

	public static int centerOffset(List<Point> points,int index) {
		int n=0;
		for (int i=1;i<=index;i++) {
			BlockPos a=points.get(i-1).pos(), b=points.get(i).pos();
			n+=points.get(i).branchStart()?1:Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		}
		return n;
	}

	public record Draft(String title, String preset, int width, List<Point> points, Map<String,String> choices, Map<Long,String> names) {
		public boolean branched() { return points.stream().anyMatch(Point::branchStart); }

		public Set<Integer> centerBreaks() {
			var starts=new java.util.TreeSet<Integer>();
			for (int i=1;i<points.size();i++) if (points.get(i).branchStart()) starts.add(centerOffset(points,i));
			return starts;
		}

		public void validateBranches() {
			var visited=new java.util.HashSet<BlockPos>();
			int start=0;
			for (int i=0;i<points.size();i++) {
				Point p=points.get(i);
				if (p.branchStart()) {
					if (i-start<2 || i+1==points.size() || !visited.contains(p.pos()))
						throw new IllegalArgumentException("支线必须从已有控制点出发，主线和每条支线至少保留两点");
					if (p.station() || p.junction()!=null && !p.junction().isEmpty())
						throw new IllegalArgumentException("请在原控制点设置路口，支线起点不能重复设站或路口");
					start=i;
				}
				visited.add(p.pos());
			}
		}

		public String segment(int start) {
			return choices.getOrDefault("@segment."+start,preset);
		}

		public Set<String> presets() {
			var ids=new java.util.LinkedHashSet<String>();
			ids.add(preset);
			int segments=0,decorations=0;
			long strands=1+points.stream().filter(Point::branchStart).count();
			for (var entry:choices.entrySet()) {
				String key=entry.getKey();
				if (key.startsWith("@label.") || key.startsWith("@color.")) {
					int strand=Integer.parseInt(key.substring(7));
					if (strand<0 || strand>=strands || !key.substring(7).equals(Integer.toString(strand)))
						throw new IllegalArgumentException("无效的线路外观编号");
					decorations++;
					continue;
				}
				if (!key.startsWith("@segment.")) continue;
				int index=Integer.parseInt(key.substring(9));
				if (index<0 || index>=points.size()-1 || points.get(index+1).branchStart() || !key.equals("@segment."+index) || entry.getValue().isBlank())
					throw new IllegalArgumentException("无效的分段套装");
				ids.add(entry.getValue());
				segments++;
			}
			if (ids.size()>8 || choices.size()-segments-decorations>32) throw new IllegalArgumentException("线路最多使用 8 套预设和 32 项选项");
			return ids;
		}
	}
	/** Each milestone is a cumulative control-point count. Only the approved prefix owns land or inventory. */
	public record Phases(Draft full,List<Integer> ends) {
		public Phases {
			ends=List.copyOf(ends);
			full.validateBranches();
			full.presets();
			int prev=1;
			for (int end:ends) {
				if (end<=prev || end>full.points().size() || full.points().get(end-1).branchStart())
					throw new IllegalArgumentException("分期终点须递增，不能在支线起始点截断");
				prev=end;
			}
			if (ends.size()<2 || ends.size()>32 || prev!=full.points().size())
				throw new IllegalArgumentException("请分为 2 到 32 期，末期须包含全线");
		}

		public Draft stage(int index) {
			int end=ends.get(index);
			if (end==full.points().size()) return full;
			var points=List.copyOf(full.points().subList(0,end));
			long branches=points.stream().filter(Point::branchStart).count();
			var options=new java.util.HashMap<>(full.choices());
			options.keySet().removeIf(k->k.startsWith("@segment.") && Integer.parseInt(k.substring(9))>=end-1 ||
				(k.startsWith("@label.") || k.startsWith("@color.")) && Integer.parseInt(k.substring(7))>branches);
			var names=new java.util.HashMap<>(full.names());
			names.keySet().removeIf(key->!contains(points,BlockPos.fromLong(key)));
			return new Draft(full.title(),full.preset(),full.width(),points,Map.copyOf(options),Map.copyOf(names));
		}

		private static boolean contains(List<Point> points,BlockPos pos) {
			for (int i=1;i<points.size();i++) {
				if (points.get(i).branchStart()) continue;
				var a=points.get(i-1);
				var p=a.pos();
				var q=points.get(i).pos();
				if (pos.getManhattanDistance(p)+pos.getManhattanDistance(q)==p.getManhattanDistance(q)
					&& (a.xFirst()?pos.getZ()==p.getZ() || pos.getX()==q.getX():pos.getX()==p.getX() || pos.getZ()==q.getZ())) return true;
			}
			return false;
		}

		public int index(Draft draft) {
			int i=ends.indexOf(draft.points().size());
			return i>=0 && stage(i).equals(draft)?i:-1;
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
		MAP, AUTO, TEAM, REPAIR, SHELVE, RESTORE_PRESET, DESIGN, SALVAGE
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
			List<BlockPos> faults,int faultCount,List<BlockPos> jams,String traffic,Set<Integer> pathBreaks) {
		public Line {
			pathBreaks=pathBreaks==null?Set.of():Set.copyOf(pathBreaks);
		}
		public Line(Summary info,List<BlockPos> path,Map<Long,String> cities,List<BlockPos> junctions,
				List<BlockPos> faults,int faultCount,List<BlockPos> jams,String traffic) {
			this(info,path,cities,junctions,faults,faultCount,jams,traffic,Set.of());
		}
	}
	public record Member(String id,String name,String role,int given,int used,boolean self) {}
	public record Contract(int segment,String member,boolean complete) {}
	public record Repair(String token,List<Cell> cells,Map<String,Integer> cost,List<Issue> manual,int remaining) {}
	public record Scheme(String id,String name,String author,int version,Draft draft,
		long materials,int blocked,int unknown,int errors,long savedAt) {}
	public record Design(Map<String,String> editors,String holder,String lease,boolean mine,long remaining,
			List<Scheme> schemes) {}
	public record Team(List<Member> members,List<Contract> contracts,Map<String,Integer> stock,List<String> log,
			boolean supervisor,Repair repair,Map<Long,String> cities,String traffic,Design design,Phases phases) {
		public Team(List<Member> members,List<Contract> contracts,Map<String,Integer> stock,List<String> log,
				boolean supervisor,Repair repair,Map<Long,String> cities,String traffic) {
			this(members,contracts,stock,log,supervisor,repair,cities,traffic,null,null);
		}
	}

	public record Removal(Cell old,String hold,boolean absent) {
		public boolean matching() { return !absent && hold.isEmpty(); }
	}
	public record RemovalPage(int sourceVersion,int offset,int total,int batchSize,List<Removal> entries) {}

	// Material keys are item IDs. Positions in sets are BlockPos.asLong().
	public record View(Summary info, Plan plan, Draft before, Map<String,Integer> previous, Map<String,Integer> need,
		Map<String,Integer> given, Map<String,Integer> mine, Set<Long> keep, Set<Long> blocked, Set<Long> unknown,
		Set<Long> underwater, int added, int released, List<Cell> beforeCells, int beforeVersion,
		Map<Long,List<BlockPos>> beforeStops, List<Filter> beforeFilters, long survey, Team team,RemovalPage removal) {
		public View(Summary info,Plan plan,Draft before,Map<String,Integer> previous,Map<String,Integer> need,
				Map<String,Integer> given,Map<String,Integer> mine,Set<Long> keep,Set<Long> blocked,Set<Long> unknown,
				Set<Long> underwater,int added,int released,List<Cell> beforeCells,int beforeVersion,
				Map<Long,List<BlockPos>> beforeStops,List<Filter> beforeFilters,long survey,Team team) {
			this(info,plan,before,previous,need,given,mine,keep,blocked,unknown,underwater,added,released,beforeCells,
				beforeVersion,beforeStops,beforeFilters,survey,team,null);
		}
		public static View removals(Summary info,RemovalPage removal) {
			return new View(info,null,null,Map.of(),Map.of(),Map.of(),Map.of(),null,null,null,null,0,0,
				List.of(),0,Map.of(),List.of(),0,null,removal);
		}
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
