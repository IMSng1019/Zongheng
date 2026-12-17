package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Point;

import java.util.*;
import java.util.function.Predicate;

/** Mutable client edit session. History stores whole immutable drafts, including leg presets. */
final class RouteDraft {
	private static final String SEGMENT="@segment.";
	private final Deque<Draft> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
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
		load(draft);
		undo.clear();
		redo.clear();
	}

	private void load(Draft d) {
		route=d.title();
		preset=d.preset();
		gauge=d.width();
		points.clear();
		for (Point p:d.points()) points.add(new Point(p.pos(),p.station(),p.xFirst(),Objects.requireNonNullElse(p.junction(),"")));
		names.clear();
		names.putAll(d.names());
		choices.clear();
		choices.putAll(d.choices());
		select(points.size()-1,false);
	}

	boolean changed(Draft previous) {
		if (previous.equals(snapshot())) return false;
		redo.clear();
		undo.push(previous);
		if (undo.size()>80) undo.removeLast();
		return true;
	}

	boolean restore(boolean forward) {
		var from=forward?redo:undo;
		if (from.isEmpty()) return false;
		(forward?undo:redo).push(snapshot());
		load(from.pop());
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
		if (segment && selected+1<points.size()) target.put(selected+1,points.get(selected+1).pos().withY(y));
		place(target,valid);
	}

	void move(int i,BlockPos to,Predicate<BlockPos> valid) {
		place(Map.of(i,to),valid);
	}

	private void place(Map<Integer,BlockPos> next,Predicate<BlockPos> valid) {
		for (BlockPos p:next.values())
			if (!valid.test(p)) throw new IllegalArgumentException("坐标越过世界边界或高度限制");
		for (int i:next.keySet()) {
			var p=points.get(i);
			if (!p.junction().isEmpty()) names.remove(p.pos().asLong());
		}
		next.forEach((i,to)->{
			Point p=points.get(i);
			if (!p.junction().isEmpty()) names.put(to.asLong(),p.junction().strip());
			points.set(i,new Point(to,p.station(),p.xFirst(),p.junction()));
		});
	}

	static int length(Point from,Point to) {
		return Math.abs(from.pos().getX()-to.pos().getX())+Math.abs(from.pos().getZ()-to.pos().getZ());
	}

	int leg() { return selected<0?-1:Math.min(selected,points.size()-2); }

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
			next.keySet().removeIf(key->!key.startsWith(SEGMENT) && !key.equals("@strategy"));
		}
		var presets=new HashSet<>(Set.of(base));
		next.forEach((key,value)->{ if (key.startsWith(SEGMENT)) presets.add(value); });
		if (presets.size()>8) throw new IllegalArgumentException("每项工程最多混用 8 种套装");
		preset=base;
		choices.clear();
		choices.putAll(next);
	}

	void clearLegs() {
		choices.keySet().removeIf(key->key.startsWith(SEGMENT));
	}

	// Splitting a leg preserves its override on both halves. New endpoints use the base preset.
	void insert(BlockPos pos,int at) {
		boolean xFirst=at==0 || points.get(at-1).xFirst();
		for (int i=points.size()-2;i>=at;i--) shift(i,i+1);
		if (at>0 && at<points.size() && choices.containsKey(SEGMENT+(at-1)))
			choices.put(SEGMENT+at,choices.get(SEGMENT+(at-1)));
		points.add(at,new Point(pos,false,xFirst,""));
		select(at,false);
	}

	private void shift(int from,int to) {
		String id=choices.remove(SEGMENT+from);
		if (id!=null) choices.put(SEGMENT+to,id);
	}

	void delete() {
		if (group.isEmpty()) return;
		int first=group.first();
		for (int i:group.descendingSet()) {
			int last=points.size()-1;
			if (last>0) choices.remove(SEGMENT+Math.min(i,last-1));
			for (int j=i+1;j<last;j++) shift(j,j-1);
			names.remove(points.remove(i).pos().asLong());
		}
		select(Math.min(first,points.size()-1),false);
	}
}
