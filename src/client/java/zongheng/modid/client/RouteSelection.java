package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Point;
import zongheng.modid.Model.View;

import java.util.*;
import java.util.function.IntPredicate;

/** Topological selections use control-point connections, never crossings in screen space. */
final class RouteSelection {
	private final RouteDraft edit;
	private final RouteLayers layers;
	private final Clip clip;

	RouteSelection(RouteDraft edit,RouteLayers layers,Clip clip) {
		this.edit=edit;
		this.layers=layers;
		this.clip=clip;
	}

	private boolean available(int i) {
		return layers.handle(i) && !layers.locked(i) && clip.contains(edit.points.get(i).pos());
	}

	private BlockPos pos(int i) { return edit.points.get(i).pos(); }
	private boolean selected(int i) { return edit.includes(i) || edit.segment && i==edit.selected+1; }

	private void requireSelection() {
		if (!available(edit.selected)) throw new IllegalArgumentException("请先选择未锁定的控制点或路段");
	}

	void filter(IntPredicate filter) {
		var matched=new BitSet();
		for (int i=0;i<edit.points.size();i++) if (available(i) && filter.test(i)) matched.set(i);
		edit.select(-1,false);
		for (int i=matched.nextSetBit(0);i>=0;i=matched.nextSetBit(i+1)) edit.toggle(i);
	}

	void level() {
		requireSelection();
		int y=pos(edit.selected).getY();
		filter(i->pos(i).getY()==y);
	}

	void invert() { filter(i->!selected(i)); }
	void stations() { filter(i->edit.points.get(i).station()); }

	private boolean adjacent(int i,int j) {
		return i!=j && (pos(i).equals(pos(j)) || Math.abs(i-j)==1 && layers.leg(Math.min(i,j)));
	}

	void grow(boolean more) {
		requireSelection();
		filter(i->{
			if (selected(i)==more) return more;
			for (int j=0;j<edit.points.size();j++)
				if (available(j) && selected(j)==more && adjacent(i,j)) return more;
			return !more;
		});
	}

	// Dijkstra over at most 256 handles. Branch anchors and coincident endpoints
	// transfer at zero cost. A missing or clipped control point is a hard boundary.
	void linked(boolean path) {
		requireSelection();
		if (path && edit.size()!=2 && !edit.segment)
			throw new IllegalArgumentException("请按 Ctrl 点选两个控制点");
		int n=edit.points.size();
		int start=edit.first(),target=edit.segment?start+1:edit.last();
		if (!available(start) || !available(target)) throw new IllegalArgumentException("请显示并解锁两端");
		var distance=new long[n];
		Arrays.fill(distance,Long.MAX_VALUE);
		var previous=new int[n];
		var visited=new BitSet();
		distance[start]=0;
		for (int step=0;step<n;step++) {
			int i=-1;
			for (int j=0;j<n;j++) if (!visited.get(j) && distance[j]!=Long.MAX_VALUE &&
					(i<0 || distance[j]<distance[i])) i=j;
			if (i<0) break;
			visited.set(i);
			if (path && i==target) break;
			for (int j=0;j<n;j++) {
				if (visited.get(j) || !available(j) || !adjacent(i,j)) continue;
				long candidate=distance[i]+RouteDraft.length(edit.points.get(i),edit.points.get(j));
				if (candidate<distance[j]) {
					previous[j]=i;
					distance[j]=candidate;
				}
			}
		}
		if (path) {
			if (!visited.get(target)) throw new IllegalArgumentException("未找到经过可见控制点的连接");
			visited.clear();
			for (int i=target;i!=start;i=previous[i]) visited.set(i);
			visited.set(start);
		}
		filter(visited::get);
	}

	private int direction(int i) {
		if (i<0 || !layers.leg(i) || !available(i) || !available(i+1) || RouteTools.elbow(edit.points,i)!=null)
			return 0;
		return Integer.signum(pos(i+1).getX()-pos(i).getX())+2*Integer.signum(pos(i+1).getZ()-pos(i).getZ());
	}

	void straight(int leg) {
		int axis=direction(leg);
		if (axis==0) throw new IllegalArgumentException("请选择可编辑的直线段");
		int left=leg,right=leg+1;
		while (direction(left-1)==axis) left--;
		while (direction(right)==axis) right++;
		interval(left,right);
	}

	private void interval(int first,int last) {
		filter(i->first<=i && i<=last);
	}

	private boolean stop(int i,boolean station,Set<BlockPos> junctions) {
		if (station) return edit.points.get(i).station();
		return junctions.contains(pos(i)) || edit.shared(i) || edit.names.containsKey(pos(i).asLong()) ||
				!edit.points.get(i).junction().isBlank();
	}

	void between(boolean station,Set<BlockPos> junctions) {
		requireSelection();
		int first=edit.leg(),last=first+1;
		if (!layers.leg(first) || !available(first) || !available(last))
			throw new IllegalArgumentException("请先选择两个可见控制点之间的路段");
		while (layers.leg(first-1) && available(first-1) && !stop(first,station,junctions)) first--;
		while (layers.leg(last) && available(last+1) && !stop(last,station,junctions)) last++;
		interval(first,last);
	}

	// Prefer the exact placement source for bridges over another track at the same X/Z.
	void structures(View view,boolean bridge) {
		if (view==null || !view.info().draft().equals(edit.snapshot()))
			throw new IllegalArgumentException("请先等待全线预览");
		var centers=view.plan().centers();
		var sources=new HashSet<String>();
		var near=new HashSet<BlockPos>();
		for (var cell:view.plan().cells()) {
			String source=Objects.requireNonNullElse(cell.source(),"");
			if (bridge?!cell.pier() && !source.contains("桥"):!source.contains("隧道")) continue;
			int tag=source.lastIndexOf("° · ");
			if (tag>=0) {
				int end=source.indexOf(" · ",tag+4);
				sources.add(source.substring(tag+4,end<0?source.length():end));
			} else near.add(cell.pos());
		}
		var selected=new BitSet();
		int from=0;
		for (int i=0;i+1<edit.points.size();i++) {
			if (edit.end(i)) { from++; continue; }
			int to=from+RouteDraft.length(edit.points.get(i),edit.points.get(i+1));
			for (int j=from;j<=to && j<centers.size();j++) {
				var p=centers.get(j);
				if (!sources.contains(p.toShortString()) && !near.contains(p) && !near.contains(p.down())) continue;
				if (layers.leg(i) && available(i) && available(i+1)) selected.set(i,i+2);
				break;
			}
			from=to;
		}
		filter(selected::get);
	}
}
