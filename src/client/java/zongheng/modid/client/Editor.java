package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.*;
import zongheng.modid.template.Template;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static zongheng.modid.Model.Action.*;

final class Editor extends ToolScreen {
	private enum Tab {
		ROUTE("路线"), PRESETS("预设"), CHECKS("检查"), WORK("管理"), STOCK("物资"), LISTING("工程");
		final String label;
		Tab(String label) { this.label = label; }
	}

	private enum Drag { IDLE, HEIGHT, POINT, PAN, ROTATE }
	final String dimension;
	private final MapCamera cam = new MapCamera();
	private final Map<String,List<Template>> sets = new LinkedHashMap<>(4,.75f,true);
	private String decoding;
	private final ArrayDeque<Draft> undo = new ArrayDeque<>();
	private final List<Point> points = new ArrayList<>();
	private final Map<Long,String> names = new HashMap<>();
	private final Map<String,String> choices = new HashMap<>();
	private String route = "新线路", preset = "default";
	private int gauge, selected = -1, cut = Integer.MAX_VALUE;
	private boolean segment, dirty, showSurface = true, detailed, clearances;
	private Compare compare = Compare.CURRENT;
	private enum Compare { CURRENT, BEFORE, CHANGES }
	private Blueprint prior, changes;
	private Drag drag = Drag.IDLE;
	private double dragStart;
	private int startY;
	private BlockPos marker;
	private Tab tab = Tab.ROUTE;
	private Summary project;
	private View view;
	private Reply catalog;
	private boolean op;
	private int countdown;
	private int refreshIn=100;
	private Request pending;
	private Request queued;
	private long since;
	private String feedback = "";
	private String download;
	private boolean inspecting;
	private Workshop workshop;
	private final Set<String> knownPresets = new HashSet<>();
	private List<Long> obstacles = List.of(), unexplored = List.of();
	private Map<BlockPos,String> junctions = Map.of();
	Blueprint scene;
	boolean projection;

	Editor(String dimension, BlockPos origin) {
		super("纵横 · 规划图");
		this.dimension = dimension;
		cam.focus(origin);
		sets.put("default", Templates.defaults());
	}

	void refresh() {
		if (pending == null) send(LIST);
	}

	private void tab(Tab next) {
		tab = next;
		scroll = 0;
	}

	private void perform(Request r) {
		if (pending != null) {
			// Preserve a single explicit edit while a background request is still in flight.
			if (queued==null && (pending.action()==PREVIEW || pending.action()==LIST)
					&& (r.action()==SAVE || r.action()==SUBMIT || r.action()==AMEND)) {
				queued=r;
				toast("已排队，当前请求完成后发送");
				return;
			}
			toast("正在等待服务端响应");
			return;
		}
		pending = r;
		since = System.currentTimeMillis();
		try {
			ZonghengClient.send(r);
			if (r.draft()!=null) countdown=0;
		} catch (RuntimeException e) {
			pending = null;
			toast("发送失败 · " + e.getMessage());
		}
	}

	void send(Action action) { send(action, ""); }

	Reply lastReply() {
		return pending==null ? catalog : null;
	}

	void send(Action action, String text) {
		if (action==PREVIEW && !mayReplan()) action=CHECK;
		Draft data = switch (action) {
			case PREVIEW, SAVE, SUBMIT, AMEND -> draft();
			default -> null;
		};
		if (data!=null && data.points().stream().anyMatch(p->!valid(p.pos()))) {
			toast("控制点越过世界边界或高度限制，请修改后重试");
			return;
		}
		perform(new Request(action, project == null ? "" : project.id(), project == null ? 0 : project.version(),
			data, text, Map.of(), List.of()));
	}

	private void presetAction(Action action, String id, boolean inspect) {
		if (action==DOWNLOAD && decoding!=null) {
			toast("正在校验模板，请稍候");
			return;
		}
		if (pending != null) {
			toast("请等待上一项操作完成");
			return;
		}
		download = id;
		inspecting = inspect;
		perform(new Request(action, id, 0, null, "", Map.of(), List.of()));
	}

	void upload(String name, Map<String,byte[]> files, List<String> edits) {
		knownPresets.clear();
		if (catalog!=null) for (Preset p:catalog.presets()) knownPresets.add(p.id());
		perform(new Request(UPLOAD, "", 0, null, name, Map.copyOf(files), List.copyOf(edits)));
	}

	@Override
	public void tick() {
		if (pending != null && System.currentTimeMillis() - since > 90000) {
			pending = null;
			queued = null;
			toast("操作超时，请刷新工程确认状态");
		}
		if (pending != null || modal() || drag != Drag.IDLE) return;
		if (queued!=null) {
			Request next=queued;
			queued=null;
			if (next.draft().equals(draft())) perform(next);
			else toast("草稿已变更，请重新确认操作");
			return;
		}
		if (countdown==-1 && !dirty) { countdown=0; send(GET); }
		else if (countdown > 0 && --countdown == 0 && points.size() >= 2) send(PREVIEW);
		else if (tab==Tab.WORK && project!=null && !dirty &&
				(project.stage()==Stage.BUILDING || project.stage()==Stage.BUILT) && --refreshIn<=0) {
			refreshIn=100;
			// Poll summaries only. Fetch the block plan when the construction state changes.
			send(LIST);
		}
	}

	void receive(Reply r) {
		if (pending == null || pending.action() != r.action()) return;
		Request sent = pending;
		pending = null;
		catalog = r;
		op = r.op();
		if (r.action()==LIST && project!=null && !dirty) {
			for (var s:r.projects()) if (s.id().equals(project.id()) && s.version()==project.version()) {
				boolean changed=project.stage()!=s.stage();
				project=s;
				if (changed) countdown=-1;
			}
		}
		feedback = Objects.requireNonNullElse(r.message(), "");
		if (!feedback.isEmpty() && (r.action() != PREVIEW || r.view() == null)) toast(feedback);
		if (workshop != null && client.currentScreen == workshop) workshop.toast(feedback);
		if (r.action() == DOWNLOAD && r.files() != null && !r.files().isEmpty())
			decode(download, inspecting, r.files(), r.edits());
		if (r.action() == UPLOAD && r.presets() != null && workshop != null && client.currentScreen == workshop) {
			for (Preset p : r.presets()) {
				if (p.mine() && p.title().equals(sent.text()) && !knownPresets.contains(p.id())) {
					client.setScreen(this);
					tab(Tab.PRESETS);
					workshop=null;
					break;
				}
			}
		}
		if (r.view() == null) return;
		if (r.action() == PREVIEW && (!mayReplan() || !draft().equals(sent.draft()))) return;
		view = r.view();
		scene = new Blueprint(view);
		prior=null;
		changes=null;
		compare=Compare.CURRENT;
		obstacles = new ArrayList<>(view.blocked());
		unexplored = new ArrayList<>(view.unknown());
		junctions = new LinkedHashMap<>();
		if (view.info().draft().width()==0) {
			for (var p : view.plan().junctions()) junctions.put(p, view.info().draft().names().getOrDefault(p.asLong(),""));
		}
		List<Filter> filters = view.plan().filters();
		for (int i = 0; i + 11 < filters.size(); i += 12) {
			int x = 0, z = 0;
			for (int j = i; j < i + 12; j++) {
				x += filters.get(j).pos().getX();
				z += filters.get(j).pos().getZ();
			}
			String label = filters.get(i).label();
			junctions.put(new BlockPos(x/12, filters.get(i).pos().getY()+1, z/12), label.substring(0, Math.max(0,label.length()-2)));
		}
		if (r.action() != PREVIEW) {
			project = view.info();
			load(project.draft());
			undo.clear();
			dirty = false;
			if (r.action() == GET) {
				fit();
				tab(Tab.WORK);
			}
		}
	}

	private void decode(String id,boolean inspect,Map<String,byte[]> files,List<String> edits) {
		decoding=id;
		var mc=client;
		CompletableFuture.supplyAsync(() -> Templates.read(files,edits)).whenCompleteAsync((items,bad)->{
			decoding=null;
			if (bad!=null) {
				toast("读取失败 · "+bad.getCause().getMessage());
				return;
			}
			sets.put(id,items);
			while (sets.size()>4) {
				String evict=sets.keySet().stream().filter(k->!k.equals("default") && !k.equals(preset)).findFirst().orElseThrow();
				sets.remove(evict);
			}
			if (inspect && mc.currentScreen==this) {
				var item=find(id);
				if (item==null) return;
				var inspectScreen=new Workshop(this,item.title(),files,edits,item.mine(),items);
				if (item.mine()) workshop=inspectScreen;
				mc.setScreen(inspectScreen);
			}
		},mc);
	}

	private Draft draft() {
		return new Draft(route,preset,gauge,List.copyOf(points),Map.copyOf(choices),Map.copyOf(names));
	}

	private void load(Draft d) {
		route = d.title();
		preset = d.preset();
		gauge = d.width();
		points.clear();
		for (Point p:d.points()) points.add(new Point(p.pos(),p.station(),p.xFirst(),Objects.requireNonNullElse(p.junction(),"")));
		names.clear();
		names.putAll(d.names());
		choices.clear();
		choices.putAll(d.choices());
		selected = points.size() - 1;
		segment = false;
		marker = null;
	}

	private void fit() {
		if (points.isEmpty()) cam.focus(client.player.getBlockPos());
		else cam.fit(points.stream().map(Point::pos).toList());
	}

	void locate(BlockPos p) {
		marker = p;
		cam.focus(p);
		cam.zoom = Math.max(9, cam.zoom);
	}

	private boolean mayReplan() {
		return dirty || project==null || project.stage()==Stage.DRAFT || project.stage()==Stage.RETURNED;
	}

	private boolean valid(BlockPos p) {
		return client.world!=null && !client.world.isOutOfHeightLimit(p)
			&& client.world.getWorldBorder().contains(p) && BlockPos.fromLong(p.asLong()).equals(p);
	}

	private boolean editing() {
		if (queued!=null || compare!=Compare.CURRENT) return false;
		if (pending != null && pending.action() != PREVIEW && pending.action() != LIST) return false;
		if (project == null) return true;
		if (op && project.stage() == Stage.REVIEW) return true;
		return project.mine() && switch (project.stage()) {
			case DRAFT, RETURNED, READY, WAITING, PAUSED, LOADED, OPEN, RETIRED -> true;
			default -> false;
		};
	}

	private void checkpoint() {
		undo.push(draft());
		while (undo.size() > 80) undo.removeLast();
	}

	private void change(Runnable edit) {
		if (!editing()) {
			toast("当前版本只读，或操作尚未结束");
			return;
		}
		Draft original=draft();
		try {
			edit.run();
		} catch (IllegalArgumentException bad) {
			toast("输入无效 · "+bad.getMessage());
			return;
		}
		undo.push(original);
		while (undo.size()>80) undo.removeLast();
		changed();
	}

	private void changed() {
		dirty = true;
		scene = null;
		view = null;
		prior=null;
		changes=null;
		compare=Compare.CURRENT;
		junctions = Map.of();
		countdown = 7;
	}

	private void back() {
		if (!editing() || undo.isEmpty()) return;
		load(undo.pop());
		changed();
	}

	private void leaveDraft(Runnable next) {
		if (pending != null || queued!=null) toast("请等待服务端响应");
		else if (dirty) confirm("此操作会放弃未保存的编辑，继续？", next);
		else next.run();
	}

	private void renameJunction(BlockPos pos) {
		int index = -1;
		for (int i = 0; i < points.size(); i++) if (points.get(i).pos().equals(pos)) index = i;
		final int at = index;
		String value = at < 0 ? names.getOrDefault(pos.asLong(),"") : points.get(at).junction().strip();
		input("路口名 · 自动生成直行、左转和右转牌", value, name -> change(() -> {
			if (at >= 0) {
				Point point = points.get(at);
				points.set(at, new Point(pos, false, point.xFirst(), name.isEmpty() ? " " : name));
			}
			names.put(pos.asLong(), name);
		}));
	}

	private void add(BlockPos pos, int at) {
		if (!valid(pos)) { toast("坐标越过世界边界或高度限制"); return; }
		if (points.size()>=256) { toast("单项工程最多 256 个控制点"); return; }
		change(() -> {
			points.add(at,new Point(pos,false,true,""));
			selected = at;
			segment = false;
		});
	}

	private void move(int i, BlockPos to) {
		if (!valid(to)) throw new IllegalArgumentException("坐标越过世界边界或高度限制");
		Point p = points.get(i);
		if (!p.junction().isEmpty()) {
			names.remove(p.pos().asLong());
			names.put(to.asLong(),p.junction().strip());
		}
		points.set(i,new Point(to,p.station(),p.xFirst(),p.junction()));
	}

	private void height(int y) {
		if (selected < 0) return;
		if (client.world.isOutOfHeightLimit(y)) throw new IllegalArgumentException("本维度 Y 范围 "+client.world.getBottomY()+" 至 "+(client.world.getTopY()-1));
		move(selected, points.get(selected).pos().withY(y));
		if (segment && selected + 1 < points.size()) move(selected + 1, points.get(selected+1).pos().withY(y));
	}

	private void delete() {
		if (selected >= 0) change(() -> {
			names.remove(points.remove(selected).pos().asLong());
			selected = Math.min(selected,points.size()-1);
			segment = false;
		});
	}

	private static BlockPos parse(String s) {
		String[] xyz = s.split("[,，\\s]+");
		if (xyz.length != 3) throw new IllegalArgumentException("请输入 X Y Z");
		return new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
	}

	private int layer() { return selected < 0 ? (int)Math.round(cam.y) : points.get(selected).pos().getY(); }

	private BlockPos bend(Point from, Point to, boolean alternate) {
		var a = from.pos();
		var b = to.pos();
		boolean horizontal = from.xFirst() ^ alternate;
		int y = (Math.abs(b.getX()-a.getX())>=Math.abs(b.getZ()-a.getZ()))==horizontal ? b.getY() : a.getY();
		if (b.getX()==a.getX() || b.getZ()==a.getZ()) return a;
		return horizontal ? new BlockPos(b.getX(),y,a.getZ()) : new BlockPos(a.getX(),y,b.getZ());
	}

	void project(net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext context) {
		scene.project(context,clearances,cut);
	}

	private void compare(Compare mode) {
		if (mode==Compare.CURRENT) {
			compare=mode;
			return;
		}
		if (view.beforeCells()==null || view.beforeCells().isEmpty()) {
			toast("上一版只有控制线记录");
			return;
		}
		if (mode==Compare.BEFORE && prior==null) prior=new Blueprint(view.beforeCells());
		if (mode==Compare.CHANGES && changes==null)
			changes=Blueprint.differences(view.beforeCells(),view.plan().cells());
		compare=mode;
		if (mode==Compare.CHANGES) toast("绿新增 · 红撤出 · 黄替换，含净空");
	}

	@Override
	void draw() {
		cam.layout(mapW,mapH);
		g.enableScissor(0, HEADER, mapW, height - FOOT);
		g.fillGradient(0, HEADER, mapW, height - FOOT, 0xff182a32, 0xff101920);
		if (showSurface) Blueprint.surface(this,cam);
		cam.grid(g);
		hint = "左键增点或拖动 · 右键平移 · 滚轮缩放 · 3D 左拖旋转";
		Blueprint shown=switch(compare) {
			case BEFORE -> prior;
			case CHANGES -> changes;
			case CURRENT -> scene;
		};
		if (shown != null) shown.render(this,cam,detailed && compare!=Compare.CHANGES,cut,clearances || compare==Compare.CHANGES);
		g.getMatrices().push();
		g.getMatrices().translate(0,0,350);
		if (compare!=Compare.CURRENT) lines(view.before().points(), true);
		if (compare!=Compare.BEFORE) lines(points, false);
		List<Point> displayed=compare==Compare.BEFORE ? view.before().points() : points;
		for (int i = 0; i < displayed.size(); i++) {
			Point p = displayed.get(i);
			int a = cam.px(p.pos()), b = cam.py(p.pos());
			int color = i == selected ? GOLD : p.station() ? Blueprint.KEEP : WHITE;
			g.fill(a-4,b-4,a+5,b+5,INK);
			g.fill(a-3,b-3,a+4,b+4,color);
			if (i == selected || cam.zoom >= 2) text((p.station() ? "站" : "") + (i+1),a+5,b+2,color);
			if (selected == i && cam.orbit && editing()) {
				g.fill(a,b-24,a+1,b-4,GOLD);
				g.fill(a-3,b-27,a+4,b-20,GOLD);
				text("Y " + p.pos().getY(),a+5,b-26,GOLD);
			}
		}
		if (compare==Compare.CURRENT) for (var e : junctions.entrySet()) {
			int a = cam.px(e.getKey()), b = cam.py(e.getKey());
			g.drawBorder(a-6,b-6,13,13,GOLD);
			text(e.getValue().isBlank() ? "命名" : e.getValue(),a+7,b-8,GOLD);
		}
		if (marker != null) g.drawBorder(cam.px(marker)-8,cam.py(marker)-8,17,17,RED);
		if (points.isEmpty()) {
			g.drawCenteredTextWithShadow(textRenderer, "点击地图设置起点", mapW/2, HEADER+mapH/2-6, WHITE);
		}
		if (client.player != null) {
			var p = client.player.getBlockPos();
			g.drawBorder(cam.px(p)-2,cam.py(p)-2,5,5,TEAL);
		}
		int y = height - FOOT - 15;
		String location = cam.ground(mx,my,layer()).toShortString();
		String caption = pending != null ? "正在同步…" : cam.inside(mx,my) ? location : dimension;
		if (compare!=Compare.CURRENT) caption=compare==Compare.BEFORE ? "上一版 · 只读" : "绿新增 · 红撤出 · 黄替换";
		g.fill(0,y,mapW,y+15,0xbd0b1418);
		text(shorten(caption,mapW-44), 5,y+4,MUTED);
		text("北", (int)cam.sx(cam.x,cam.z-13/cam.zoom)-mapW/2+mapW-22,
			(int)cam.sy(cam.x,cam.y,cam.z-13/cam.zoom)-HEADER-mapH/2+HEADER+40,GOLD);
		g.disableScissor();
		int b = Math.min(47,(mapW-10)/4);
		button(4,HEADER+4,b,cam.orbit ? "3D" : "俯视",cam.orbit,() -> cam.orbit=!cam.orbit);
		button(5+b,HEADER+4,b,"全线",false,this::fit);
		button(6+2*b,HEADER+4,b,"投影",projection,() -> projection=!projection);
		button(7+3*b,HEADER+4,b,detailed ? "模型" : "状态",detailed,() -> detailed=!detailed);
		if (compare!=Compare.CURRENT) button(4,HEADER+24,68,"返回当前版",true,()->compare(Compare.CURRENT));
		text(shorten(route + (dirty ? " *" : ""), mapW-55),52,8,WHITE);
		int step = (sideW-8)/3;
		for (Tab t : Tab.values()) {
			int i = t.ordinal();
			button(mapW+4+i%3*step,4+i/3*21,step-1,t.label,tab==t,() -> tab(t));
		}
		beginRows(46);
		switch (tab) {
			case ROUTE -> routeTab();
			case PRESETS -> presetsTab();
			case CHECKS -> checksTab();
			case WORK -> workTab();
			case STOCK -> stockTab();
			case LISTING -> listTab();
		}
		endRows();
		g.getMatrices().pop();
	}

	private void lines(List<Point> path, boolean previous) {
		for (int i=0; i+1<path.size(); i++) {
			Point a=path.get(i), b=path.get(i+1);
			var turn = bend(a,b,false);
			if (!previous && (selected == i || selected == i + 1) &&
					a.pos().getX()!=b.pos().getX() && a.pos().getZ()!=b.pos().getZ()) {
				var alt = bend(a,b,true);
				cam.line(g,a.pos(),alt,1,0xa5fcbf60);
				cam.line(g,alt,b.pos(),1,0xa5fcbf60);
			}
			int c = previous ? RED : selected == i && segment ? GOLD : 0xd46bffe0;
			cam.line(g,a.pos(),turn,previous ? 1 : 1.8,c);
			cam.line(g,turn,b.pos(),previous ? 1 : 1.8,c);
		}
	}

	private boolean hit(double x, double y, BlockPos p, int dy) {
		return Math.hypot(x - cam.px(p),y - cam.py(p) - dy) < 7;
	}

	private boolean near(double x,double y,BlockPos a,BlockPos b) {
		double ax=cam.px(a),ay=cam.py(a), dx=cam.px(b)-ax, dy=cam.py(b)-ay;
		if (dx==0 && dy==0) return false;
		double t = Math.min(1,Math.max(0,((x-ax)*dx+(y-ay)*dy)/(dx*dx+dy*dy)));
		return Math.hypot(ax+dx*t-x,ay+dy*t-y)<4;
	}

	@Override
	public boolean mouseClicked(double x,double y,int button) {
		if (super.mouseClicked(x,y,button)) return true;
		if (!cam.inside(x,y)) return false;
		if (button!=0) {
			drag = Drag.PAN;
			return true;
		}
		if (compare!=Compare.CURRENT) {
			drag=cam.orbit ? Drag.ROTATE : Drag.PAN;
			return true;
		}
		if (editing() && cam.orbit && selected>=0 && hit(x,y,points.get(selected).pos(),-23)) {
			checkpoint();
			drag = Drag.HEIGHT;
			dragStart = y;
			startY = layer();
			return true;
		}
		for (int i=0; i<points.size(); i++) if (hit(x,y,points.get(i).pos(),0)) {
			selected=i;
			segment=false;
			tab(Tab.ROUTE);
			if (editing()) {
				checkpoint();
				drag=Drag.POINT;
			}
			return true;
		}
		for (var p : junctions.keySet()) if (editing() && hit(x,y,p,0)) {
			renameJunction(p);
			return true;
		}
		for (int i=0; i+1<points.size(); i++) {
			Point a=points.get(i),b=points.get(i+1);
			var turn=bend(a,b,false);
			if (hit(x,y,turn,0) && editing() && a.pos().getX()!=b.pos().getX() && a.pos().getZ()!=b.pos().getZ()) {
				add(turn,i+1);
				drag=Drag.POINT;
				return true;
			}
			if (near(x,y,a.pos(),turn) || near(x,y,turn,b.pos())) {
				if (hasShiftDown() && editing()) add(cam.ground(x,y,a.pos().getY()),i+1);
				else {
					selected=i;
					segment=true;
				}
				tab(Tab.ROUTE);
				return true;
			}
		}
		if (cam.orbit && !hasShiftDown()) drag=Drag.ROTATE;
		else if (editing() && tab==Tab.ROUTE) add(cam.ground(x,y,layer()),points.size());
		else drag=Drag.PAN;
		return true;
	}

	@Override
	public boolean mouseReleased(double x,double y,int button) {
		drag=Drag.IDLE;
		return true;
	}

	@Override
	public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		switch (drag) {
			case ROTATE -> cam.rotate(dx,dy);
			case PAN -> cam.pan(dx,dy);
			case POINT -> {
				if (selected>=0 && editing()) {
					var target=cam.ground(x,y,layer());
					if (!valid(target)) { toast("控制点超出世界边界"); return true; }
					move(selected,target);
					changed();
				}
			}
			case HEIGHT -> {
				int next=startY+(int)Math.round((dragStart-y)/Math.max(2,cam.zoom*.7));
				height(Math.max(client.world.getBottomY(),Math.min(client.world.getTopY()-1,next)));
				changed();
			}
			case IDLE -> { return false; }
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(double x,double y,double h,double v) {
		if (!super.mouseScrolled(x,y,h,v)) cam.wheel(x,y,v);
		return true;
	}

	@Override
	public boolean keyPressed(int key,int scan,int mods) {
		if (!modal()) {
			if (key==GLFW.GLFW_KEY_DELETE) { delete(); return true; }
			if (key==GLFW.GLFW_KEY_Z && hasControlDown()) { back(); return true; }
			if (key==GLFW.GLFW_KEY_F) { fit(); return true; }
		}
		return super.keyPressed(key,scan,mods);
	}

	@Override
	public void filesDragged(List<Path> paths) {
		openWorkshop();
		workshop.filesDragged(paths);
	}
	private void routeTab() {
		label(points.size()+" 个控制点 · "+(dirty ? "未保存" : stage()), GOLD);
		if (editing()) {
			pair("改名",() -> input("工程名称",route,s -> change(() -> route=s)), "撤销",this::back);
			row(gaugeName(gauge)+" · 点击切换",() -> change(() -> {
				gauge = gauge==0 ? 5 : gauge==5 ? 7 : 0;
				choices.clear();
				names.clear();
				points.replaceAll(p -> new Point(p.pos(),p.station(),p.xFirst(),""));
			}));
			pair("精确加点",() -> input("追加控制点 · X Y Z",client.player.getBlockPos().toShortString(),
				s -> add(parse(s),points.size())), "脚下加点",() -> add(client.player.getBlockPos(),points.size()));
			if (selected>=0) {
				int i=selected;
				Point p=points.get(i);
				label((segment ? "路段 " : "点 ")+(i+1)+" · "+p.pos().toShortString(),TEAL);
				pair("坐标",() -> input("点 "+(i+1)+" · X Y Z",p.pos().toShortString(),
					s -> change(() -> move(i,parse(s)))), segment ? "整段高度" : "设置 Y",() -> input("高度 Y",String.valueOf(layer()),
					s -> change(() -> height(Integer.parseInt(s)))));
				if (i+1<points.size() || i>0) {
					int n=i+1<points.size() ? i : i-1;
					Point a=points.get(n);
					row("第 "+(n+1)+" 段 · 先沿 "+(a.xFirst() ? "X" : "Z"),() -> change(() ->
						points.set(n,new Point(a.pos(),a.station(),!a.xFirst(),a.junction()))));
				}
				pair(p.station() ? "移除车站" : "设为车站", () -> change(() -> {
					points.set(i,new Point(p.pos(),!p.station(),p.xFirst(),""));
					names.remove(p.pos().asLong());
				}), "删除点",this::delete);
				if (gauge==0) {
					row(p.junction().isEmpty() ? "设为红石路口" : "路口 · " + p.junction(),() -> renameJunction(p.pos()));
					if (!p.junction().isEmpty()) {
						for (String suffix : List.of("直行","左转","右转")) label(p.junction().strip()+suffix+" × 8",MUTED);
						row("移除路口",() -> change(() -> {
							points.set(i,new Point(p.pos(),false,p.xFirst(),""));
							names.remove(p.pos().asLong());
						}));
					}
				}
			}
			row("管理 · 保存与送审",true,() -> tab(Tab.WORK));
		}
		row("定位玩家",() -> locate(client.player.getBlockPos()));
		paragraph("点选路段后可整段调高。Shift 单击插入点，Delete 删除。3D 拖黄色手柄调高。",MUTED);
		for (int i=0;i<points.size();i++) {
			final int n=i;
			Point p=points.get(i);
			row((i+1)+(p.station() ? " 站 " : " · ")+p.pos().toShortString(),i==selected,() -> {
				locate(p.pos()); selected=n; segment=false; scroll=0;
			});
		}
	}

	private void openWorkshop() {
		if (workshop == null || !workshop.editable) workshop = new Workshop(this,"我的套装",Map.of(),List.of(),true);
		client.setScreen(workshop);
	}

	static String gaugeName(int width) {
		return width == 0 ? "双线铁路" : width < 0 ? "待补冰面" : width + " 格冰道";
	}

	private Preset find(String id) {
		if (catalog != null && catalog.presets()!=null) {
			for (Preset p : catalog.presets()) if (p.id().equals(id)) return p;
		}
		return null;
	}

	private String presetName() {
		Preset current=find(preset);
		return current == null ? ("default".equals(preset) ? "纵横原版" : "私有套装") : current.title()+" v"+current.version();
	}

	private void presetsTab() {
		label("使用 · " + presetName(),GOLD);
		if (decoding!=null) label("正在识别模板…",MUTED);
		pair("导入校正",this::openWorkshop,"刷新",this::refresh);
		if (sets.containsKey(preset)) {
			label("变体 · 再点恢复自动",TEAL);
			for (Template t : sets.get(preset)) {
				if (t.width()!=gauge && !(t.width()==-1 && gauge!=0)) continue;
				String key = t.kind().name();
				boolean active=t.name().equals(choices.get(key));
				row(t.name(),active,() -> change(() -> {
					if (active) choices.remove(key);
					else choices.put(key,t.name());
				}));
			}
		} else row("读取套装变体",() -> presetAction(DOWNLOAD,preset,false));
		label("套装库",TEAL);
		if (catalog==null || catalog.presets()==null) return;
		for (Preset p : catalog.presets()) {
			label((p.published() ? "公开" : p.pending() ? "待审" : "私有")+" · "+p.owner(),MUTED);
			row(p.title()+" v"+p.version(),p.id().equals(preset),() -> {
				if (!(p.mine() || p.published())) { toast("该私有版本仅供审批"); return; }
				change(() -> { preset=p.id(); choices.clear(); scroll=0; });
				if (!sets.containsKey(p.id())) presetAction(DOWNLOAD,p.id(),false);
			});
			if ("default".equals(p.id())) {
				row("查看 31 份原件",() -> {
					client.setScreen(new Workshop(this,p.title(),Map.of(),List.of(),false));
				});
			} else row("检查接口与模型",() -> presetAction(DOWNLOAD,p.id(),true));
			if (p.mine() && !p.published() && !p.pending()) row("申请公开",() -> confirm("申请将这个版本公开？",() -> presetAction(PUBLISH,p.id(),false)));
			if (op && p.pending()) pair("允许发布",() -> presetAction(ALLOW,p.id(),false),"拒绝发布",() -> presetAction(DENY,p.id(),false));
		}
	}

	private int page;
	private void checksTab() {
		pair("地表 "+(showSurface?"开":"关"),() -> showSurface=!showSurface,
			"净空 "+(clearances?"开":"关"),() -> clearances=!clearances);
		row("剖面 · " + (cut==Integer.MAX_VALUE?"全部":"Y ≤ "+cut),
			() -> input("显示至 Y 层，留空显示全部",String.valueOf(layer()),s -> cut=s.isBlank()?Integer.MAX_VALUE:Integer.parseInt(s)));
		label("青色放置 · 金色轨道",TEAL);
		label("绿色保留 · 红色手拆",Blueprint.KEEP);
		label("紫色推导 · 蓝色留空",Blueprint.AUTO);
		label("灰色待勘察",MUTED);
		if (editing() && mayReplan() && points.size()>=2) row("重新勘察与预览",true,() -> send(PREVIEW));
		else if (project!=null && (project.mine() || op || project.invited())
			&& project.stage()!=Stage.BUILDING && project.stage()!=Stage.BUILT) row("复核工程",true,() -> send(CHECK));
		if (!feedback.isEmpty()) paragraph(feedback,GOLD);
		if (view==null) return;
		label(view.plan().cells().size()+" 格 · 保留 "+view.keep().size(),TEAL);
		extensionRows();
		if (!view.plan().supports().isEmpty()) {
			if (!view.underwater().isEmpty()) label("深蓝 · 水下墩位 "+view.underwater().size(),Blueprint.EMPTY);
			label("桥基及接岸支撑 "+view.plan().supports().size(),TEAL);
			for (BlockPos base:view.plan().supports()) row("落点 "+base.toShortString(),() -> locate(base));
		}
		for (var issue : view.plan().issues()) {
			paragraph(issue.reason(),issue.blocking()?RED:GOLD);
			var p=issue.pos();
			if (p==null) continue;
			row("定位 "+p.toShortString(),() -> locate(p));
			if (issue.reason().contains("命名") && editing()) row("填写路口名",() -> renameJunction(p));
			if (issue.reason().contains("建议延至") && points.size()>=2 && editing()) {
				int end=points.size()-1;
				int n=issue.reason().startsWith("起点") ? 0 : end;
				boolean keep=issue.reason().contains("保留原端点");
				row((n==0?"起点":"终点")+"延长至建议岸线",() -> confirm((keep?"新增 ":"移动至 ")+p.toShortString()+" 并重新核算？",() -> {
					if (keep) add(p,n==0?0:points.size());
					else change(() -> move(n,p));
				}));
			}
		}
		int count=obstacles.size()+unexplored.size();
		if (count>0) {
			page=Math.min(page,(count-1)/50);
			label("手拆 "+obstacles.size()+" · 未查 "+unexplored.size(),RED);
			if (count>50) pair("上一页",() -> page=Math.max(0,page-1),"下一页",() -> page=Math.min((count-1)/50,page+1));
			for (int i=page*50;i<Math.min(count,page*50+50);i++) {
				boolean blocked=i<obstacles.size();
				var pos=BlockPos.fromLong(blocked?obstacles.get(i):unexplored.get(i-obstacles.size()));
				row((blocked?"手拆 ":"勘察 ")+pos.toShortString(),() -> locate(pos));
			}
		}
		for (var e:junctions.entrySet()) {
			row("路口 · "+e.getValue(),() -> locate(e.getKey()));
			if (editing()) row("修改名称",() -> renameJunction(e.getKey()));
		}
		if (!view.plan().filters().isEmpty()) {
			paragraph("预装普通命名牌共 "+(view.plan().filters().size()*23)+" 张。每个识别漏斗使用 2 张指令牌和 21 张命名占位牌，五槽数量为 2、6、5、5、5。",MUTED);
		}
		for (Filter filter:view.plan().filters()) {
			label(filter.label()+" ×2 + 占位 21",GOLD);
			row(filter.pos().toShortString(),() -> locate(filter.pos()));
		}
	}

	private String stage() { return project == null ? "新工程" : stage(project.stage()); }

	private String stage(Stage stage) {
		return switch (stage) {
			case DRAFT -> "草稿";
			case REVIEW -> "待审批";
			case RETURNED -> "已退回";
			case REJECTED -> "已拒绝";
			case WAITING -> "待接受";
			case READY -> "备料清障";
			case BUILDING -> "施工中";
			case PAUSED -> "已暂停";
			case BUILT -> "结构建成";
			case LOADED -> "已装填";
			case OPEN -> "已通车";
			case CANCELLED -> "已取消";
			case RETIRED -> "已停用";
		};
	}

	private void workTab() {
		label(stage()+(project==null?"":" · v"+project.version()),TEAL);
		paragraph(route+" · "+presetName()+" · "+gaugeName(gauge),WHITE);
		if (project!=null) {
			label("发起人 "+project.owner(),MUTED);
			label("施工 "+project.completed()+" / "+project.total(),TEAL);
			progress(project.completed(),project.total());
			paragraph("ATP · "+project.atp(),MUTED);
			if (!project.note().isBlank()) paragraph(project.note(),GOLD);
		}
		if (project==null || project.mine() && editing() && (dirty || project.stage()==Stage.DRAFT || project.stage()==Stage.RETURNED)) {
			if (project!=null && project.stage()!=Stage.DRAFT && project.stage()!=Stage.RETURNED)
				row("另存改线版本",() -> confirm("保存当前改线方案？",() -> send(SAVE)));
			else row("保存草稿",() -> send(SAVE));
			row(op?"核准自建工程":"提交审批",true,() -> confirm("锁定本版并提交工程？",() -> send(SUBMIT)));
		}
		if (project==null) return;
		if (view!=null && view.before()!=null) {
			pair("上一版",()->compare(Compare.BEFORE),"逐格差异",()->compare(Compare.CHANGES));
			if (compare!=Compare.CURRENT) row("返回当前版",true,()->compare(Compare.CURRENT));
			label("原线路 "+view.before().points().size()+" 点",RED);
			label("占地含净空 +"+view.added()+" / -"+view.released(),GOLD);
			for (Point p:view.before().points()) row(p.pos().toShortString(),() -> locate(p.pos()));
			row("查看材料差额",() -> tab(Tab.STOCK));
		}
		Stage s=project.stage();
		boolean owner=project.mine();
		if (s==Stage.REVIEW && op) {
			row(dirty?"批准修改版":"批准原方案",true,() -> input("审批意见（可空）","",v -> send(dirty?AMEND:APPROVE,v)));
			pair("打回",() -> input("修改建议","",v -> send(RETURN,v)),"拒绝",() -> input("拒绝原因","",v -> send(REJECT,v)));
		}
		if (dirty) {
			row("放弃编辑",() -> leaveDraft(() -> send(GET)));
			return;
		}
		if (owner && s==Stage.WAITING) row("确认改线版本",true,() -> confirm("接受本版路线及材料变化？",() -> send(ACCEPT)));
		if (owner || op) {
			if (s==Stage.READY || s==Stage.PAUSED) {
				row("复核清障与用料",() -> send(CHECK));
				if (owner) {
					row("邀请贡献者",() -> input("在线玩家名","",v -> send(INVITE,v)));
					row(s==Stage.READY?"确认开工":"复核续建",true,() -> confirm("按锁定版本施工？",() -> send(START)));
				}
			}
			if (s==Stage.BUILDING || s==Stage.BUILT) row("暂停施工",() -> send(PAUSE));
			if (s==Stage.LOADED) row("试车验收",() -> confirm("已实测通行与回牌，确认通车？",() -> send(VERIFY)));
			if (s==Stage.OPEN || s==Stage.LOADED) row("停用道路",() -> confirm("撤下线路及自有 ATP 记录？",() -> send(RETIRE)));
			if (EnumSet.of(Stage.DRAFT,Stage.READY,Stage.REVIEW,Stage.RETURNED,Stage.WAITING,Stage.PAUSED,Stage.BUILDING).contains(s))
				row("取消工程",() -> confirm("终止工程并退回未用物资？",() -> send(CANCEL)));
		}
		row("刷新工程进度",() -> send(GET));
		if (view!=null && (s==Stage.OPEN || s==Stage.LOADED)) {
			Set<String> labels=new LinkedHashSet<>();
			for (Filter f:view.plan().filters()) labels.add(f.label());
			if (!labels.isEmpty()) label("一张普通命名牌换一张",GOLD);
			for (String label:labels) row("制作 "+label,() -> send(TAG,label));
		}
	}

	private String item(String id) {
		return Registries.ITEM.get(new Identifier(id)).getName().getString();
	}

	private void extensionRows() {
		if (view.plan().extensionCost().isEmpty()) return;
		label("建议接岸 · 合计差额",GOLD);
		for (var entry:view.plan().extensionCost().entrySet()) {
			int n=entry.getValue();
			label(item(entry.getKey())+" "+(n>0?"+":"")+n,n>0?GOLD:Blueprint.KEEP);
		}
	}

	private void stockTab() {
		if (catalog!=null && catalog.refunds()!=null && !catalog.refunds().isEmpty()) {
			row("领取未用物资",true,() -> send(CLAIM));
			catalog.refunds().forEach((key,n) -> label(item(key)+" × "+n,GOLD));
		}
		if (view==null) {
			paragraph("规划路线后查看材料预算。审批生效后，发起人和受邀玩家可分批交料。",MUTED);
			return;
		}
		boolean canGive=!dirty && project!=null && (project.mine() || project.invited())
			&& (project.stage()==Stage.READY || project.stage()==Stage.PAUSED);
		label(canGive?"复核清单":"工程用料",TEAL);
		extensionRows();
		if (canGive) {
			row("提交背包所有欠料",true,() -> confirm("按缺口提交背包物资？",() -> send(GIVE)));
			label("点物品可指定交料数",MUTED);
		}
		Set<String> ids=new TreeSet<>(view.need().keySet());
		ids.addAll(view.previous().keySet());
		ids.addAll(view.given().keySet());
		for (String id:ids) {
			int n=view.need().getOrDefault(id,0), given=view.given().getOrDefault(id,0), lack=Math.max(0,n-given);
			int delta=n-view.previous().getOrDefault(id,0);
			String s=item(id)+" × "+n;
			if (canGive && lack>0) row(s,() -> input("交付 "+item(id)+" · 最多 "+lack,""+lack,v -> send(GIVE,id+" "+Integer.parseInt(v))));
			else label(s,lack==0?Blueprint.KEEP:WHITE);
			label("已交 "+given+" · 缺 "+lack,MUTED);
			label("本人 "+view.mine().getOrDefault(id,0)+(view.previous().isEmpty()?"":" · 差额 "+(delta>0?"+":"")+delta),GOLD);
		}
	}

	private void listTab() {
		pair("新工程",() -> leaveDraft(() -> {
			load(new Draft("新线路","default",0,List.of(),Map.of(),Map.of()));
			project=null; view=null; scene=null; dirty=false; undo.clear(); junctions=Map.of();
			countdown=0; cam.focus(client.player.getBlockPos()); cam.zoom=3;
			prior=null; changes=null; compare=Compare.CURRENT;
			tab(Tab.ROUTE);
		}),"刷新",this::refresh);
		if (catalog==null || catalog.projects()==null) return;
		label("可见工程 "+catalog.projects().size(),TEAL);
		for (var info:catalog.projects()) {
			label(stage(info.stage())+" · "+info.owner(),info.mine()?GOLD:MUTED);
			row(info.draft().title()+" v"+info.version(),project!=null && info.id().equals(project.id()),() -> {
				if (!dimension.equals(info.dimension())) { toast("请前往 "+info.dimension()); return; }
				leaveDraft(() -> perform(new Request(GET,info.id(),info.version(),null,"",Map.of(),List.of())));
			});
		}
	}
}
