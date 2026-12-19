package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Point;
import zongheng.modid.Model.View;

import java.util.*;

import static zongheng.modid.client.ToolScreen.*;

/** Client-only visibility and edit protection. The server draft and on-site projection remain complete. */
final class RouteLayers {
	private final RouteDraft edit;
	private final Clip clip, masked=new Clip();
	boolean grid=true, surface=true, clearance, reference=true, junctions=true;
	private boolean models=true, controls=true, lines=true, stations=true;
	private final Set<List<Point>> hidden=new HashSet<>(), locked=new HashSet<>();
	private final BitSet invisible=new BitSet(), fixed=new BitSet();
	private record Local(int first,boolean station,List<Point> prefix,List<Point> suffix,int strands,
			MapCamera camera,MapCamera.State state,Clip.State clip) {
		int last(int size) { return size-suffix.size()-1; }

		boolean preservesOutside(List<Point> points) {
			int limit=last(points.size())+1;
			return limit>=first && prefix.equals(points.subList(0,first)) && suffix.equals(points.subList(limit,points.size()));
		}

		void validate(List<Point> points) {
			// A duplicate may append a new strand. Keep it outside the protected suffix, and
			// release isolation when the edit commits so the player can see the new strand.
			int n=1;
			for (int i=1;i<points.size();i++) {
				if (points.get(i).branchStart() && ++n>strands) {
					points=points.subList(0,i);
					break;
				}
			}
			if (!preservesOutside(points)) throw new IllegalArgumentException("操作会改变隔离范围外的控制点，请先退出隔离");
		}
	}
	private Local local;
	private boolean retrofit;
	private View cached;
	private int firstPoint;
	final Modeling modeling;
	private boolean dirty=true;
	private Set<BlockPos> hiddenJunctions=Set.of();

	RouteLayers(RouteDraft edit,Clip clip) {
		this.edit=edit;
		this.clip=clip;
		modeling=new Modeling(edit,this,clip);
	}

	String label(int index) {
		int n=edit.strandNumber(index);
		return edit.choices.getOrDefault("@label."+n,n==0?"主线":"支线 "+n);
	}

	int color(int index) {
		String value=edit.choices.get("@color."+edit.strandNumber(index));
		if (value!=null) {
			try { return 0xff000000 | Integer.parseInt(value,16); }
			catch (NumberFormatException ignored) {}
		}
		return 0xd46bffe0;
	}

	void customize(int index,String label,int color) {
		if (locked(index)) throw new IllegalArgumentException("请先显示并解锁线路");
		int n=edit.strandNumber(index);
		label=label.strip();
		if (label.length()>40 || label.chars().anyMatch(Character::isISOControl))
			throw new IllegalArgumentException("线路名最多 40 字，不支持控制字符");
		if (label.isEmpty()) edit.choices.remove("@label."+n);
		else edit.choices.put("@label."+n,label);
		if (color==0) edit.choices.remove("@color."+n);
		else edit.choices.put("@color."+n,Integer.toHexString(color & 0xffffff));
		edit.snapshot().presets();
	}

	boolean model() { return models; }
	boolean filtered() { return local!=null || !invisible.isEmpty() || !stations || !junctions; }
	boolean isolated() { return local!=null; }
	boolean references() { return reference && local==null; }
	boolean lines() { return lines && (local==null || !local.station); }
	boolean junction(BlockPos p) { return junctions && controls && !hiddenJunctions.contains(p) && clip.contains(p); }

	private boolean visible(int i) {
		return i>=0 && i<edit.points.size() && !invisible.get(i) &&
			(local==null || i>=local.first && i<=local.last(edit.points.size()));
	}

	boolean handle(int i) {
		return controls && visible(i) && (stations || !edit.points.get(i).station());
	}

	boolean leg(int i) {
		return lines() && visible(i) && visible(i+1) && !edit.end(i);
	}

	boolean locked(int i) {
		return !visible(i) || fixed.get(i);
	}

	void selectAll() {
		edit.select(-1,false);
		for (int i=0;i<edit.points.size();i++)
			if (!locked(i) && handle(i) && clip.contains(edit.points.get(i).pos())) edit.toggle(i);
	}

	private static int end(List<Point> points,int start) {
		int last=start;
		while (last+1<points.size() && !points.get(last+1).branchStart()) last++;
		return last;
	}

	private static int start(List<Point> points,int i) {
		while (i>0 && !points.get(i).branchStart()) i--;
		return i;
	}

	// Identify protected strands by their geometry. Inserting on a different strand can shift every index.
	private List<Point> strand(int i) {
		return List.copyOf(edit.points.subList(start(edit.points,i),end(edit.points,i)+1));
	}

	void toggleHidden(int index) {
		var key=strand(index);
		if (!hidden.remove(key)) hidden.add(key);
		changed();
		if (edit.selected>=0 && invisible.get(edit.selected)) edit.select(-1,false);
	}

	boolean hidden(int index) { return invisible.get(index); }
	boolean fixed(int index) { return fixed.get(index); }

	void toggleLock(int index) {
		var key=strand(index);
		if (!locked.remove(key)) locked.add(key);
		changed();
	}

	void hideSelection() {
		if (edit.selected<0) return;
		leaveLocal();
		for (int i=0;i<edit.points.size();i++) if (edit.includes(i)) hidden.add(strand(i));
		edit.select(-1,false);
		changed();
	}

	void showAll() {
		leaveLocal();
		hidden.clear();
		surface=models=lines=controls=grid=reference=stations=junctions=true;
		changed();
	}

	private static Map<String,String> rules(Draft draft) {
		var options=new HashMap<>(draft.choices());
		options.keySet().removeIf(key->key.startsWith("@segment.") || RouteDraft.decoration(key));
		return options;
	}

	// A crossing can turn a protected straight into a junction without changing
	// any of its handles. Compare incident directions, not indices or block labels.
	private record Arm(BlockPos a,BlockPos b) {
		boolean x() { return a.getX()!=b.getX(); }
		int along(BlockPos p) { return x()?p.getX():p.getZ(); }
		int exits(BlockPos p) {
			if (a.getY()!=b.getY() && !p.equals(a) && !p.equals(b)) return 0;
			if (a.getY()==b.getY() && a.getY()!=p.getY()) return 0;
			if (x()?a.getZ()!=p.getZ():a.getX()!=p.getX()) return 0;
			int low=Math.min(along(a),along(b)),high=Math.max(along(a),along(b)),at=along(p);
			if (at<low || at>high) return 0;
			return ((at>low?1:0) | (at<high?2:0)) << (x()?0:2);
		}

		void connect(Arm other,BlockPos p,Map<BlockPos,Integer> contacts) {
			if (exits(p)==0) return;
			int directions=other.exits(p);
			if (directions!=0) contacts.merge(p,directions,(u,v)->u|v);
		}

		void meet(Arm other,Map<BlockPos,Integer> contacts) {
			if (x()!=other.x() && a.getY()==b.getY() && other.a.getY()==other.b.getY()) {
				if (a.getY()==other.a.getY()) connect(other,new BlockPos(x()?other.a.getX():a.getX(),
					a.getY(),x()?a.getZ():other.a.getZ()),contacts);
			} else {
				connect(other,a,contacts);
				connect(other,b,contacts);
				connect(other,other.a,contacts);
				connect(other,other.b,contacts);
			}
		}
	}

	private static Map<BlockPos,Integer> contacts(List<Point> points,int start,int count) {
		var fixed=new ArrayList<Arm>();
		var other=new ArrayList<Arm>();
		for (int i=0;i+1<points.size();i++) {
			var a=points.get(i);
			var b=points.get(i+1);
			if (b.branchStart()) continue;
			var arms=i>=start && i<start+count-1?fixed:other;
			var corner=RouteCanvas.bend(a,b,false);
			if (!corner.equals(a.pos())) arms.add(new Arm(a.pos(),corner));
			arms.add(new Arm(corner,b.pos()));
		}
		var result=new HashMap<BlockPos,Integer>();
		for (var locked:fixed) for (var candidate:other) locked.meet(candidate,result);
		return result;
	}

	void changed() {
		dirty=true;
		invisible.clear();
		fixed.clear();
		int count=0;
		for (int i=0;i<edit.points.size();) {
			int next=end(edit.points,i)+1;
			count++;
			var strand=edit.points.subList(i,next);
			if (hidden.contains(strand)) invisible.set(i,next);
			if (locked.contains(strand)) fixed.set(i,next);
			i=next;
		}
		if (local!=null) {
			int last=local.last(edit.points.size());
			// Inserting between two isolated handles should keep both original ends in frame.
			if (count!=local.strands || !local.preservesOutside(edit.points) || last<local.first || invisible.get(local.first)
				|| start(edit.points,last)!=start(edit.points,local.first)
				|| local.station && (last!=local.first || !edit.points.get(local.first).station())) leaveLocal();
			else if (edit.selected<local.first || edit.selected>last) edit.select(last,false);
		}
	}

	void validate(Draft original,Draft next) {
		if (locked.isEmpty() && hidden.isEmpty() && local==null) return;
		var old=original.points();
		var points=next.points();
		if (local!=null) local.validate(points);
		if (!rules(original).equals(rules(next)))
			throw new IllegalArgumentException("全局策略和变体会改变所有线路，请先退出隔离、显示并解锁");
		var renamed=new HashSet<>(original.names().keySet());
		renamed.addAll(next.names().keySet());
		renamed.removeIf(key->Objects.equals(original.names().get(key),next.names().get(key)));
		if (retrofit) validateRetrofit(original,next,renamed);
		for (int i=0;i<old.size();) {
			int after=end(old,i)+1;
			var previous=old.subList(i,after);
			if (locked.contains(previous) || hidden.contains(previous) ||
					local!=null && (after<=local.first || i>local.last(old.size()))) {
				int found=-1;
				for (int j=0;j<points.size();) {
					int nextStart=end(points,j)+1;
					if (previous.equals(points.subList(j,nextStart))) { found=j; break; }
					j=nextStart;
				}
				if (found<0) throw new IllegalArgumentException("操作会改变隐藏或锁定的线路，请先显示并解锁");
				if ((locked.contains(previous) || hidden.contains(previous)) &&
						!contacts(old,i,previous.size()).equals(contacts(points,found,previous.size())))
					throw new IllegalArgumentException("操作会改变隐藏或锁定线路的接入方向，请先显示并解锁");
				if (original.width()!=next.width()) throw new IllegalArgumentException("切换道路类型前请先显示并解锁所有线路");
				for (int k=0;k+1<previous.size();k++) {
					for (long at:renamed) if (RouteDraft.along(BlockPos.fromLong(at),previous.get(k),previous.get(k+1)))
						throw new IllegalArgumentException("请先显示并解锁路口所在的线路");
					if (!original.segment(i+k).equals(next.segment(found+k)))
						throw new IllegalArgumentException("操作会更改隐藏或锁定线路的套装");
				}
			}
			i=after;
		}
	}

	private void validateRetrofit(Draft before,Draft next,Set<Long> renamed) {
		int start=local.first,oldEnd=local.last(before.points().size()),end=local.last(next.points().size());
		if (end<=start || !local.preservesOutside(next.points())
				|| before.width()!=next.width() || !before.preset().equals(next.preset()))
			throw new IllegalArgumentException("局部改造不能修改全线规格或越过范围");
		Point entry=before.points().get(start),changed=next.points().get(start);
		if (!entry.pos().equals(changed.pos()) || entry.station()!=changed.station() || entry.branchStart()!=changed.branchStart()
				|| !Objects.equals(entry.junction(),changed.junction()) || !before.points().get(oldEnd).equals(next.points().get(end)))
			throw new IllegalArgumentException("请保留改造两端接缝，在中间插点或局部绕行");
		for (int i=start+1;i<=end;i++) if (next.points().get(i).branchStart())
			throw new IllegalArgumentException("请先退出局部改造再新建支线");
		for (int i=0;i+1<before.points().size();i++) {
			if (i>=start && i<oldEnd || before.points().get(i+1).branchStart()) continue;
			if (!before.segment(i).equals(next.segment(i<start?i:i+end-oldEnd)))
				throw new IllegalArgumentException("操作会更改范围外的套装");
			for (long at:renamed) if (RouteDraft.along(BlockPos.fromLong(at),before.points().get(i),before.points().get(i+1)))
				throw new IllegalArgumentException("操作会更改范围外的路口名");
		}
	}

	void reset() {
		modeling.reset();
		leaveLocal();
		hidden.clear();
		locked.clear();
		models=controls=lines=stations=junctions=reference=grid=true;
		cached=null;
		hiddenJunctions=Set.of();
		masked.hide(Set.of());
		changed();
	}

	void isolate(ToolScreen screen,MapCamera cam) {
		if (local!=null) {
			leaveLocal();
			screen.toast("已恢复隔离前的视角和剖面");
			return;
		}
		int i=edit.selected;
		if (i<0 || invisible.get(i)) { screen.toast("请先选择路段、车站或支线"); return; }
		boolean station=edit.size()==1 && !edit.segment && edit.points.get(i).station();
		int first=i,last=i;
		if (edit.size()>1) {
			if (!edit.continuous() || start(edit.points,edit.first())!=start(edit.points,edit.last())) {
				screen.toast("请选择同一条线路上的连续控制点");
				return;
			}
			first=edit.first(); last=edit.last();
		} else if (edit.segment && !edit.end(i)) last++;
		else if (!station) {
			first=start(edit.points,i);
			last=end(edit.points,i);
		}
		enterLocal(cam,first,last,station);
		screen.toast("隔离"+(station?"车站":last==first+1?"选段":"线路")+" · 按 / 恢复");
	}

	void enterRetrofit(MapCamera cam,int first,int last) {
		enterLocal(cam,first,last,false);
		retrofit=true;
	}

	void enterLocal(MapCamera cam,int first,int last,boolean station) {
		retrofit=false;
		cam.finishTransition();
		int strands=1;
		for (var p:edit.points) if (p.branchStart()) strands++;
		local=new Local(first,station,List.copyOf(edit.points.subList(0,first)),
			List.copyOf(edit.points.subList(last+1,edit.points.size())),strands,cam,cam.snapshot(),clip.snapshot());
		clip.reset();
		var bounds=new ArrayList<BlockPos>();
		int margin=station?10:4;
		for (var point:edit.points.subList(first,last+1)) {
			bounds.add(point.pos().add(-margin,-margin,-margin));
			bounds.add(point.pos().add(margin,margin,margin));
		}
		cam.fit(bounds);
		dirty=true;
	}

	void leaveLocal() {
		if (local==null) return;
		local.camera.restore(local.state);
		clip.restore(local.clip);
		local=null;
		retrofit=false;
		dirty=true;
	}

	void rows(ToolScreen screen,MapCamera cam) {
		screen.label("图层 · 仅当前规划图",TEAL);
		screen.row(isolated()?"退出隔离   /":"隔离所选   /",isolated(),()->isolate(screen,cam));
		screen.pair(flag("地表",surface),()->surface=!surface,flag("模型",models),()->models=!models);
		screen.pair(flag("线路",lines),()->lines=!lines,flag("参考线",reference),()->reference=!reference);
		screen.pair(flag("控制点",controls),()->controls=!controls,flag("网格",grid),()->grid=!grid);
		screen.pair(flag("车站",stations),()->{stations=!stations;dirty=true;},
			flag("道岔",junctions),()->{junctions=!junctions;dirty=true;});
		screen.pair(flag("净空",clearance),()->clearance=!clearance,"全部显示",this::showAll);
		for (int i=0,n=0;i<edit.points.size();n++) {
			int index=i,last=end(edit.points,i);
			screen.label(label(i)+" · "+(i+1)+"–"+(last+1),fixed.get(i)?GOLD:invisible.get(i)?MUTED:color(i));
			screen.pair(invisible.get(i)?"显示":"隐藏",()->toggleHidden(index),
				fixed.get(i)?"解锁":"锁定",()->toggleLock(index));
			i=last+1;
		}
	}

	private static String flag(String name,boolean enabled) { return name+(enabled?" 开":" 关"); }

	Clip modelClip() {
		masked.restore(clip.snapshot());
		return masked;
	}

	void prepare(View view) {
		prepare(view,0);
	}

	void prepare(View view,int first) {
		if (!dirty && cached==view && firstPoint==first) return;
		firstPoint=first;
		cached=view;
		dirty=false;
		hiddenJunctions=Set.of();
		if (view==null || local==null && invisible.isEmpty() && stations && junctions) {
			masked.hide(Set.of());
			return;
		}
		var excluded=new HashSet<BlockPos>();
		var plan=view.plan();
		var points=view.info().draft().points();
		var centers=plan.centers();
		var ownership=new HashMap<BlockPos,Boolean>();
		int from=0;
		for (int i=0;i+1<points.size();i++) {
			if (points.get(i+1).branchStart()) { from++; continue; }
			int to=from+RouteDraft.length(points.get(i),points.get(i+1));
			boolean keep=visible(first+i) && visible(first+i+1);
			for (int p=from;p<=to && p<centers.size();p++)
				ownership.merge(centers.get(p),keep,Boolean::logicalOr);
			from=to;
		}
		var machines=new HashSet<>(plan.junctions());
		var platforms=new HashSet<BlockPos>();
		for (var point:points) if (point.station()) platforms.add(point.pos());
		var station=local!=null && local.station?edit.points.get(local.first).pos():null;
		var machineHidden=new HashSet<BlockPos>();
		for (var p:machines) if (!junctions || station!=null || !ownership.getOrDefault(p,true)) machineHidden.add(p);
		hiddenJunctions=machineHidden;
		if (station==null && invisible.isEmpty() && local==null && machineHidden.isEmpty() && (stations || platforms.isEmpty())) {
			masked.hide(Set.of());
			return;
		}
		// Keep a machine or a bridge together even if its far side is nearer another line.
		// Cells from one template share a placement source including its world anchor.
		var anchors=new HashMap<String,BlockPos>();
		boolean separate=!invisible.isEmpty() || local!=null && !local.station;
		if (separate) for (var p:ownership.keySet()) anchors.put(p.toShortString(),p);
		for (var p:machines) anchors.put(p.toShortString(),p);
		for (var p:platforms) anchors.put(p.toShortString(),p);
		var sources=new HashMap<String,Boolean>();
		var index=separate?Nearest.build(ownership):null;
		for (var cell:plan.cells()) {
			var p=cell.pos();
			Boolean keep=sources.get(cell.source());
			if (keep==null) {
				String source=cell.source();
				int at=source==null?-1:source.lastIndexOf("° · ");
				BlockPos anchor=null;
				if (at>=0) {
					String tail=source.substring(at+4);
					int dot=tail.indexOf(" · ");
					anchor=anchors.get(dot<0?tail:tail.substring(0,dot));
				}
				if (station!=null) keep=station.equals(anchor);
				else if (anchor!=null && (platforms.contains(anchor) || machines.contains(anchor)))
					keep=ownership.getOrDefault(anchor,true) && !machineHidden.contains(anchor)
						&& (stations || !platforms.contains(anchor));
				else if (anchor!=null && cell.pier()) keep=ownership.getOrDefault(anchor,true);
				else keep=index==null || index.kept(p);
				if (at>=0 && (!separate || anchor!=null &&
						(platforms.contains(anchor) || machines.contains(anchor)))) sources.put(source,keep);
			}
			if (!keep) excluded.add(p);
		}
		masked.hide(excluded);
	}

	/** A balanced spatial index avoids scanning thousands of center positions for each blueprint cell. */
	private record Nearest(BlockPos pos,boolean show,int axis,Nearest left,Nearest right) {
		static Nearest build(Map<BlockPos,Boolean> centers) {
			return build(new ArrayList<>(centers.keySet()),centers);
		}

		private static Nearest build(List<BlockPos> points,Map<BlockPos,Boolean> centers) {
			if (points.isEmpty()) return null;
			int best=0,width=-1;
			for (int i=0;i<3;i++) {
				int lo=Integer.MAX_VALUE,hi=Integer.MIN_VALUE;
				for (BlockPos p:points) {
					int n=component(p,i);
					lo=Math.min(lo,n); hi=Math.max(hi,n);
				}
				if (hi-lo>width) { best=i; width=hi-lo; }
			}
			int axis=best,mid=points.size()/2;
			points.sort(Comparator.comparingInt(p->component(p,axis)));
			var p=points.get(mid);
			return new Nearest(p,centers.get(p),axis,build(points.subList(0,mid),centers),
				build(points.subList(mid+1,points.size()),centers));
		}

		private static int component(BlockPos p,int i) { return i==0?p.getX():i==1?p.getY():p.getZ(); }

		boolean kept(BlockPos p) { return (nearest(p,Long.MAX_VALUE)&1)==0; }

		// Encode the visibility tie-break in the low bit to keep shared junctions visible.
		private long nearest(BlockPos p,long distance) {
			long x=p.getX()-pos.getX(),y=p.getY()-pos.getY(),z=p.getZ()-pos.getZ();
			distance=Math.min(distance,2*(x*x+y*y+z*z)+(show?0:1));
			long d=component(p,axis)-component(pos,axis);
			Nearest close=d<0?left:right,far=d<0?right:left;
			if (close!=null) distance=close.nearest(p,distance);
			if (far!=null && 2*d*d<distance) distance=far.nearest(p,distance);
			return distance;
		}
	}
}
