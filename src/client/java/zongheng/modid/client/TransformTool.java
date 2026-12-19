package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Point;
import zongheng.modid.client.RouteTools.Axis;

import java.util.*;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

import static zongheng.modid.client.ToolScreen.*;

/** Modal G / Shift+D. Only the ghost changes until Editor commits the entire gesture. */
final class TransformTool {
	private Draft base;
	private RouteDraft preview;
	private RouteDraft.Copy copy;
	private Predicate<BlockPos> valid;
	private IntPredicate editable;
	private Set<BlockPos> locks;
	private final Set<Integer> selection=new TreeSet<>();
	private int selected,anchor,join;
	private boolean segment;
	private double startX,startY;
	private Axis axis;
	private String number="",error="";
	private BlockPos mouse,delta;

	void begin(RouteDraft edit,boolean duplicate,double mx,double my,Set<BlockPos> locks,
			Predicate<BlockPos> valid,IntPredicate editable) {
		cancel();
		if (edit.size()==0 || edit.selected<0) throw new IllegalArgumentException("请先选中控制点或路段");
		copy=duplicate?edit.copy():null;
		selected=edit.selected;
		segment=edit.segment;
		anchor=duplicate?(edit.size()==1?edit.leg():edit.first()):selected;
		selection.clear();
		for (int i=0;i<edit.points.size();i++)
			if (duplicate?i>=anchor && i<anchor+copy.points().size():edit.includes(i) || segment && i==selected+1)
				selection.add(i);
		for (int i:selection) checkLayer(editable,i);
		this.locks=Set.copyOf(locks);
		this.valid=valid;
		this.editable=editable;
		base=edit.snapshot();
		startX=mx;
		startY=my;
		axis=Axis.PLANE;
		number="";
		mouse=BlockPos.ORIGIN;
		update();
	}

	private static void checkLayer(IntPredicate editable,int index) {
		if (!editable.test(index)) throw new IllegalArgumentException("涉及隐藏或锁定的图层");
	}

	boolean active() { return base!=null; }
	BlockPos offset() { return delta; }
	boolean duplicating() { return copy!=null; }
	void absolute(BlockPos offset) {
		number="";
		mouse=offset;
		update();
	}
	boolean invalid() { return !error.isEmpty(); }

	void cancel() {
		base=null;
		preview=null;
		copy=null;
	}

	void key(int key,boolean shift) {
		if (!active()) return;
		switch (key) {
			case GLFW.GLFW_KEY_X -> axis=Axis.X;
			case GLFW.GLFW_KEY_Y -> {
				axis=shift?Axis.PLANE:Axis.Y;
				if (shift) number="";
			}
			case GLFW.GLFW_KEY_Z -> axis=Axis.Z;
			case GLFW.GLFW_KEY_BACKSPACE -> {
				if (!number.isEmpty()) number=number.substring(0,number.length()-1);
			}
			case GLFW.GLFW_KEY_DELETE -> number="";
			case GLFW.GLFW_KEY_MINUS,GLFW.GLFW_KEY_KP_SUBTRACT ->
				number=number.startsWith("-")?number.substring(1):"-"+number;
			case GLFW.GLFW_KEY_KP_ADD,GLFW.GLFW_KEY_EQUAL -> {
				if (number.startsWith("-")) number=number.substring(1);
			}
			default -> {
				int digit=key>=GLFW.GLFW_KEY_KP_0 && key<=GLFW.GLFW_KEY_KP_9
					?key-GLFW.GLFW_KEY_KP_0:key-GLFW.GLFW_KEY_0;
				if (digit<0 || digit>9) return;
				if (number.length()<11) number+=digit;
			}
		}
		update();
	}

	void pointer(RouteTools tools,double mx,double my) {
		if (!active() || !number.isEmpty()) return;
		var p=base.points().get(anchor).pos();
		var next=tools.displacement(axis,mx-startX,my-startY,p);
		if (!next.equals(mouse)) {
			mouse=next;
			update();
		}
	}

	private void update() {
		preview=null;
		join=-1;
		error="";
		delta=mouse;
		try {
			if (!number.isEmpty()) {
				if (axis==Axis.PLANE) throw new IllegalArgumentException("请按 X、Y 或 Z 指定方向");
				if (number.equals("-")) throw new IllegalArgumentException("请输入格数");
				delta=RouteTools.vector(axis,Integer.parseInt(number));
			}
			if (Math.abs((long)delta.getX())>60000000 || Math.abs((long)delta.getZ())>60000000 ||
					Math.abs((long)delta.getY())>4095) throw new IllegalArgumentException("偏移过大");
			if (delta.equals(BlockPos.ORIGIN)) {
				if (copy!=null) throw new IllegalArgumentException("请移开副本");
				return;
			}
			var work=copy==null?move():duplicate();
			var result=work.snapshot();
			result.validateBranches();
			result.presets();
			protectConnections(result.points());
			RouteDraft.protectJunctions(base.points(),work.points,locks);
			preview=work;
		} catch (NumberFormatException tooBig) {
			error="偏移过大";
		} catch (IllegalArgumentException rejected) {
			error=rejected.getMessage();
		}
	}

	private void protectConnections(List<Point> next) {
		// An unchanged protected point can still gain a connection when another
		// strand moves onto it or when the far end of a copy lands on it.
		var protectedPoints=new HashSet<BlockPos>();
		for (int i=0;i<base.points().size();i++)
			if (!editable.test(i)) protectedPoints.add(base.points().get(i).pos());
		if (protectedPoints.isEmpty()) return;
		for (int i=0;i<next.size();i++) {
			var p=next.get(i).pos();
			if (i<base.points().size() && p.equals(base.points().get(i).pos())) continue;
			if (protectedPoints.contains(p)) throw new IllegalArgumentException("不能接入隐藏或锁定的线路");
		}
	}

	private RouteDraft move() {
		var moved=Orthogonal.transform(base.points(),selection,delta);
		var work=new RouteDraft();
		work.load(base);
		for (int i=0;i<moved.size();i++) {
			BlockPos from=base.points().get(i).pos(),to=moved.get(i).pos();
			if (from.equals(to)) continue;
			checkLayer(editable,i);
			if (locks.contains(from)) throw new IllegalArgumentException("路口已锁定");
			if (!valid.test(to)) throw new IllegalArgumentException("超出世界边界或高度范围");
			work.points.set(i,moved.get(i));
		}
		work.checkGeometry(base.points());
		work.select(selected,segment);
		if (!segment) for (int i:selection) if (i!=selected) work.toggle(i);
		work.selected=selected;
		return work;
	}

	// Every strand must start at an existing point. Prefer an exact match, then
	// try the selected endpoints only. Never silently connect to a remote terminus.
	private RouteDraft duplicate() {
		int last=anchor+copy.points().size()-1;
		for (int index:new int[]{anchor,last}) {
			BlockPos origin=base.points().get(index).pos().add(delta);
			int match=-1;
			for (int i=0;i<base.points().size();i++) if (base.points().get(i).pos().equals(origin)) {
				checkLayer(editable,i);
				if (match<0 || i==base.points().size()-1) match=i;
			}
			if (match>=0) return attach(origin,match,true,index==anchor?copy:reverse());
		}
		IllegalArgumentException reason=null;
		for (int index:new int[]{anchor,last}) {
			var p=base.points().get(index).pos();
			BlockPos origin=p.add(delta);
			if (p.getX()==origin.getX() && p.getZ()==origin.getZ()) continue;
			var slice=index==anchor?copy:reverse();
			boolean diagonal=p.getX()!=origin.getX() && p.getZ()!=origin.getZ();
			for (int k=0;k<(diagonal?2:1);k++) {
				try { return attach(origin,index,k==0,slice); }
				catch (IllegalArgumentException blocked) { if (reason==null) reason=blocked; }
			}
		}
		if (reason!=null) throw reason;
		throw new IllegalArgumentException("请为副本留出接入距离");
	}

	// Entering the copy from its other end must preserve its elbows and per-leg styles.
	private RouteDraft.Copy reverse() {
		var points=new ArrayList<Point>();
		for (int i=copy.points().size()-1;i>=0;i--) {
			Point p=copy.points().get(i);
			boolean xFirst=i==0?p.xFirst():!copy.points().get(i-1).xFirst();
			points.add(new Point(p.pos(),p.station(),xFirst,p.junction()));
		}
		var presets=new ArrayList<>(copy.presets());
		Collections.reverse(presets);
		return new RouteDraft.Copy(copy.width(),points,presets,copy.names());
	}

	private RouteDraft attach(BlockPos origin,int start,boolean xFirst,RouteDraft.Copy slice) {
		var work=new RouteDraft();
		work.load(base);
		var p=base.points().get(start);
		for (int i=0;i<base.points().size();i++)
			if (base.points().get(i).pos().equals(p.pos())) checkLayer(editable,i);
		boolean direct=p.pos().equals(origin);
		boolean branch=!direct || start!=work.points.size()-1;
		if (direct && !p.junction().isEmpty() && !slice.points().get(0).junction().isEmpty()
				&& !p.junction().equals(slice.points().get(0).junction()))
			throw new IllegalArgumentException("衔接点路口名称冲突");
		if (branch) {
			if (p.station() || direct && slice.points().get(0).station())
				throw new IllegalArgumentException("不能在车站分支，请在站外插点");
			work.points.add(new Point(p.pos(),false,xFirst,"",true));
		}
		work.paste(slice,origin,valid);
		if (branch && direct) {
			// paste merged the anchor with the first copied point. Keep the break,
			// retaining any junction name in the position-indexed label map.
			var first=work.points.get(work.first());
			work.points.set(work.first(),new Point(origin,false,first.xFirst(),"",true));
		}
		work.checkGeometry(base.points());
		join=start;
		return work;
	}

	void commit(RouteDraft edit) {
		if (!active()) return;
		if (!base.equals(edit.snapshot())) {
			cancel();
			throw new IllegalArgumentException("草稿已变化，请重新选择");
		}
		update();
		if (invalid()) throw new IllegalArgumentException(error);
		if (preview!=null) edit.applyPreview(preview);
		cancel();
	}

	String caption() {
		var axisName=axis==Axis.PLANE?"XZ":axis.name();
		var offset=number.isEmpty()?delta.toShortString():number+" 格";
		var action=copy==null?"移动":"复制";
		var link=join<0?"":" · 接入点 "+(join+1);
		var help=invalid()?error+" · Esc 取消":"X/Y/Z · Shift+Y 平面 · 回车确认 · Esc 取消";
		return action+" "+axisName+" "+offset+link+" · "+help;
	}

	void preview(Editor editor,MapCamera cam,RouteTools tools,Clip clip,double mx,double my) {
		pointer(tools,mx,my);
		if (preview==null) return;
		var points=preview.points;
		for (int i=0;i<points.size();i++) {
			var p=points.get(i);
			boolean moved=i>=base.points().size() || !base.points().get(i).pos().equals(p.pos());
			if (i>0 && !p.branchStart() && (moved || !base.points().get(i-1).pos().equals(points.get(i-1).pos()))) {
				var a=points.get(i-1);
				var bend=RouteCanvas.bend(a,p,false);
				int color=copy!=null && i==preview.first()?TEAL:GOLD;
				if (clip.contains(a.pos()) || clip.contains(bend)) cam.line(editor.g,a.pos(),bend,2.7,color);
				if (clip.contains(bend) || clip.contains(p.pos())) cam.line(editor.g,bend,p.pos(),2.7,color);
			}
			if (moved && clip.contains(p.pos()) && cam.visible(p.pos()))
				editor.g.drawBorder(cam.px(p.pos())-4,cam.py(p.pos())-4,9,9,p.branchStart()?TEAL:GOLD);
		}
		if (join>=0) {
			var p=base.points().get(join).pos();
			if (clip.contains(p) && cam.visible(p)) editor.text("接入 "+(join+1),cam.px(p)+6,cam.py(p)-13,TEAL);
		}
	}
}
