package zongheng.modid.plan;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;

import java.util.*;

/**
 * Follow one physical lane through the proposed blocks. This is a read-only
 * estimate. Redstone timing, entities and unloaded world state require a real run.
 */
public final class RouteSimulation {
	public record Step(BlockPos tile,int center,boolean curve,boolean slope,boolean drive,boolean controlled,String warning) {
		public double elevation() { return tile.getY()+(slope?.5:0); }
	}

	public record Run(List<Step> steps,List<Integer> warnings,boolean ice) {
		public int nearest(int center) {
			int best=0;
			for (int i=1;i<steps.size();i++)
				if (Math.abs(steps.get(i).center-center)<Math.abs(steps.get(best).center-center)) best=i;
			return best;
		}

		// Illustrative mounted-cart speed, in blocks per game tick. Controlled
		// stations and junctions are assumed to dispatch the vehicle on demand.
		public double speed(int i,int direction,double previous) {
			var here=steps.get(i);
			if (!here.warning.isEmpty()) return 0;
			if (ice) return .4;
			var next=steps.get(Math.max(0,Math.min(steps.size()-1,i+direction)));
			double grade=next.elevation()-here.elevation();
			double coasting=previous*.996-grade*.0078125;
			return Math.max(0,Math.min(.4,coasting+(here.drive?.06:0)));
		}
	}

	private final Layout layout;
	private final Plan plan;
	private final List<BlockPos> route;
	private final List<Step> steps=new ArrayList<>();
	private final Map<BlockPos,RailShape> tracks=new LinkedHashMap<>();
	private final Map<BlockPos,Set<BlockPos>> edges=new HashMap<>();
	private final Set<BlockPos> switches=new HashSet<>();
	private final Set<BlockPos> power;
	private final int width,first,last,direction;

	public static Run trace(Draft draft,Plan plan,int start,int direction) {
		return new RouteSimulation(draft,plan,start,direction).build();
	}

	private RouteSimulation(Draft draft,Plan plan,int start,int direction) {
		this.plan=plan;
		this.route=plan.centers();
		this.width=draft.width();
		this.direction=direction;
		int begin=0,end=route.size()-1;
		for (int n:draft.centerBreaks()) {
			if (n<=start) begin=Math.max(begin,n);
			else end=Math.min(end,n-1);
		}
		first=begin;
		last=end;
		if (start<first || start>last || first>=last || direction!=1 && direction!=-1)
			throw new IllegalArgumentException("请选择有完整预览的路段");
		layout=new Layout((x,z)->Terrain.UNKNOWN,plan.cells().size());
		for (var c:plan.cells()) layout.targets.put(c.pos(),c);
		power=width==0?TrackSafety.reached(layout):Set.of();
	}

	private Run build() {
		if (width==0) rail();
		else for (int i=first;i<=last;i++) {
			var pos=route.get(i);
			var reason=iceProblem(i);
			boolean bend=i>first && i<last && heading(i-1)!=heading(i);
			steps.add(new Step(pos,i,bend,false,false,false,reason));
		}
		var warnings=new ArrayList<Integer>();
		for (int i=0;i<steps.size();i++) if (!steps.get(i).warning.isEmpty()) warnings.add(i);
		return new Run(List.copyOf(steps),List.copyOf(warnings),width>0);
	}

	private Direction heading(int i) {
		var a=route.get(i);
		var b=route.get(i+1);
		if (a.getX()!=b.getX()) return b.getX()>a.getX()?Direction.EAST:Direction.WEST;
		return b.getZ()>a.getZ()?Direction.SOUTH:Direction.NORTH;
	}

	private String iceProblem(int index) {
		var center=route.get(index);
		for (int i=Math.max(first,index-1);i<=Math.min(last-1,index);i++) {
			if (Math.abs(route.get(i).getY()-route.get(i+1).getY())>1) return "冰道高差超过一格";
			for (int n=-width/2;n<=width/2;n++) {
				var tile=center.offset(heading(i).rotateYClockwise(),n);
				var c=layout.targets.get(tile);
				if (c==null || !(c.state().isOf(Blocks.ICE) || c.state().isOf(Blocks.PACKED_ICE) || c.state().isOf(Blocks.BLUE_ICE)))
					return "冰面缺失 "+tile.toShortString();
				if (!clear(tile,3)) return "冰道净空不足 "+tile.toShortString();
			}
		}
		return "";
	}

	private boolean clear(BlockPos p,int height) {
		for (int i=1;i<=height;i++) {
			var cell=layout.targets.get(p.up(i));
			if (cell!=null && !cell.state().isAir()) return false;
		}
		return true;
	}

	private BlockPos lane(int i) {
		return route.get(i).offset(heading(Math.min(i,last-1)).rotateYClockwise(),direction);
	}

	private void rail() {
		for (var c:plan.junctions()) for (int x=-2;x<=2;x++) for (int z=-2;z<=2;z++) switches.add(c.add(x,0,z));
		for (var c:plan.cells()) {
			if (!(c.state().getBlock() instanceof AbstractRailBlock rail)) continue;
			// Exclude the circuitry below a switch deck just like the acceptance check.
			if (!switches.isEmpty() && (!layout.targets.containsKey(c.pos().up()) || !layout.targets.containsKey(c.pos().up(2)))) continue;
			tracks.put(c.pos(),c.state().get(rail.getShapeProperty()));
		}
		TrackSafety.connect(tracks,switches,(a,b)->{
			edges.computeIfAbsent(a,k->new LinkedHashSet<>()).add(b);
			edges.computeIfAbsent(b,k->new LinkedHashSet<>()).add(a);
		});
		boolean loop=route.get(first).equals(route.get(last));
		int anchor=-1;
		for (int i=first;i<=last;i++) {
			var p=lane(i);
			var shape=tracks.get(p);
			var axis=heading(Math.min(i,last-1));
			// Anchor on true straight lanes. A turn can cut inside the control
			// corner, so trace the intermediate rails via their actual exits.
			if (shape==null || switches.contains(p) || TrackSafety.height(shape,axis,false)<0 ||
					TrackSafety.height(shape,axis.getOpposite(),false)<0) continue;
			if (anchor<0) {
				if (i>first && !loop && !switches.contains(route.get(first))) gap(first);
				add(p,i);
			} else span(anchor,i,p);
			anchor=i;
		}
		if (anchor<0) {
			gap(first);
			gap(last);
		} else if (loop && !steps.get(0).tile.equals(lane(anchor))) {
			span(anchor,last,steps.get(0).tile);
		} else if (anchor<last && !switches.contains(route.get(last))) gap(last);
		if (steps.size()<2) gap(last);
	}

	private void span(int from,int to,BlockPos target) {
		var a=steps.get(steps.size()-1).tile;
		if (edges.getOrDefault(a,Set.of()).contains(target)) {
			add(target,to);
			return;
		}
		// Local search only. A detour around a loop must never mask a broken seam.
		var path=path(a,target,Math.min(256,to-from+12));
		if (path.isEmpty()) gap(Math.min(from+1,last));
		else for (int i=0;i<path.size()-1;i++) add(path.get(i),from+(int)Math.round((i+1.0)*(to-from)/path.size()));
		add(target,to);
	}

	private List<BlockPos> path(BlockPos a,BlockPos b,int limit) {
		var queue=new ArrayDeque<BlockPos>();
		var prev=new HashMap<BlockPos,BlockPos>();
		queue.add(a);
		prev.put(a,a);
		while (!queue.isEmpty() && limit-->0 && prev.size()<1024) {
			for (int n=queue.size();n>0;n--) {
				var p=queue.removeFirst();
				for (var next:edges.getOrDefault(p,Set.of())) {
					if (prev.putIfAbsent(next,p)!=null) continue;
					if (next.equals(b)) {
						var path=new ArrayList<BlockPos>();
						for (var at=b;!at.equals(a);at=prev.get(at)) path.add(at);
						Collections.reverse(path);
						return path;
					}
					queue.addLast(next);
				}
			}
		}
		return List.of();
	}

	private void gap(int center) {
		steps.add(new Step(lane(center),center,false,false,false,false,"断轨或轨向不连通"));
	}

	private void add(BlockPos pos,int center) {
		var c=layout.targets.get(pos);
		var shape=tracks.get(pos);
		boolean curve=shape!=RailShape.EAST_WEST && shape!=RailShape.NORTH_SOUTH && !shape.isAscending();
		boolean controlled=plan.controlledRails().contains(pos.asLong()) || switches.contains(pos);
		boolean powered=c.state().isOf(Blocks.POWERED_RAIL);
		String warning=TrackSafety.supportProblem(layout,c);
		if (warning.isEmpty() && !clear(pos,shape.isAscending()?3:2)) warning="轨道净空不足";
		if (warning.isEmpty() && powered && !controlled && !power.contains(pos)) warning="未找到静态电源，请核对供电";
		steps.add(new Step(pos,center,curve,shape.isAscending(),powered,controlled,warning));
	}
}
