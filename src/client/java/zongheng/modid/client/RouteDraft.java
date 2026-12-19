package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Point;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Mutable client edit session. History stores whole immutable drafts, including leg presets. */
final class RouteDraft {
	private static final String SEGMENT="@segment.";
	private record Entry(Draft draft,int selected,boolean segment,Set<Integer> group) {}
	private final Deque<Entry> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
	private Entry pending;
	final List<Point> points=new ArrayList<>();
	final Map<Long,String> names=new HashMap<>();
	final Map<String,String> choices=new HashMap<>();
	private final NavigableSet<Integer> group=new TreeSet<>();
	int selected=-1, gauge;
	boolean segment;
	String route="新线路", preset="default";

	Draft snapshot() {
		return new Draft(route,preset,gauge,List.copyOf(points),Map.copyOf(choices),Map.copyOf(names));
	}

	void reset(Draft draft) {
		pending=null;
		load(draft);
		undo.clear();
		redo.clear();
	}

	void load(Draft d) {
		route=d.title();
		preset=d.preset();
		gauge=d.width();
		points.clear();
		for (Point p:d.points()) points.add(new Point(p.pos(),p.station(),p.xFirst(),Objects.requireNonNullElse(p.junction(),""),p.branchStart()));
		names.clear();
		names.putAll(d.names());
		choices.clear();
		choices.putAll(d.choices());
		select(points.size()-1,false);
	}

	/** Publish a checked tool preview without replacing this session's history. */
	void applyPreview(RouteDraft preview) {
		load(preview.snapshot());
		select(preview.selected,preview.segment);
		group.addAll(preview.group);
	}

	// Mouse drags can publish dozens of intermediate drafts. Only mouse-down creates an entry.
	void remember(Draft before) {
		pending=new Entry(before,selected,segment,Set.copyOf(group));
	}

	private void restore(Entry entry) {
		load(entry.draft);
		select(entry.selected,entry.segment);
		group.addAll(entry.group);
	}

	void rollback(Draft before) {
		if (pending!=null && pending.draft==before) restore(pending);
		else load(before);
		pending=null;
	}

	boolean changed(Draft previous) {
		var entry=pending;
		pending=null;
		if (previous.equals(snapshot())) return false;
		redo.clear();
		undo.push(entry!=null && entry.draft==previous?entry:new Entry(previous,previous.points().size()-1,false,Set.of()));
		if (undo.size()>80) undo.removeLast();
		return true;
	}

	boolean restore(boolean forward) {
		return restore(forward,(current,next)->{});
	}

	boolean restore(boolean forward,BiConsumer<Draft,Draft> validate) {
		var from=forward?redo:undo;
		if (from.isEmpty()) return false;
		var current=snapshot();
		// A layer lock applied after an edit must not consume the pending history entry.
		validate.accept(current,from.peek().draft);
		pending=null;
		(forward?undo:redo).push(new Entry(current,selected,segment,Set.copyOf(group)));
		restore(from.pop());
		return true;
	}

	void select(int index,boolean leg) {
		group.clear();
		selected=index;
		segment=leg;
		if (index>=0) group.add(index);
	}

	boolean includes(int index) { return group.contains(index); }
	int size() { return group.size(); }
	int first() { return group.first(); }
	int last() { return group.last(); }
	boolean continuous() { return !group.isEmpty() && last()-first()+1==size(); }
	boolean end(int i) { return i+1>=points.size() || points.get(i+1).branchStart(); }

	boolean shared(int index) {
		if (index<0 || index>=points.size()) return false;
		var pos=points.get(index).pos();
		for (int i=0;i<points.size();i++) if (i!=index && points.get(i).pos().equals(pos)) return true;
		return false;
	}

	int owner(int i) {
		if (points.get(i).branchStart())
			for (int j=0;j<i;j++) if (points.get(j).pos().equals(points.get(i).pos())) return j;
		return i;
	}

	void selectBranch(int i) {
		while (i>0 && !points.get(i).branchStart()) i--;
		select(i,false);
		while (!end(i)) group.add(++i);
	}

	void toggle(int index) {
		segment=false;
		if (group.add(index)) selected=index;
		else {
			group.remove(index);
			if (selected==index) selected=group.isEmpty() ? -1 : group.last();
		}
	}

	void selectAll() {
		if (selected<0 && !points.isEmpty()) selected=0;
		segment=false;
		for (int i=0;i<points.size();i++) group.add(i);
	}

	/** Validate the entire move before changing any point or position-indexed junction label. */
	void translate(BlockPos delta,Predicate<BlockPos> valid) {
		Map<Integer,BlockPos> next=new LinkedHashMap<>();
		for (int i:group) next.put(i,points.get(i).pos().add(delta));
		place(next,valid);
	}

	void height(int y,Predicate<BlockPos> valid) {
		if (selected<0) return;
		if (size()>1) {
			translate(new BlockPos(0,y-points.get(selected).pos().getY(),0),valid);
			return;
		}
		var target=new HashMap<Integer,BlockPos>();
		target.put(selected,points.get(selected).pos().withY(y));
		if (segment && !end(selected)) target.put(selected+1,points.get(selected+1).pos().withY(y));
		place(target,valid);
	}

	void move(int i,BlockPos to,Predicate<BlockPos> valid) {
		place(Map.of(i,to),valid);
	}

	private void place(Map<Integer,BlockPos> next,Predicate<BlockPos> valid) {
		var destinations=new HashMap<BlockPos,BlockPos>();
		for (int i=0;i<points.size();i++) {
			var from=points.get(i).pos();
			var to=next.getOrDefault(i,from);
			var previous=destinations.putIfAbsent(from,to);
			if (previous!=null && !previous.equals(to))
				throw new IllegalArgumentException("分支接点已锁定，请一起选中相连的点");
		}
		for (BlockPos p:next.values())
			if (!valid.test(p)) throw new IllegalArgumentException("坐标越过世界边界或高度限制");
		// Build a fresh map so translating one label onto another label's old position
		// works regardless of iteration order. A shared endpoint only moves once.
		var labels=new HashMap<Long,String>();
		for (var entry:names.entrySet()) {
			var from=BlockPos.fromLong(entry.getKey());
			var to=destinations.get(from);
			if (to==null) to=translatedLabel(from,destinations);
			if (!from.equals(to) && !valid.test(to)) throw new IllegalArgumentException("路口超出世界边界或高度范围");
			label(labels,to,entry.getValue());
		}
		for (var point:points) if (!point.junction().isEmpty())
			label(labels,destinations.get(point.pos()),point.junction().strip());
		var candidate=new ArrayList<>(points);
		next.forEach((i,to)->{
			Point p=points.get(i);
			candidate.set(i,new Point(to,p.station(),p.xFirst(),p.junction(),p.branchStart()));
		});
		checkEdited(points,candidate,labels);
		names.clear();
		names.putAll(labels);
		points.clear();
		points.addAll(candidate);
	}

	// A surveyed junction may be inside a span without its own control point.
	// Move it only when every incident span participates in the same translation.
	private BlockPos translatedLabel(BlockPos pos,Map<BlockPos,BlockPos> destinations) {
		BlockPos delta=null;
		for (int i=0;i+1<points.size();i++) {
			Point a=points.get(i),b=points.get(i+1);
			if (b.branchStart() || !along(pos,a,b)) continue;
			BlockPos offset=destinations.get(a.pos()).subtract(a.pos());
			if (delta!=null && !offset.equals(delta) || !offset.equals(destinations.get(b.pos()).subtract(b.pos())))
				return pos;
			delta=offset;
		}
		return delta==null?pos:pos.add(delta);
	}

	private static void label(Map<Long,String> labels,BlockPos pos,String name) {
		var previous=labels.putIfAbsent(pos.asLong(),name.strip());
		if (previous!=null && !previous.strip().equals(name.strip()))
			throw new IllegalArgumentException("移动后存在同址异名路口");
		if (labels.size()>256) throw new IllegalArgumentException("路口名超过 256 个");
	}

	static int length(Point from,Point to) {
		return Math.abs(from.pos().getX()-to.pos().getX())+Math.abs(from.pos().getZ()-to.pos().getZ());
	}

	/** Preserve every connected arm, even where two spans cross without a control point. */
	static void protectJunctions(List<Point> before,List<Point> after,Set<BlockPos> locks) {
		for (var pos:locks) {
			int required=arms(before,pos);
			if (required!=0 && (required & arms(after,pos))!=required)
				throw new IllegalArgumentException("此操作会断开路口 "+pos.toShortString()+"，请在路口外插点调整");
		}
	}

	private static int arms(List<Point> points,BlockPos pos) {
		int result=0;
		for (int i=0;i+1<points.size();i++) {
			Point a=points.get(i),b=points.get(i+1);
			if (b.branchStart()) continue;
			var corner=RouteCanvas.bend(a,b,false);
			result|=arms(a.pos(),corner,pos) | arms(corner,b.pos(),pos);
		}
		return result;
	}

	// Bits 0/1 are -X/+X, bits 2/3 are -Z/+Z. A slope can only join at a control point.
	private static int arms(BlockPos a,BlockPos b,BlockPos pos) {
		if (a.getY()==b.getY() ? a.getY()!=pos.getY() : !a.equals(pos) && !b.equals(pos)) return 0;
		boolean x=a.getX()!=b.getX();
		if (x ? pos.getZ()!=a.getZ() : pos.getX()!=a.getX()) return 0;
		int u=x?a.getX():a.getZ(),v=x?b.getX():b.getZ(),p=x?pos.getX():pos.getZ();
		int low=Math.min(u,v),high=Math.max(u,v);
		if (p<low || p>high) return 0;
		int mask=(low<p?1:0) | (p<high?2:0);
		return x?mask:mask<<2;
	}

	int leg() { return selected<0?-1:end(selected)?selected-1:selected; }

	String presetAt(int i) {
		return choices.getOrDefault(SEGMENT+i,preset);
	}

	void choosePreset(String id,boolean onlyLeg) {
		if (onlyLeg && leg()<0) throw new IllegalArgumentException("请先选中路段");
		Map<String,String> next=new HashMap<>(choices);
		String base=onlyLeg ? preset : id;
		if (onlyLeg) {
			if (id.equals(base)) next.remove(SEGMENT+leg());
			else next.put(SEGMENT+leg(),id);
		} else {
			next.keySet().removeIf(key->!key.startsWith(SEGMENT) && !key.equals("@strategy") && !decoration(key));
		}
		var presets=new HashSet<>(Set.of(base));
		next.forEach((key,value)->{ if (key.startsWith(SEGMENT)) presets.add(value); });
		if (presets.size()>8) throw new IllegalArgumentException("每项工程最多混用 8 种套装");
		preset=base;
		choices.clear();
		choices.putAll(next);
	}

	record Copy(int width,List<Point> points,List<String> presets,Map<Long,String> names) {}

	// Keep station flags, bend direction and the effective preset of every copied leg.
	// Auto-detected junctions are stored against a column along the selected route.
	Copy copy() {
		if (leg()<0) throw new IllegalArgumentException("请先选择路段或一组连续的控制点");
		if (!continuous())
			throw new IllegalArgumentException("请只选择相邻的控制点");
		int first=group.size()>1 ? group.first() : leg();
		int last=group.size()>1 ? group.last() : first+1;
		List<String> presets=new ArrayList<>();
		var junctions=new HashMap<Long,String>();
		for (int i=first;i<last;i++) {
			presets.add(presetAt(i));
			Point a=points.get(i), b=points.get(i+1);
			for (var named:names.entrySet()) {
				var p=BlockPos.fromLong(named.getKey());
				if (along(p,a,b)) junctions.put(named.getKey(),named.getValue());
			}
		}
		var slice=new ArrayList<>(points.subList(first,last+1));
		var entry=slice.get(0);
		if (entry.branchStart()) slice.set(0,new Point(entry.pos(),false,entry.xFirst(),""));
		if (slice.stream().anyMatch(Point::branchStart))
			throw new IllegalArgumentException("请只选择同一条主线或支线上的连续路段");
		return new Copy(gauge,List.copyOf(slice),List.copyOf(presets),Map.copyOf(junctions));
	}

	static boolean along(BlockPos p, Point start, Point end) {
		var a=start.pos();
		var b=end.pos();
		if (p.getX()<Math.min(a.getX(),b.getX()) || p.getX()>Math.max(a.getX(),b.getX()) ||
				p.getZ()<Math.min(a.getZ(),b.getZ()) || p.getZ()>Math.max(a.getZ(),b.getZ()) ||
				p.getY()<Math.min(a.getY(),b.getY()) || p.getY()>Math.max(a.getY(),b.getY())) return false;
		return start.xFirst() ? p.getZ()==a.getZ() || p.getX()==b.getX() : p.getX()==a.getX() || p.getZ()==b.getZ();
	}

	Draft window() {
		var slice=copy();
		var options=new HashMap<>(choices);
		options.keySet().removeIf(key->key.startsWith(SEGMENT) || decoration(key));
		copyDecoration(choices,options,strandNumber(first()),0);
		for (int i=0;i<slice.presets().size();i++) {
			var version=slice.presets().get(i);
			if (!version.equals(preset)) options.put(SEGMENT+i,version);
		}
		return new Draft(route,preset,gauge,slice.points(),Map.copyOf(options),slice.names());
	}

	/** Append as one undoable operation. Validate joins, coordinates and limits before publishing. */
	void paste(Copy copy, BlockPos origin, Predicate<BlockPos> valid) {
		if (copy==null) throw new IllegalArgumentException("请先复制路段");
		if (gauge!=copy.width()) throw new IllegalArgumentException("目标工程的道路类型或宽度与所复制路段不符");
		var delta=origin.subtract(copy.points().get(0).pos());
		var result=new ArrayList<>(points);
		var versions=new HashMap<>(choices);
		var labels=new HashMap<>(names);
		Point end=points.isEmpty()?null:points.get(points.size()-1);
		boolean join=end!=null && end.pos().equals(origin);
		if (join) result.remove(result.size()-1);
		int first=result.size();
		if (first+copy.points().size()>256) throw new IllegalArgumentException("粘贴后控制点超过 256 个");
		for (var source:copy.points()) {
			var pos=source.pos().add(delta);
			if (!valid.test(pos)) throw new IllegalArgumentException("粘贴超出世界边界或高度范围");
			boolean station=source.station();
			String junction=source.junction();
			if (join && first==result.size()) {
				if (!junction.isEmpty() && !end.junction().isEmpty() && !junction.equals(end.junction()))
					throw new IllegalArgumentException("衔接点路口名称冲突");
				if (junction.isEmpty()) junction=end.junction();
				station|=end.station();
				if (station && !junction.isEmpty()) throw new IllegalArgumentException("车站和路口不能重叠");
			}
			if (!junction.isEmpty()) label(labels,pos,junction);
			boolean anchor=join && first==result.size() && end.branchStart();
			result.add(new Point(pos,station,source.xFirst(),anchor?"":junction,anchor));
		}
		copy.names().forEach((key,name)->{
			BlockPos pos=BlockPos.fromLong(key).add(delta);
			if (!valid.test(pos)) throw new IllegalArgumentException("路口超出世界边界或高度范围");
			label(labels,pos,name);
		});
		for (int i=0;i<copy.presets().size();i++) {
			String id=copy.presets().get(i);
			if (!id.equals(preset)) versions.put(SEGMENT+(first+i),id);
		}
		Draft next=new Draft(route,preset,gauge,result,versions,labels);
		next.presets();
		next.validateBranches();
		checkEdited(points,result,labels);
		load(next);
		for (int i=first;i<points.size();i++) group.add(i);
	}

	void clearLegs() {
		choices.keySet().removeIf(key->key.startsWith(SEGMENT));
	}

	// Splitting a leg preserves its override on both halves. New endpoints use the base preset.
	void insert(BlockPos pos,int at) {
		boolean xFirst=at==0 || points.get(at-1).xFirst();
		for (int i=points.size()-2;i>=at;i--) shift(i,i+1);
		if (at>0 && !end(at-1) && choices.containsKey(SEGMENT+(at-1)))
			choices.put(SEGMENT+at,choices.get(SEGMENT+(at-1)));
		points.add(at,new Point(pos,false,xFirst,""));
		select(at,false);
	}

	private void shift(int from,int to) {
		String id=choices.remove(SEGMENT+from);
		if (id!=null) choices.put(SEGMENT+to,id);
	}

	int strandNumber(int index) {
		int n=0;
		for (int i=1;i<=index && i<points.size();i++) if (points.get(i).branchStart()) n++;
		return n;
	}

	static boolean decoration(String key) {
		return key.startsWith("@label.") || key.startsWith("@color.");
	}

	private static void copyDecoration(Map<String,String> from,Map<String,String> to,int old,int next) {
		for (var key:List.of("@label.","@color.")) {
			String value=from.get(key+old);
			if (value!=null) to.put(key+next,value);
		}
	}

	void delete() {
		if (group.isEmpty()) return;
		var remove=new TreeSet<>(group);
		for (int i=1;i<points.size();i++) if (points.get(i).branchStart()) {
			int last=i;
			while (!end(last)) last++;
			if (remove.subSet(i+1,true,last,true).size()==last-i) remove.add(i);
			else if (remove.contains(i) || remove.contains(owner(i)))
				throw new IllegalArgumentException("仍有支线连接此点，请先选中并删除对应支线");
		}
		var remaining=new ArrayList<>(points);
		for (int i:remove.descendingSet()) remaining.remove(i);
		new Draft(route,preset,gauge,remaining,choices,names).validateBranches();
		// Discard only automatic names whose third arm actually disappeared. A
		// surveyed connection to another project may never have had a local fork.
		var old=List.copyOf(points);
		var decorations=new HashMap<String,String>();
		for (int i=0,n=0,j=0;i<points.size();n++) {
			int start=i;
			while (!end(i)) i++;
			if (remove.subSet(start,true,i,true).size()<i-start+1) copyDecoration(choices,decorations,n,j++);
			i++;
		}
		choices.keySet().removeIf(RouteDraft::decoration);
		choices.putAll(decorations);
		int first=group.first();
		for (int i:remove.descendingSet()) {
			int last=points.size()-1;
			if (last>0) choices.remove(SEGMENT+(end(i)?i-1:i));
			for (int j=i+1;j<last;j++) shift(j,j-1);
			points.remove(i);
		}
		names.keySet().removeIf(key->{
			var pos=BlockPos.fromLong(key);
			if (!onRoute(pos)) return true;
			return Integer.bitCount(arms(old,pos))>=3 && Integer.bitCount(arms(points,pos))<3 &&
				points.stream().noneMatch(p->p.pos().equals(pos) && !p.junction().isEmpty());
		});
		select(Math.min(first,points.size()-1),false);
	}

	private boolean onRoute(BlockPos pos) {
		for (int i=0;i<points.size();i++) {
			if (points.get(i).pos().equals(pos)) return true;
			if (!end(i) && along(pos,points.get(i),points.get(i+1))) return true;
		}
		return false;
	}

	/** Stage a split and a new strand together. Rejection must also preserve the old selection. */
	void drawSnapped(int source,boolean branch,BlockPos elbow,BlockPos target,int targetLeg,Predicate<BlockPos> valid) {
		if (targetLeg>=0) {
			if (targetLeg>=points.size()-1 || end(targetLeg))
				throw new IllegalArgumentException("吸附路段已改变，请重新选择");
			var a=points.get(targetLeg);
			var b=points.get(targetLeg+1);
			if (!a.pos().equals(target) && !b.pos().equals(target)) {
				if (!along(target,a,b) || sameColumn(target,a.pos()) || sameColumn(target,b.pos()))
					throw new IllegalArgumentException("吸附位置不在所选路段上");
				var staged=new RouteDraft();
				staged.load(snapshot());
				staged.insert(target,targetLeg+1);
				staged.draw(source>targetLeg?source+1:source,branch,elbow,target,valid);
				load(staged.snapshot());
				select(staged.selected,false);
				return;
			}
		}
		draw(source,branch,elbow,target,valid);
	}

	private static boolean sameColumn(BlockPos a,BlockPos b) {
		return a.getX()==b.getX() && a.getZ()==b.getZ();
	}

	/** The duplicate anchor only exists once the first branch edge is drawn. */
	void draw(int source,boolean branch,BlockPos elbow,BlockPos target,Predicate<BlockPos> valid) {
		checkStroke(source,branch,elbow,target,valid);
		if (source<0) { insert(target,0); return; }
		if (branch) {
			BlockPos p=points.get(source).pos();
			source=points.size();
			points.add(new Point(p,false,true,"",true));
		}
		if (elbow!=null) insert(elbow,++source);
		insert(target,source+1);
	}

	void checkStroke(int source,boolean branch,BlockPos elbow,BlockPos target,Predicate<BlockPos> valid) {
		if (!valid.test(target) || elbow!=null && !valid.test(elbow)) throw new IllegalArgumentException("落点越界");
		if (points.size()+(branch?2:1)+(elbow==null?0:1)>256) throw new IllegalArgumentException("控制点超过 256 个");
		if (source==-1 && points.isEmpty() && !branch) return;
		if (source<0 || source>=points.size() || !branch && !end(source))
			throw new IllegalArgumentException("请从线路末端续画，或从已有控制点新建支线");
		Point start=points.get(source);
		BlockPos p=start.pos(),next=elbow==null?target:elbow;
		if (!straight(p,next) || elbow!=null && (!straight(elbow,target)
				|| (p.getX()==next.getX())==(elbow.getX()==target.getX())))
			throw new IllegalArgumentException("请沿 X 或 Z 方向选择下一格");
		if (branch && (start.station() || points.size()<2)) throw new IllegalArgumentException("请从已有线路的非车站控制点分支");
		checkArm(p,next);
		if (elbow!=null) checkArm(elbow,target);
	}

	// Compare the entire proposed arm with both parts of each legacy elbow. A
	// single point of contact is allowed. Retracing even part of a track is not.
	private void checkArm(BlockPos from,BlockPos to) {
		checkArm(from,to,-1);
	}

	private void checkArm(BlockPos from,BlockPos to,int skip) {
		boolean x=from.getX()!=to.getX();
		for (int i=0;i+1<points.size();i++) {
			if (i==skip) continue;
			Point a=points.get(i),b=points.get(i+1);
			if (b.branchStart()) continue;
			BlockPos turn=RouteCanvas.bend(a,b,false);
			BlockPos exit=turn.equals(a.pos())?b.pos():turn;
			if (turnsAtStation(a,exit,from,to,x) || turnsAtStation(b,turn,from,to,x))
				throw new IllegalArgumentException("站区必须保持直线");
			if (overlap(from,to,a.pos(),turn,x) || overlap(from,to,turn,b.pos(),x))
				throw new IllegalArgumentException("此方向已有线路，请换方向或切换折线顺序");
		}
	}

	static void checkEdited(List<Point> before,List<Point> after,Map<Long,String> names) {
		var work=new RouteDraft();
		work.points.addAll(after);
		work.names.putAll(names);
		work.checkGeometry(before);
	}

	/** Check only edited legs so unrelated pre-existing issues don't block a repair. */
	void checkGeometry(List<Point> before) {
		for (int i=0;i+1<points.size();i++) {
			Point a=points.get(i),b=points.get(i+1);
			if (b.branchStart() || i+1<before.size() && a.equals(before.get(i)) && b.equals(before.get(i+1))) continue;
			if (sameColumn(a.pos(),b.pos())) throw new IllegalArgumentException("控制点重合或垂直，请留出坡道距离");
			BlockPos bend=RouteCanvas.bend(a,b,false);
			if (!a.pos().equals(bend)) checkArm(a.pos(),bend,i);
			checkArm(bend,b.pos(),i);
			for (Point p:List.of(a,b)) if (p.station()) {
				int directions=arms(points,p.pos());
				if ((directions&3)!=0 && (directions&12)!=0 || names.containsKey(p.pos().asLong()))
					throw new IllegalArgumentException("站区必须保持直线且不能与路口重叠");
			}
		}
	}

	private static boolean turnsAtStation(Point point,BlockPos adjacent,BlockPos from,BlockPos to,boolean x) {
		return point.station() && arms(from,to,point.pos())!=0
			&& x!=(adjacent.getX()!=point.pos().getX());
	}

	private static boolean overlap(BlockPos from,BlockPos to,BlockPos a,BlockPos b,boolean x) {
		if (x ? a.getZ()!=from.getZ() || b.getZ()!=from.getZ() : a.getX()!=from.getX() || b.getX()!=from.getX())
			return false;
		int u=x?from.getX():from.getZ(),v=x?to.getX():to.getZ();
		int l=x?a.getX():a.getZ(),r=x?b.getX():b.getZ();
		if (Math.max(Math.min(u,v),Math.min(l,r))>=Math.min(Math.max(u,v),Math.max(l,r))) return false;
		// Distinct levels are independent. For slopes only a common endpoint is
		// certain on the client; the surveyed profile is checked by the server.
		return from.equals(a) || from.equals(b) || to.equals(a) || to.equals(b)
			|| from.getY()==to.getY() && a.getY()==b.getY() && from.getY()==a.getY();
	}

	private static boolean straight(BlockPos a,BlockPos b) {
		return (a.getX()==b.getX()) != (a.getZ()==b.getZ());
	}

	void detour(int first,int last,BlockPos delta,Predicate<BlockPos> valid) {
		var result=Orthogonal.detour(points,first,last,delta);
		if (result.size()==points.size()) return;
		if (result.size()>256 || result.stream().anyMatch(p->!valid.test(p.pos())))
			throw new IllegalArgumentException("绕行超出边界或控制点上限");
		insert(result.get(last+1).pos(),last);
		insert(result.get(first+1).pos(),first+1);
		points.clear();
		points.addAll(result);
		select(first+1,true);
	}
}
