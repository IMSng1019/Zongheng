package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.client.RouteTools.*;
import zongheng.modid.Model.*;
import zongheng.modid.template.Template;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static zongheng.modid.Model.Action.*;

final class Editor extends ToolScreen {
	enum Tab {
		ROUTE("路线"), PRESETS("预设"), CHECKS("检查"), WORK("管理"), STOCK("物资"), LISTING("工程");
		final String label;
		Tab(String label) { this.label = label; }
	}

	private enum Drag { IDLE, HEIGHT, POINT, PAN, ROTATE, BOX, DRAW, RIGHT, MOVE, MIDDLE, COMPASS, DIVIDER, ROWS }
	private enum Panel { TABS, VIEWS, LAYERS, BOOKMARKS, MODELING, OBJECTS, SETTINGS, INSPECT }
	final String dimension;
	private final Map<String,List<Template>> sets = new LinkedHashMap<>(4,.75f,true);
	private String decoding;
	final RouteDraft edit=new RouteDraft();
	private final LocalDrafts backups;
	private LocalDrafts.Copy restoring;
	private int backupIn;
	private final Clip clip=new Clip();
	final RouteLayers layers=new RouteLayers(edit,clip);
	private final class Pane {
		final MapCamera camera=new MapCamera();
		final RouteCanvas drawing=new RouteCanvas(Editor.this,camera,edit,clip,sets);
		final RouteTools handles=new RouteTools(edit,camera,drawing,clip);
		final ViewCompass compass=new ViewCompass();
		final CameraHistory history=new CameraHistory();
		final SurfaceMesh ground;
		WorkPlane plane=WorkPlane.AUTO;
		Pane(int slot) {
			camera.slot=slot;
			ground=slot==0?terrain:new SurfaceMesh();
		}
	}
	private final Pane primary=new Pane(0),secondary=new Pane(1),front=new Pane(2),side=new Pane(3);
	private final List<Pane> panes=List.of(primary,secondary,front,side);
	private Pane active=primary;
	private MapCamera cam=primary.camera;
	private RouteCanvas canvas=primary.drawing;
	private RouteTools tools=primary.handles;
	private final ViewBookmarks bookmarks;
	private final TransformTool transform=new TransformTool();
	private LastEdit lastEdit;
	private final DesignChecks checks=new DesignChecks(edit,layers,clip);
	private final Rulers rulers=new Rulers();
	private int workY;
	private long previousFrame;
	private double frameMs;
	private boolean stats,adaptive=true,lightweight;
	private boolean split,quad,maximized,shiftNavigation,syncPivot,syncFocus,crosshair=true,beginner,collapsed;
	private boolean stacked,clickFocus;
	private int rowDivider;
	private double rows=.5;
	private BlockPos cross;
	private final Map<Integer,Integer> keyMap=new HashMap<>();
	private int keyCapture=-1;
	private long lastWheel,lastZoom;
	private double ratio=.5;
	private int divider;
	private Panel panelMode=Panel.TABS;
	private ViewCompass.Tip compassTip;
	private boolean pen,branch,xFirst=true,moved;
	private double pressX,pressY;
	private Hit rightHit;
	private Node rightNode;
	private int quick=-1;
	private Move move;
	private String dragLabel="";
	private final ElevationChart chart=new ElevationChart();
	private final Strategies strategies=new Strategies();
	private Draft baseline, dragBase;
	private View saved;
	private Blueprint savedScene;
	private boolean estimating;
	private long revision, requestRevision;
	private Workshop uploading;
	private boolean dirty, detailed = true;
	private Compare compare = Compare.CURRENT, requestedCompare;
	enum Compare { CURRENT, BEFORE, CHANGES }
	enum ProjectionState {
		MISSING("message.zongheng.preview_first"),
		CALCULATING("action.zongheng.project.wait"),
		FAILED("action.zongheng.project.failed"),
		COMPARING("action.zongheng.project.compare"),
		PARTIAL("action.zongheng.project.partial"),
		HIDDEN("action.zongheng.project.show"),
		VISIBLE("action.zongheng.project.hide");

		final String hint;
		ProjectionState(String hint) { this.hint = hint; }
		boolean available() { return this == HIDDEN || this == VISIBLE; }
	}
	private Blueprint prior, changes;
	private long compareRevision;
	private boolean computingDiff;
	private Drag drag = Drag.IDLE;
	private BlockPos marker;
	private Tab tab = Tab.ROUTE;
	private Summary project;
	private View view;
	private Reply catalog;
	private boolean op;
	private int countdown;
	private int refreshIn=100;
	private boolean listingDue;
	private int pagedSelection=-1;
	private Request pending;
	private Request queued;
	private long since;
	private String feedback = "";
	private String download;
	private boolean inspecting;
	private Workshop workshop;
	private final Set<String> knownPresets = new HashSet<>();
	private List<Long> obstacles = List.of(), unexplored = List.of();
	private final ProjectPanel panel=new ProjectPanel(this);
	private final ProjectBrowser browser=new ProjectBrowser(this);
	private final ObjectTree objects=new ObjectTree();
	private final AutoPanel auto=new AutoPanel(this);
	private final TeamPanel team=new TeamPanel(this);
	private final BuildPlayback playback=new BuildPlayback();
	private RouteDraft.Copy clipboard;
	private boolean snapEnabled=true, boxTool, extendBox, localMode;
	private double boxX, boxY;
	private BlockPos snapped;
	private Line reference;
	private View dragView, portion;
	private Blueprint portionScene, repairScene;
	private long portionSequence=-1;
	private int portionStart;
	private BlockPos grabbed;
	private String previewError="";
	private final Map<String,Integer> pages=new HashMap<>();
	private Map<BlockPos,String> junctions = Map.of();
	Blueprint scene;
	boolean projection;

	Editor(String dimension, BlockPos origin) {
		super("纵横 · 规划图");
		this.dimension = dimension;
		backups=new LocalDrafts(net.minecraft.client.MinecraftClient.getInstance(),dimension,this::toast);
		bookmarks=new ViewBookmarks(backups.bookmarks(),this::toast);
		workY=origin.getY();
		cam.focus(origin);
		sets.put("default", Templates.defaults());
		baseline=draft();
		restoreWorkspace(false);
	}

	void refresh() {
		if (pending == null) send(LIST,Integer.toString(browser.livePage()));
		else if (pending.action()!=LIST || !pending.id().isEmpty() && tab==Tab.LISTING) listingDue=true;
	}

	void tab(Tab next) {
		layers.modeling.cancel();
		checks.cancel();
		panelMode=Panel.TABS;
		tab = next;
		scroll = 0;
		if (next==Tab.LISTING && browser.live()) refresh();
		if (next!=Tab.ROUTE) { boxTool=false; finishPen(); }
	}

	void perform(Request r) {
		if (pending != null) {
			// Preserve a single explicit edit while a background request is still in flight.
			if (queued==null && (pending.action()==PREVIEW || pending.action()==LIST)
					&& (r.action()==SAVE || r.action()==SUBMIT || r.action()==AMEND || r.action()==DESIGN && r.draft()!=null)) {
				queued=r;
				toast("已排队，当前请求完成后发送");
				return;
			}
			toast("正在等待服务端响应");
			return;
		}
		pending = r;
		if (r.action()==PREVIEW) { estimating=true; previewError=""; }
		requestRevision=revision;
		since = System.currentTimeMillis();
		try {
			ZonghengClient.send(r);
			if (r.draft()!=null && r.action()!=AUTO && r.action()!=DESIGN) countdown=0;
		} catch (RuntimeException e) {
			pending = null;
			if (r.action()==PREVIEW) previewFailed("发送失败");
			toast("发送失败 · " + e.getMessage());
		}
	}

	void send(Action action) { send(action, ""); }

	Reply lastReply() {
		return pending==null ? catalog : null;
	}

	void send(Action action, String text) {
		if (ProjectPanel.archived(project) && action!=LIST && action!=GET && action!=CLAIM) {
			toast("已归档工程仅可查看");
			return;
		}
		if (compare!=Compare.CURRENT && action!=LIST && action!=GET && action!=CHECK) {
			toast("请先返回当前版本，再执行工程操作");
			return;
		}
		if (action==PREVIEW && !mayReplan()) action=CHECK;
		if (action==PREVIEW && pending==null) clearWindow();
		Draft data = switch (action) {
			case PREVIEW, SAVE, SUBMIT, AMEND, AUTO -> draft();
			default -> null;
		};
		if (data!=null && data.points().stream().anyMatch(p->!valid(p.pos()))) {
			if (action==PREVIEW) previewFailed("控制点越界");
			toast("控制点越过世界边界或高度限制，请修改后重试");
			return;
		}
		// A progress poll may append the selected project outside the requested page.
		// Always request an unpinned page while browsing, including the short last page.
		boolean unbound=project==null || action==LIST && tab!=Tab.WORK;
		perform(new Request(action, unbound ? "" : project.id(), unbound ? 0 : project.version(),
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

	boolean upload(String name, Map<String,byte[]> files, List<String> edits) {
		if (pending!=null || queued!=null || uploading!=null) return false;
		knownPresets.clear();
		if (catalog!=null) for (Preset p:catalog.presets()) knownPresets.add(p.id());
		perform(new Request(UPLOAD, "", 0, null, name, Map.copyOf(files), List.copyOf(edits)));
		if (pending==null) return false;
		uploading=workshop;
		return true;
	}

	private void uploadDone(boolean ok) {
		if (uploading==null) return;
		uploading.uploadReply(ok);
		if (ok && workshop==uploading && !uploading.dirty()) {
			if (client.currentScreen==uploading) client.setScreen(this);
			tab(Tab.PRESETS);
			workshop=null;
		}
		uploading=null;
	}

	private void previewFailed(String reason) {
		estimating=false;
		previewError=reason.isBlank()?"未取得预览":reason;
		portion=null;
		portionScene=null;
	}

	void expire() {
		if (pending!=null && System.currentTimeMillis()-since>(pending.action()==AUTO ? 240000 : 90000)) {
			if (pending.action()==PREVIEW && requestRevision==revision) previewFailed("预览超时");
			pending=null;
			queued=null;
			restoring=null;
			uploadDone(false);
			toast("操作超时，请刷新工程确认状态");
		}
	}

	@Override
	public void tick() {
		playback.tick();
		if (backupIn==1 && drag==Drag.IDLE) flush();
		else if (backupIn>1) backupIn--;
		expire();
		if (pending != null || modal() || drag != Drag.IDLE) return;
		if (queued!=null) {
			Request next=queued;
			queued=null;
			if (next.draft().equals(draft())) perform(next);
			else toast("草稿已变更，请重新确认操作");
			return;
		}
		if (listingDue) { listingDue=false; refresh(); return; }
		if (countdown < -1) countdown++;
		else if (countdown==-1 && !dirty) { countdown=0; send(GET); }
		else if (countdown > 0 && --countdown == 0 && edit.points.size() >= 2) {
			if (localMode) calculateWindow();
			else send(PREVIEW);
		}
		else if (tab==Tab.WORK && project!=null && !dirty &&
				(project.stage()==Stage.BUILDING || project.stage()==Stage.BUILT) && --refreshIn<=0) {
			refreshIn=100;
			// Poll summaries only. Fetch the block plan when the construction state changes.
			send(LIST);
		}
	}

	void receive(Reply r) {
		if (pending == null || pending.action() != r.action() || pending.sequence()!=r.sequence()) return;
		Request sent = pending;
		pending = null;
		var restore=restoring;
		restoring=null;
		if (r.action()==MAP) {
			if (client.currentScreen instanceof NetworkScreen n) n.receive(r);
			return;
		}
		if (r.action()==ARCHIVES) {
			browser.receive(r,Integer.parseInt(sent.text()));
			return;
		}
		if (r.action()==LIST && r.projects()!=null) browser.livePage(sent.text(),r.more());
		if (r.view()!=null && (r.action()==SAVE || r.action()==SUBMIT || r.action()==AMEND))
			browser.exitArchive();
		catalog=ViewUpdates.catalog(catalog,r);
		if (r.presets()!=null || op!=r.op()) {
			sets.keySet().removeIf(id->{
				if (id.equals("default")) return false;
				var item=find(id);
				return item==null || item.shelved();
			});
		}
		op = r.op();
		if (r.action()==LIST && r.projects()!=null && project!=null && !dirty && !ProjectPanel.archived(project)) {
			for (var s:r.projects()) if (s.id().equals(project.id()) && s.version()==project.version()) {
				boolean changed=project.stage()!=s.stage();
				project=s;
				if (changed) countdown=-3;
			}
		}
		feedback = Objects.requireNonNullElse(r.message(), "");
		if (!feedback.isEmpty() && (r.action() != PREVIEW || r.view() == null)) toast(feedback);
		if (workshop != null && client.currentScreen == workshop) workshop.toast(feedback);
		if (r.action() == DOWNLOAD && r.files() != null && !r.files().isEmpty())
			decode(download, inspecting, r.files(), r.edits());
		if (r.action()==UPLOAD) uploadDone(r.presets()!=null && r.presets().stream()
			.anyMatch(p->p.mine() && p.title().equals(sent.text()) && !knownPresets.contains(p.id())));
		if (requestRevision!=revision) return;
		if (r.action()==AUTO) {
			auto.receive(sent.draft(),r.routes()==null?List.of():r.routes());
			return;
		}
		if (r.action()==PREVIEW && sent.sequence()==portionSequence) {
			portionSequence=-1;
			if (!localMode) return;
			if (r.view()==null || !sent.draft().equals(r.view().info().draft())) { previewFailed(feedback); return; }
			estimating=false;
			portion=r.view();
			portionScene=new Blueprint(portion);
			cam.fit(portionScene.bounds());
			toast("局部核算完成 · 清单限选段，送审仍按全线");
			return;
		}
		if (r.view() == null) {
			if (r.action()==PREVIEW) previewFailed(feedback);
			return;
		}
		var info=r.view().info();
		if (!sent.id().isEmpty() && !info.id().equals(sent.id())) {
			if (r.action()==PREVIEW) previewFailed("工程已变化，请重新试算");
			return;
		}
		if (r.action()==SALVAGE) {
			if (repairScene!=null && repairScene.removalUntil!=0) { repairScene=null; projection=false; }
			panel.salvage(project,r.view(),sent);
			return;
		}
		if (r.action()==DESIGN || r.action()==TEAM && sent.text().startsWith("phases ")) {
			if (project!=null && info.id().equals(project.id()) && info.version()==project.version() && saved!=null && info.draft().equals(project.draft())) {
				saved=ViewUpdates.withTeam(saved,r.view().team());
				if (!dirty && view!=null) view=ViewUpdates.withTeam(view,r.view().team());
			}
			return;
		}
		if (r.action()==HISTORY) {
			var merged=ViewUpdates.history(view,r.view());
			if (merged==null || sent.version()!=merged.beforeVersion()) { toast("工程版本已变化，请刷新"); return; }
			if (view==saved) saved=merged;
			view=merged;
			panel.configurationChanges(view);
			if (view.beforeCells().isEmpty()) toast("上一版没有方块记录");
			else compare(requestedCompare);
			return;
		}
		if (r.action()==GIVE && r.view().plan()==null) {
			View updated=ViewUpdates.materials(saved,r.view());
			if (updated==null) { countdown=-3; return; }
			saved=updated;
			project=info;
			if (!dirty) show(saved,savedScene);
			return;
		}
		if (r.action()==CHECK && (dirty || compare!=Compare.CURRENT)) {
			if (project!=null && info.version()==project.version() && project.id().equals(info.id())) {
				strategies.surveyed(r.view());
				saved=r.view();
				savedScene=new Blueprint(saved);
				project=info;
				toast("复核 v"+info.version()+" 完成 · 本地编辑和对照已保留");
			}
			return;
		}
		boolean commit=switch(r.action()) {
			case SAVE,AMEND,SUBMIT -> true;
			default -> false;
		};
		if (r.action()!=GET && !commit && r.action()!=RETIRE && r.action()!=CANCEL && r.action()!=REJECT && info.version()!=sent.version()) return;
		if (r.action() == PREVIEW && (!mayReplan() || !draft().equals(sent.draft()))) { previewFailed("草稿已变化，请重新试算"); return; }
		if (r.action()==PREVIEW) strategies.remember(r.view());
		else if (r.action()==CHECK || r.action()==GET || r.action()==AUDIT) strategies.surveyed(r.view());
		boolean replace=r.action()==GET || commit || project!=null && !info.draft().equals(project.draft()) && !dirty;
		if (replace || r.action()!=PREVIEW) {
			if (dirty && !replace) return;
			saved=r.view();
			savedScene=new Blueprint(saved);
			project=info;
			if (replace) {
				lastEdit=null;
				if (dirty) backups.checkpoint(project,draft());
				finishPen();
				edit.reset(project.draft());
				marker=null;
				backups.saved();
				backupIn=0;
				baseline=draft();
				dirty=false;
				revision++;
			}
		}
		show(r.view(),r.action()==PREVIEW?new Blueprint(r.view()):savedScene);
		if (r.action()==GET) {
			resetTools();
			boxTool=false;
			fit();
			tab(Tab.WORK);
			if (restore!=null) {
				if (restore.version()==project.version() && project.id().equals(restore.project()) && editing()) recover(restore);
				else toast("原工程版本或权限变动，可从工程页恢复为新工程");
			}
		}
	}

	private void show(View next,Blueprint model) {
		if (next!=null) checks.observe(next);
		playback.stop();
		if (repairScene!=null) projection=false;
		repairScene=null;
		localMode=false;
		portionScene=null;
		portion=null;
		previewError="";
		panel.configurationChanges(next);
		if (view==null || next==null || !view.info().id().equals(next.info().id()) ||
				view.info().version()!=next.info().version()) {
			pages.clear();
			pagedSelection=-1;
		}
		compareRevision++;
		computingDiff=false;
		estimating=false;
		view=next;
		scene=model;
		prior=null;
		changes=null;
		compare=Compare.CURRENT;
		if (view==null) {
			junctions=Map.of();
			return;
		}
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
	}

	int pageOf(String key,int size,int count) {
		if (size<=count) return 0;
		int last=(size-1)/count, current=Math.min(last,pages.getOrDefault(key,0));
		label(key+" "+(current+1)+" / "+(last+1),MUTED);
		pair("上一页",()->pages.put(key,current>0?current-1:last),"下一页",()->pages.put(key,current<last?current+1:0));
		return current*count;
	}

	String previousName() {
		return view!=null && view.beforeVersion()>0?"v"+view.beforeVersion():"上一版";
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
			var latest=find(id);
			if (latest==null || latest.shelved()) { toast("该预设已归档或无权访问"); return; }
			sets.put(id,items);
			while (sets.size()>4) {
				String evict=sets.keySet().stream().filter(k->!k.equals("default") && !k.equals(edit.preset)).findFirst().orElseThrow();
				sets.remove(evict);
			}
			if (inspect && mc.currentScreen==this) {
				var item=find(id);
				if (item==null) return;
				var inspectScreen=new Workshop(this,item.title(),files,edits,item.mine(),items);
				if (item.mine() && workshop!=null && (workshop.dirty() || uploading!=null)) {
					toast("请先上传或清空当前工坊草稿");
					return;
				}
				if (item.mine()) workshop=inspectScreen;
				mc.setScreen(inspectScreen);
			}
		},mc);
	}

	Summary project() { return project; }

	void applyRoute(Draft data) { applyDraft(data); }

	void applyDraft(Draft data) {
		finishPen();
		if (data.points().size()>256 || data.points().stream().anyMatch(p->!valid(p.pos()))) {
			toast("路线超出控制点数量或本维度边界");
			return;
		}
		if (!editing()) { toast("当前版本不可编辑"); return; }
		clearWindow();
		change(()->edit.load(data));
		chart.reset();
		clip.reset();
		marker=null;
		cam.fit(edit.points.stream().map(Point::pos).toList());
	}

	void openMap() {
		if (pending!=null || queued!=null) { toast("请等待当前请求完成"); return; }
		client.setScreen(new NetworkScreen(this));
	}

	void reference(Line line) {
		if (!dimension.equals(line.info().dimension())) { toast("参考线不在本维度"); return; }
		if (line.path().size()<2) { toast("参考线没有有效中心线"); return; }
		reference=line;
		snapEnabled=true;
		cam.fit(line.path());
		clip.reset();
		tab(Tab.ROUTE);
		toast("已加载参考线 · 点击蓝线按实测高度吸附");
	}

	void open(Summary next) {
		if (client.currentScreen!=this) client.setScreen(this);
		if (!dimension.equals(next.dimension())) { toast("请前往 "+next.dimension()); return; }
		leaveDraft(()->perform(new Request(GET,next.id(),next.version(),null,"",Map.of(),List.of())));
	}

	void repairProjection(List<Cell> cells) {
		repairProjection(cells,0);
	}

	void repairProjection(List<Cell> cells,long removalUntil) {
		if (view==null || dirty || cells==null || cells.isEmpty()) {
			toast(removalUntil==0?"请先巡检并选择需维修的区域":"请先刷新已保存工程的回收清单");
			return;
		}
		clearWindow();
		repairScene=new Blueprint(view,cells,true);
		repairScene.removalUntil=removalUntil;
		clip.reset();
		projection=true;
		toast(removalUntil==0?"维修投影 · "+cells.size()+" 格，点「投影」显隐，检查页可切回全线":
			"回收核对 · "+cells.size()+" 格，红框仅供核对，过期后请重新检查");
	}

	Draft draft() {
		return edit.snapshot();
	}

	@Override
	public void removed() {
		transform.cancel();
		for (var p:panes) if (p!=primary) p.ground.close();
		super.removed();
		if (drag!=Drag.IDLE) mouseReleased(0,0,-1);
		flush();
	}

	void flush() {
		if (backupIn<=0) return;
		backupIn=0;
		if (dirty) backups.write(project,draft());
		else backups.saved();
	}

	private void fit() {
		if (layers.isolated()) layers.isolate(this,cam);
		chart.reset();
		clip.reset();
		var all=new ArrayList<BlockPos>();
		for (Point point:edit.points) all.add(point.pos());
		if (scene!=null) all.addAll(scene.bounds());
		if (compare!=Compare.CURRENT && prior!=null) all.addAll(prior.bounds());
		if (compare==Compare.CHANGES && changes!=null) all.addAll(changes.bounds());
		for (var pane:visiblePanes()) {
			pane.history.mark(pane.camera);
			if (all.isEmpty()) pane.camera.focus(client.player.getBlockPos()); else pane.camera.fit(all);
		}
	}

	void locate(BlockPos p) {
		if (edit.selected<0) workY=p.getY();
		clip.reveal(p);
		marker = p;
		active.history.mark(cam);
		cam.focus(p);
		cam.zoom = Math.max(9, cam.zoom);
		synchronizeFocus(List.of(p));
	}

	private void zoomToBlock() {
		if (edit.selected>=0 && compare==Compare.CURRENT) {
			var point=edit.points.get(edit.selected).pos();
			if (clip.contains(point)) cam.focus(point);
		}
		cam.zoom=Math.max(16,cam.zoom);
	}

	private boolean mayReplan() {
		return dirty || project==null || project.stage()==Stage.DRAFT || project.stage()==Stage.RETURNED;
	}

	boolean valid(BlockPos p) {
		return client.world!=null && !client.world.isOutOfHeightLimit(p)
			&& client.world.getWorldBorder().contains(p) && BlockPos.fromLong(p.asLong()).equals(p);
	}

	boolean freeMaterials() {
		return op && client.player!=null && client.player.isCreative();
	}

	boolean editing() {
		if (queued!=null || compare!=Compare.CURRENT || ProjectPanel.archived(project)) return false;
		if (pending != null && pending.action() != PREVIEW && pending.action() != LIST) return false;
		if (project == null) return true;
		if (DesignPanel.shared(project)) return DesignPanel.editable(project,saved);
		if (op && project.stage() == Stage.REVIEW) return true;
		return project.mine() && switch (project.stage()) {
			case DRAFT, RETURNED, READY, WAITING, PAUSED, LOADED, OPEN, RETIRED -> true;
			default -> false;
		};
	}

	private void checkpoint() {
		dragBase=draft();
		edit.remember(dragBase);
		dragView=view;
	}

	boolean change(Runnable action) {
		if (!editing()) {
			toast("当前版本只读，或操作尚未结束");
			return false;
		}
		Draft original=draft();
		edit.remember(original);
		try {
			action.run();
			draft().validateBranches();
			layers.validate(original,draft());
		} catch (IllegalArgumentException bad) {
			if (!draft().equals(original)) edit.rollback(original);
			toast("输入无效 · "+bad.getMessage());
			return false;
		}
		if (edit.changed(original)) changed();
		return true;
	}

	private void changed() {
		lastEdit=null;
		layers.changed();
		quick=-1;
		playback.stop();
		previewError="";
		portion=null;
		portionScene=repairScene=null;
		revision++;
		compareRevision++;
		computingDiff=false;
		dirty = !baseline.equals(draft());
		backupIn=12;
		if (!dirty) {
			countdown=0;
			show(saved,savedScene);
			return;
		}
		estimating=true;
		if(edit.points.size()<2) { estimating=false; scene=null; localMode=false; }
		view = null;
		prior=null;
		changes=null;
		compare=Compare.CURRENT;
		junctions = Map.of();
		countdown = 7;
	}

	private void back() { restoreHistory(false); }

	private void restoreHistory(boolean forward) {
		if (drag!=Drag.IDLE || !editing()) return;
		try {
			if (!edit.restore(forward,layers::validate)) return;
		} catch (IllegalArgumentException blocked) {
			toast(blocked.getMessage());
			return;
		}
		branch=false;
		marker=null;
		changed();
	}

	void leaveDraft(Runnable next) {
		if (pending != null || queued!=null) toast("请等待服务端响应");
		else if (dirty) confirm("此操作会放弃未保存的编辑，继续？", next);
		else next.run();
	}

	private void renameJunction(BlockPos pos) {
		renameJunction(pos,false);
	}

	private void renameJunction(BlockPos pos,boolean force) {
		int index = -1;
		for (int i = 0; i < edit.points.size(); i++) if (edit.points.get(i).pos().equals(pos)) { index=i; break; }
		final int at = index;
		String value = edit.names.getOrDefault(pos.asLong(),at<0?"":edit.points.get(at).junction().strip());
		input("路口名 · 自动生成直行、左转和右转牌", value, name -> change(() -> {
			if (at>=0 && (force || !edit.points.get(at).junction().isEmpty())) {
				Point point = edit.points.get(at);
				edit.points.set(at, new Point(pos, false, point.xFirst(), name.isEmpty() ? " " : name));
			}
			edit.names.put(pos.asLong(), name);
		}));
	}

	private boolean add(BlockPos pos, int at) {
		if (!editing() || !valid(pos)) { toast("不可编辑或坐标越界"); return false; }
		if (edit.points.size()>=256) { toast("单项工程最多 256 个控制点"); return false; }
		return change(()->edit.insert(pos,at));
	}

	private void height(int y) {
		if (client.world.isOutOfHeightLimit(y))
			throw new IllegalArgumentException("本维度 Y 范围 "+client.world.getBottomY()+" 至 "+(client.world.getTopY()-1));
		edit.height(y,this::valid);
	}

	private void delete() {
		if (edit.selected>=0) change(edit::delete);
	}

	private static BlockPos parse(String s) {
		String[] xyz = s.split("[,，\\s]+");
		if (xyz.length != 3) throw new IllegalArgumentException("请输入 X Y Z");
		return new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
	}

	private int layer() { return edit.selected < 0 ? workY : edit.points.get(edit.selected).pos().getY(); }

	// The editor can keep an old mesh visible while the current route has no usable preview.
	ProjectionState projectionState() {
		if (repairScene!=null && repairScene.removalUntil!=0 && System.nanoTime()>=repairScene.removalUntil) {
			repairScene=null;
			projection=false;
		}
		if (compare != Compare.CURRENT) return ProjectionState.COMPARING;
		if (localMode) return ProjectionState.PARTIAL;
		if (estimating) return ProjectionState.CALCULATING;
		if (!previewError.isEmpty()) return ProjectionState.FAILED;
		if (scene == null || view == null) return ProjectionState.MISSING;
		return projection ? ProjectionState.VISIBLE : ProjectionState.HIDDEN;
	}

	void project(net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext context) {
		if (projectionState() == ProjectionState.VISIBLE)
			(repairScene==null?scene:repairScene).project(context,layers.clearance,clip);
		else ZonghengClient.PROJECTION.close();
	}

	void compare(Compare mode) {
		if (mode==Compare.CHANGES && computingDiff) return;
		long targetRevision=++compareRevision;
		computingDiff=false;
		if (mode==Compare.CURRENT) {
			compare=mode;
			if (!dirty && saved!=null && view!=saved) show(saved,savedScene);
			return;
		}
		playback.stop();
		clearWindow();
		if (view.beforeCells()==null || view.beforeCells().isEmpty()) {
			if (pending!=null || queued!=null) { toast("请等待上一项操作完成"); return; }
			if (view.beforeVersion()<=0 || project==null) { toast("上一版只有控制线记录"); return; }
			requestedCompare=mode;
			perform(new Request(HISTORY,project.id(),view.beforeVersion(),null,Integer.toString(project.version()),Map.of(),List.of()));
			return;
		}
		if (mode==Compare.BEFORE && prior==null) prior=new Blueprint(view.beforeCells());
		if (mode==Compare.CHANGES && changes==null) {
			View source=view;
			computingDiff=true;
			toast("计算逐格差异…");
			CompletableFuture.supplyAsync(()->Blueprint.differences(source.beforeCells(),source.plan().cells()))
				.whenCompleteAsync((result,error)->{
					if(source!=view || targetRevision!=compareRevision) return;
					computingDiff=false;
					if(error!=null) { toast("差异计算失败，请刷新重试"); return; }
					changes=result;
					compare=Compare.CHANGES;
				},client);
			return;
		}
		compare=mode;
		if (mode==Compare.CHANGES) toast("绿新增 · 红撤出 · 黄替换，含净空");
	}

	private void toggleCutaway() {
		if (clip.cutaway()) clip.cutAt(Integer.MAX_VALUE);
		else {
			clip.cutAt(layer());
			layers.surface=true;
			toast("地下透视 · 隐藏 Y "+layer()+" 以上的设计，蓝色表示上方地表");
		}
	}

	private void startPlayback() {
		if (view==null || compare!=Compare.CURRENT || view.plan().cells().isEmpty()) {
			toast("请先取得完整预览");
			return;
		}
		clearWindow();
		playback.start(view);
		tab(Tab.ROUTE);
	}

	private void clearWindow() {
		if (!localMode) return;
		localMode=false;
		portion=null;
		portionScene=null;
		estimating=false;
		previewError="";
		if (view==null && edit.points.size()>=2) {
			estimating=true;
			countdown=1;
		}
	}

	private void calculateWindow() {
		if (pending!=null || queued!=null || !editing()) {
			toast("请先等待当前请求完成");
			return;
		}
		Draft selected;
		try {
			selected=edit.window();
			portionStart=edit.size()>1?edit.first():edit.leg();
		} catch (IllegalArgumentException bad) {
			if (localMode) previewFailed(bad.getMessage());
			toast(bad.getMessage());
			return;
		}
		playback.stop();
		localMode=true;
		portion=null;
		portionScene=null;
		var request=new Request(PREVIEW,project==null?"":project.id(),project==null?0:project.version(),
			selected,"",Map.of(),List.of());
		portionSequence=request.sequence();
		perform(request);
	}

	private void windowRows() {
		pair("重算选段",this::calculateWindow,"返回全线",this::clearWindow);
		if (portion==null) return;
		label("局部 "+(portion.info().draft().points().size()-1)+" 段 · "+portion.plan().cells().size()+" 格",TEAL);
		label("手拆 "+portion.blocked().size()+" · 待查 "+portion.unknown().size(),GOLD);
		paragraph("当前只核算选段。接缝、变体、桥端和总价以全线复核为准。",MUTED);
		int i=pageOf("局部问题",portion.plan().issues().size(),3);
		for (var issue:portion.plan().issues().subList(i,Math.min(i+3,portion.plan().issues().size()))) {
			paragraph(issue.reason(),issue.blocking()?RED:GOLD);
			if (issue.pos()!=null) row("定位 "+issue.pos().toShortString(),()->locate(issue.pos()));
		}
		var costs=new ArrayList<>(new TreeMap<>(portion.need()).entrySet());
		int start=pageOf("局部材料",costs.size(),5);
		for (var entry:costs.subList(start,Math.min(start+5,costs.size()))) {
			var item=net.minecraft.registry.Registries.ITEM.get(new net.minecraft.util.Identifier(entry.getKey()));
			label(item.getName().getString()+" × "+entry.getValue(),WHITE);
		}
	}

	private void copy() {
		if (compare!=Compare.CURRENT || !editing()) return;
		try {
			clipboard=edit.copy();
			toast("已复制 "+(clipboard.points().size()-1)+" 段 · Ctrl+V 粘贴到指针处");
		} catch (IllegalArgumentException bad) { toast(bad.getMessage()); }
	}

	private void paste(BlockPos pos) {
		if (clipboard==null) { toast("请先复制路段"); return; }
		change(()->edit.paste(clipboard,pos,this::valid));
	}

	private BlockPos snappedPoint(double x,double y,boolean moving) {
		var target=cam.ground(x,y,layer());
		if (!snapEnabled && !(moving && hasShiftDown())) return target;
		if (layers.references() && reference!=null) {
			var hit=canvas.snapReference(reference.path(),reference.pathBreaks(),x,y);
			if (hit!=null) return hit;
		}
		var onLine=canvas.snapToRoute(moving ? dragView : view,x,y,moving);
		return onLine!=null?onLine:canvas.align(target,moving?edit.selected:edit.points.size());
	}

	private void selectionOverlay() {
		if (drag==Drag.BOX) {
			int x=(int)Math.min(boxX,mx),y=(int)Math.min(boxY,my);
			int w=(int)Math.abs(boxX-mx)+1,h=(int)Math.abs(boxY-my)+1;
			g.fill(x,y,x+w,y+h,0x4057dec4);
			g.drawBorder(x,y,w,h,TEAL);
		}
		if (snapped!=null && !cam.blockScale()) {
			int x=cam.px(snapped),y=cam.py(snapped);
			g.drawBorder(x-7,y-7,15,15,Blueprint.EMPTY);
			text(snapped.toShortString(),x+9,y-10,Blueprint.EMPTY);
		}
	}

	private String cursorCaption(Blueprint shown) {
		if ((drag==Drag.POINT || drag==Drag.HEIGHT) && edit.selected>=0) {
			var p=edit.points.get(edit.selected).pos();
			if (cam.blockScale()) cam.cursor(g,p,GOLD);
			String caption="落点 "+p.toShortString();
			if (dragBase!=null) {
				var delta=p.subtract(dragBase.points().get(edit.selected).pos());
				caption+=" · 移动 "+delta.toShortString();
			}
			return caption;
		}
		if (!cam.inside(mx,my) || modal() || chart.contains(mx,my)) return dimension;
		if (cam.modelScale() && shown!=null && shown.hover!=null)
			return "方块 "+shown.hover.pos().toShortString()+" · "+shown.hover.state().getBlock().getName().getString();
		var p=workPoint(mx,my);
		if (p==null) return "工作面与视线平行 · 切换工作面或旋转";
		if (!pen && cam.blockScale() && tab==Tab.ROUTE && editing() && drag==Drag.IDLE && !playback.active() && !cam.orbit) {
			if (snapEnabled) p=snappedPoint(mx,my,false);
			if (clip.contains(p)) cam.cursor(g,p,Blueprint.EMPTY);
		}
		String caption=WorkPlane.name(normal())+" · "+p.toShortString();
		if (layers.surface && cam.blockScale()) {
			var surface=Blueprint.surfaceHeight(p);
			caption+=surface==null?" · 地表未知":" · 地表 Y "+surface;
		}
		return caption;
	}

	private void bind(Pane pane) {
		active=pane;
		cam=pane.camera;
		canvas=pane.drawing;
		tools=pane.handles;
	}

	private boolean multi() { return split && !maximized; }

	private List<Pane> visiblePanes() {
		return multi()?quad?panes:panes.subList(0,2):List.of(active);
	}

	private String paneName() {
		if (!multi()) return maximized?"聚焦":"单窗";
		if (stacked) return active==primary?"上窗":"下窗";
		return (quad?active.camera.slot>=2?"下":"上":"")+(active.camera.slot%2==0?"左":"右")+"窗";
	}

	private void layoutViews() {
		int min=Math.min(104,mapW/3);
		divider=Math.max(min,Math.min(mapW-min,(int)Math.round(mapW*ratio)));
		int bound=Math.min(82,mapH/3);
		rowDivider=HEADER+Math.max(bound,Math.min(mapH-bound,(int)Math.round(mapH*rows)));
		for (var pane:visiblePanes()) {
			int i=pane.camera.slot;
			boolean right=multi() && !stacked && i%2==1,lower=multi() && (quad && i>=2 || stacked && i==1);
			int x=right?divider+2:0,y=lower?rowDivider+2:HEADER;
			int r=multi() && !stacked && !right?divider-1:mapW;
			int b=multi() && (quad || stacked) && !lower?rowDivider-1:HEADER+mapH;
			pane.camera.layout(x,y,r-x,b-y);
			pane.compass.layout(pane.camera,y+(lower || r>=312 || multi()?3:44));
		}
	}

	private void toggleSplit() {
		layers.leaveLocal();
		maximized=false;
		cam.finishTransition();
		if (!split) {
			secondary.camera.restore(primary.camera.snapshot());
			secondary.camera.orbit=true;
			secondary.plane=primary.plane;
			primary.camera.orbit=false;
			primary.plane=WorkPlane.AUTO;
			split=true;
			bind(secondary);
		} else {
			primary.plane=active.plane;
			if (active!=primary) primary.camera.restore(cam.snapshot());
			bind(primary);
			split=stacked=quad=false;
		}
		layoutViews();
	}

	private void stackViews() {
		if (quad) toggleSplit();
		if (!split) toggleSplit();
		maximized=false;
		stacked=!stacked;
		layoutViews();
	}

	private void toggleQuad() {
		if (quad) { toggleSplit(); return; }
		if (!split) toggleSplit();
		maximized=false;
		quad=true;
		stacked=false;
		primary.camera.orbit=false;
		primary.plane=WorkPlane.AUTO;
		for (var pane:List.of(front,side)) {
			pane.camera.restore(cam.snapshot());
			pane.camera.projection(false);
			pane.camera.align(pane==front?2:0,1);
			pane.camera.finishTransition();
			pane.plane=WorkPlane.AUTO;
			pane.history.clear();
		}
		layoutViews();
	}

	private void maximize() {
		if (!split) { sidebar(); return; }
		maximized=!maximized;
		layoutViews();
	}

	private void sidebar() {
		collapsed=!collapsed;
		mapW=collapsed?width:width-sideW;
		layoutViews();
	}

	@Override protected void init() {
		super.init();
		if (collapsed) mapW=width;
		layoutViews();
	}

	private void paneAt(double x,double y) {
		if (!multi() || chart.contains(x,y)) return;
		for (var p:visiblePanes()) if (p.camera.inside(x,y)) { bind(p); return; }
	}

	private int normal() { return active.plane.normal(cam,edit.points,edit.leg()); }

	private BlockPos workPoint(double x,double y) {
		int i=pen?source():edit.selected;
		var origin=i>=0?edit.points.get(i).pos():cam.pivot()!=null?cam.pivot():
			new BlockPos((int)Math.round(cam.x),workY,(int)Math.round(cam.z));
		return WorkPlane.project(cam,x,y,normal(),normal()==1?origin.withY(layer()):origin);
	}

	private void selectPlane(WorkPlane plane) {
		active.plane=plane;
		if (plane==WorkPlane.AUTO) return;
		align(normal(),1);
	}

	private void align(int axis,int sign) {
		active.history.mark(cam);
		cam.align(axis,sign);
	}

	private void synchronizeFocus(List<BlockPos> positions) {
		if (!syncFocus || !multi()) return;
		for (var pane:visiblePanes()) if (pane!=active) {
			pane.history.mark(pane.camera);
			if (positions.size()==1) pane.camera.focus(positions.get(0));
			else pane.camera.fit(positions);
			if (syncPivot && cam.pivot()!=null) pane.camera.pin(cam.pivot());
		}
	}

	private void history(boolean forward) {
		if (!active.history.go(cam,forward)) toast("没有更多视角记录");
	}

	int detailDistance() { return cam.detailDistance; }

	void cycleDetailDistance(ToolScreen screen) {
		int next=cam.detailDistance==MapCamera.MAX_DETAIL?MapCamera.DEFAULT_DETAIL:cam.detailDistance+1;
		for (var pane:panes) pane.camera.detailDistance=next;
		screen.toast("3D 精细距离 "+next+"× · 点击循环 3–8 倍 · 保存工作区可记住设置");
	}

	private void saveWorkspace() {
		var path=backups.workspace();
		if (path==null) { toast("当前世界无法保存本地布局"); return; }
		panes.forEach(p->p.camera.finishTransition());
		var workspace=new Workspace(quad?4:split?2:1,cam.slot,ratio,rows,panes.stream().map(p->p.camera.snapshot()).toList(),
			panes.stream().map(p->p.plane).toList(),syncPivot,syncFocus,crosshair,beginner,keyMap,stacked,clickFocus,stats,adaptive,
			cam.detailDistance);
		try {
			LocalDrafts.writeFile(path,workspace);
			toast("本机布局已保存 · 进入本维度自动恢复");
		} catch (Exception e) { toast("工作区写入失败 · "+e.getMessage()); }
	}

	private void restoreWorkspace(boolean manual) {
		try {
			var ws=Workspace.load(backups.workspace());
			if (ws==null) { if (manual) toast("请先保存工作区"); return; }
			layers.leaveLocal();
			for (var pane:panes) {
				pane.camera.restore(ws.cameras().get(pane.camera.slot));
				pane.camera.detailDistance=ws.detailDistance();
				pane.plane=ws.planes().get(pane.camera.slot);
				pane.history.clear();
			}
			keyMap.clear();
			keyMap.putAll(ws.keys());
			bind(panes.get(ws.active()));
			split=ws.count()>1;
			quad=ws.count()==4;
			stacked=ws.stacked() && ws.count()==2;
			clickFocus=ws.clickFocus();
			stats=ws.stats();
			adaptive=ws.adaptive();
			maximized=false;
			ratio=ws.ratio();
			rows=ws.rows();
			syncFocus=ws.syncFocus();
			syncPivot=ws.syncPivot();
			crosshair=ws.crosshair();
			beginner=ws.beginner();
			if (manual) layoutViews();
		} catch (Exception bad) { toast("工作区损坏，保留当前布局"); }
	}

	private Blueprint shownScene() {
		if (!layers.model() || layers.filtered() && view==null && portionScene==null) return null;
		return switch(compare) {
			case BEFORE -> prior;
			case CHANGES -> changes;
			case CURRENT -> portionScene==null?scene:portionScene;
		};
	}

	private void drawPane(boolean selected,RouteTools transformTools) {
		int left=cam.left(),right=left+cam.width();
		int top=cam.top(),bottom=top+cam.height();
		g.enableScissor(left,top,right,bottom);
		g.fillGradient(left,top,right,bottom,0xff182a32,0xff101920);
		if (layers.surface && !lightweight) active.ground.render(this,cam,clip);
		boolean overlayGrid=cam.blockScale() && !cam.orbit && detailed && compare!=Compare.CHANGES;
		if (layers.grid && !overlayGrid) cam.grid(g,layer());
		Blueprint shown=shownScene();
		boolean stale=estimating || !previewError.isEmpty();
		if (shown != null) shown.render(this,cam,detailed && !lightweight && compare!=Compare.CHANGES,layers.modelClip(),
			layers.clearance || compare==Compare.CHANGES,stale,playback);
		g.getMatrices().push();
		g.getMatrices().translate(0,0,350);
		if (layers.grid && overlayGrid) cam.grid(g,layer());
		String location=selected?cursorCaption(shown):"";
		if (layers.references() && reference!=null && compare==Compare.CURRENT) canvas.reference(reference);
		if (compare!=Compare.CURRENT) canvas.lines(view.before().points(), true,List.of());
		if (compare!=Compare.BEFORE) canvas.lines(edit.points,false,
			view==null || stale || localMode ? List.of() : view.plan().centers());
		if (compare==Compare.CURRENT) {
			team.overlay(project,saved,canvas);
			layers.modeling.draw(this,cam);
		}
		if (estimating) canvas.sketch();
		if (tab==Tab.ROUTE && editing() && !localMode && !layers.isolated() && !playback.active()) auto.overlay(cam);
		canvas.handles(compare==Compare.BEFORE?view.before().points():edit.points,compare==Compare.BEFORE,
			compare==Compare.CURRENT?junctions:Map.of());
		checks.draw(this,cam,view,compare==Compare.CURRENT && !localMode);
		if (selected) selectionOverlay();
		String toolCaption="";
		int toolColor=GOLD;
		boolean pointer=selected && cam.inside(mx,my) && !chart.contains(mx,my) && !modal() && !active.compass.contains(mx,my);
		if (transform.active()) {
			transform.preview(this,cam,transformTools,clip,mx,my);
			toolCaption=transform.caption();
			toolColor=transform.invalid()?RED:GOLD;
		} else if (selected && editing() && !rulers.active && !modal() && !playback.active() && !chart.contains(mx,my)) {
			if (pen && drag==Drag.IDLE && pointer && workPoint(mx,my)!=null) {
				Stroke path=stroke(mx,my);
				try {
					edit.checkStroke(source(),branch,path.corner(),path.to(),this::valid);
					tools.preview(this,path,true);
					toolCaption=(branch?"支线 · ":"")+path.caption();
				} catch (IllegalArgumentException blocked) {
					tools.preview(this,path,false);
					toolColor=RED;
					toolCaption=blocked.getMessage();
				}
			} else if (drag==Drag.MOVE) {
				toolCaption=dragLabel;
				if (edit.selected>=0 && !move.segment() && move.base().points().size()==edit.points.size()) {
					var p=edit.points.get(edit.selected).pos();
					tools.gizmo(this,new Node(edit.selected,p,false),move.axis());
				}
				if (snapped!=null && edit.selected>=0) cam.line(g,snapped,edit.points.get(edit.selected).pos(),1,Blueprint.EMPTY);
			} else if (drag==Drag.IDLE && cam.orbit && pointer && !pen && edit.size()<=1 && !boxTool && quick<0) {
				var node=tools.active(mx,my);
				Axis axis=node==null?null:tools.pickAxis(node,mx,my);
				if (node!=null) tools.gizmo(this,node,axis);
				if (axis!=null) {
					boolean fixed=!node.bend() && (edit.shared(node.index()) || edit.points.get(node.index()).station()
						|| !edit.points.get(node.index()).junction().isEmpty() || junctions.containsKey(node.pos()));
					toolCaption=(fixed?"已锁定":axis==Axis.PLANE?"水平移动":"沿 "+axis+" 轴移动")+" · "+node.pos().toShortString();
				} else if (tab==Tab.ROUTE && cam.inside(mx,my) && my>HEADER+42) {
					var hit=tools.pick(view,mx,my,layer(),false);
					if (hit!=null) {
						tools.highlight(this,hit);
						int run=Math.abs(hit.to().getX()-hit.from().getX())+Math.abs(hit.to().getZ()-hit.from().getZ());
						toolCaption=run+" 格 · 沿 "+hit.normal()+(tools.betweenCuts(hit)?" 绕行":" 横移")+" · 右键插点";
					} else if (cam.blockScale() && cam.canProject(mx,my,layer())) {
						var cursor=cam.ground(mx,my,layer());
						if (clip.contains(cursor)) cam.cursor(g,cursor,Blueprint.EMPTY);
					}
				}
			}
		}
		if (marker!=null && !layers.isolated() && clip.contains(marker) && !marker.equals(cam.pivot())) {
			if (cam.blockScale()) cam.frame(g,marker,marker,true,RED);
			else g.drawBorder(cam.px(marker)-8,cam.py(marker)-8,17,17,RED);
		}
		if (edit.points.isEmpty() && !rulers.active) {
			String prompt=cam.orbit&&!pen?"按 P 开始绘制":"点击地图设置起点";
			g.drawCenteredTextWithShadow(textRenderer,shorten(prompt,cam.width()-8),left+cam.width()/2,top+cam.height()/2-6,WHITE);
		}
		if (client.player != null) {
			var p = client.player.getBlockPos();
			g.drawBorder(cam.px(p)-2,cam.py(p)-2,5,5,TEAL);
		}
		BlockPos cursor=rulers.active && pointer && drag==Drag.IDLE?targetAt(mx,my):null;
		rulers.draw(this,cam,cursor);
		if (rulers.active && pointer) toolCaption=rulers.caption(cursor);
		if (cam.pivot()!=null && cam.visible(cam.pivot())) {
			int x=cam.px(cam.pivot()),y=cam.py(cam.pivot());
			g.drawBorder(x-5,y-5,11,11,GOLD);
			g.fill(x-8,y,x+9,y+1,GOLD);
			g.fill(x,y-8,x+1,y+9,GOLD);
		}
		if (multi()) {
			g.fill(left,top,right,top+2,selected?TEAL:0xff40545d);
			if (cross!=null && !selected && cam.visible(cross)) {
				int cx=cam.px(cross),cy=cam.py(cross);
				g.fill(left,cy,right,cy+1,0x705de5cb);
				g.fill(cx,top,cx+1,bottom,0x705de5cb);
				g.drawBorder(cx-3,cy-3,7,7,TEAL);
			}
			if (quad) {
				int x=left+(left==0 && !beginner?26:4);
				g.fill(x-2,top+4,x+16,top+15,0xcc101719);
				text(WorkPlane.name(normal()),x,top+5,selected?TEAL:MUTED);
			}
		}
		active.compass.draw(this,cam,!modal() && drag==Drag.IDLE);
		g.disableScissor();
		if (selected) drawCaption(location,toolCaption,toolColor);
		g.getMatrices().pop();
	}

	private void drawCaption(String location,String toolCaption,int toolColor) {
		int y = height - FOOT - 15;
		String caption = pending != null ? "正在同步…" : location;
		if (clip.cutaway()) caption="透视 Y≤"+clip.ceiling()+" · "+caption;
		if (repairScene!=null && projection) caption="专项投影 · "+repairScene.size()+" 格";
		if (playback.active()) caption="施工预演 · "+playback.status();
		if (localMode) caption=portion==null?"选段核算":"局部结果 · "+portion.plan().cells().size()+" 格";
		if (estimating) caption=(localMode?"选段":"全线")+"试算中 · 灰色为旧方案";
		if (drag==Drag.POINT || drag==Drag.HEIGHT) caption=location;
		if (!previewError.isEmpty()) caption="未能预览 · "+previewError;
		if (!toolCaption.isEmpty()) caption=toolCaption;
		if (compare==Compare.CURRENT && !localMode && !checks.status().isEmpty()) caption+=" · "+checks.status();
		if (compare!=Compare.CURRENT && toolCaption.isEmpty()) caption=compare==Compare.BEFORE ? "查看 "+previousName()+" · "+target() : "绿新增 · 红撤出 · 黄替换";
		if (layers.isolated()) caption="隔离 / · "+caption;
		if (stats) caption=Math.round(frameMs)+" ms · "+(lightweight?"简化 · ":"")+caption;
		if (split) caption=paneName()+" · "+caption;
		g.fill(0,y,mapW,y+15,0xbd0b1418);
		text(shorten(caption,mapW-10), 5,y+4,toolCaption.isEmpty()?MUTED:toolColor);
	}

	@Override
	void invalidateTerrain(net.minecraft.util.math.ChunkPos chunk) {
		for (var pane:panes) pane.ground.invalidate(chunk);
	}

	@Override CameraHistory panHistory() { return active.history; }

	@Override MapCamera panTarget() {
		if (keyCapture!=-1 || transform.active() || quick>=0 || objects.moving()) return null;
		return switch (drag) {
			case IDLE, ROTATE, PAN -> cam;
			case MIDDLE, COMPASS, RIGHT, DRAW -> moved ? cam : null;
			default -> null;
		};
	}

	@Override
	void draw() {
		long now=System.nanoTime();
		if (previousFrame!=0 && now-previousFrame<250_000_000L)
			frameMs=frameMs*.93+.07*(now-previousFrame)/1_000_000.0;
		previousFrame=now;
		layoutViews();
		if (!clickFocus && drag==Drag.IDLE && !modal() && !transform.active() && quick<0) paneAt(mx,my);
		boolean panning=panWithKeys();
		lightweight=adaptive && frameMs>40 && (panning || drag!=Drag.IDLE || now/1_000_000L-lastZoom<220);
		if (localMode && portion!=null) layers.prepare(portion,portionStart);
		else layers.prepare(compare==Compare.CURRENT?view:null);
		hint=transform.active()?"X/Y/Z 沿轴 · Shift+Y 水平面 · 输入格数 · 回车确认 · Esc 取消":
			pen?"左键落点 · Tab 切换折线 · L 定长 · Esc 收笔":
			rulers.active?"左键测量两点 · 右键撤回 · M 结束并保留 · 视图中清空":
			(cam.orbit?"WASD 平移 · ":"")+"中拖旋转 · Shift 中键定中心 · P 钢笔 · 空格搜索";
		cross=null;
		if (multi()) {
			Pane current=active;
			if (crosshair && cam.inside(mx,my) && !modal() && !chart.contains(mx,my) && drag==Drag.IDLE) {
				var node=tools.nearest(mx,my,null);
				cross=node==null?workPoint(mx,my):node.pos();
			}
			try {
				for (var pane:visiblePanes()) if (pane!=current) {
					bind(pane);
					drawPane(false,current.handles);
				}
			} finally { bind(current); }
		}
		drawPane(true,tools);
		g.getMatrices().push();
		g.getMatrices().translate(0,0,350);
		if (multi()) {
			if (quad || stacked) g.fill(0,rowDivider-1,mapW,rowDivider+2,drag==Drag.ROWS?GOLD:0xff42585d);
		}
		if (multi() && !stacked) {
			int bottom=height-FOOT-15;
			g.fill(divider-1,HEADER,divider+2,bottom,0xff42585d);
			int y=HEADER+mapH/2;
			g.fill(divider-1,y-11,divider+2,y+11,drag==Drag.DIVIDER?GOLD:TEAL);
		}
		boolean navigating=drag==Drag.MIDDLE || drag==Drag.COMPASS || drag==Drag.PAN || drag==Drag.ROTATE;
		if (!navigating && !multi()) {
			int b = Math.min(47,(mapW-12)/5);
			button(4,HEADER+4,b,cam.orbit ? (cam.perspective?"透视":"3D") : "俯视",cam.orbit,this::toggleOrbit);
			button(5+b,HEADER+4,b,"全线",false,this::fit);
			button(6+2*b,HEADER+4,b,"投影",projection,() -> projection=!projection);
			button(7+3*b,HEADER+4,b,detailed ? "模型" : "状态",detailed,() -> detailed=!detailed);
			button(8+4*b,HEADER+4,b,"逐格",cam.blockScale(),this::zoomToBlock);
			if (cam.orbit) button(8+4*b,HEADER+24,b,"精细"+cam.detailDistance+"×",detailed && cam.modelScale(),()->cycleDetailDistance(this));
			if (compare!=Compare.CURRENT) button(4,HEADER+24,68,"返回当前版",true,()->compare(Compare.CURRENT));
			else if (localMode) button(4,HEADER+24,68,"返回全线",true,this::clearWindow);
			else if (playback.active()) button(4,HEADER+24,68,"结束预演",true,playback::stop);
			else if (tab==Tab.ROUTE && editing()) {
				button(4,HEADER+24,b,"选择",!pen&&!boxTool&&!rulers.active,()->{ finishPen(); boxTool=false; rulers.cancel(); });
				button(5+b,HEADER+24,b,pen?"收笔":"钢笔",pen,()->{ if (pen) finishPen(); else startPen(false); });
				button(6+2*b,HEADER+24,b,"吸附",snapEnabled,()->snapEnabled=!snapEnabled);
				if (pen) button(7+3*b,HEADER+24,b,xFirst?"先 X":"先 Z",false,()->xFirst=!xFirst);
				else if (edit.selected>=0 && !edit.segment && edit.size()==1)
					button(7+3*b,HEADER+24,b,"画支线",false,()->startPen(true));
			}
		}
		if (!navigating && !beginner && !modal()) toolbar();
		header();
		if (compare==Compare.CURRENT && chart.open) chart.draw(this,edit,view);
		pointMenu();
		if (collapsed) { g.getMatrices().pop(); return; }
		int step = (sideW-8)/3;
		for (Tab t : Tab.values()) {
			int i = t.ordinal();
			button(mapW+4+i%3*step,4+i/3*21,step-1,t.label,panelMode==Panel.TABS && tab==t,() -> tab(t));
		}
		beginRows(46);
		if (!previewError.isEmpty() && tab!=Tab.CHECKS) {
			paragraph(previewError,RED);
			row("重新试算",()->{ if (localMode) calculateWindow(); else send(PREVIEW); });
		}
		if (panelMode==Panel.VIEWS) viewRows();
		else if (panelMode==Panel.BOOKMARKS) bookmarkRows();
		else if (panelMode==Panel.LAYERS) layers.rows(this,cam);
		else if (panelMode==Panel.MODELING) layers.modeling.rows(this,cam,rulers,view);
		else if (panelMode==Panel.OBJECTS) objects.draw(this,cam,view,junctions,rulers);
		else if (panelMode==Panel.SETTINGS) settingsRows();
		else if (panelMode==Panel.INSPECT) checks.rows(this,view,saved);
		else switch (tab) {
			case ROUTE -> { if (beginner) beginnerRows(); else routeTab(); }
			case PRESETS -> presetsTab();
			case CHECKS -> checksTab();
			case WORK -> {
				if (compare==Compare.CURRENT) {
					team.design(project,saved,view,dirty);
					PhasesPanel.rows(this,project,saved,dirty);
				}
				panel.work(project,view,compare,op,dirty,edit,presetName());
				if (compare==Compare.CURRENT && !dirty && project!=null && view!=null && !ProjectPanel.archived(project))
					team.draw(project,view,op);
			}
			case STOCK -> panel.stock(project,view,compare,dirty,catalog);
			case LISTING -> browser.draw(project,catalog,backups);
		}
		endRows();
		g.getMatrices().pop();
	}

	private int cycle,cycleX,cycleY,lastLeg=-1;
	private long lastClick;
	private double lastX,lastY;
	private int pickIndex(double x,double y,int count) {
		if (Math.abs(cycleX-x)>3 || Math.abs(cycleY-y)>3 || !hasAltDown()) cycle=0;
		else cycle=(cycle+1)%count;
		cycleX=(int)x; cycleY=(int)y;
		return cycle%count;
	}

	List<RouteCanvas.Snap> snappable(double x,double y) {
		return canvas.snappable(view,x,y);
	}

	private boolean inspectCell(double x,double y) {
		Blueprint shown=shownScene();
		if(shown==null || estimating || !previewError.isEmpty()) return false;
		List<Cell> hits=shown.pick(cam,x,y,layers.modelClip(),layers.clearance || compare==Compare.CHANGES,detailed && compare!=Compare.CHANGES,playback);
		if (hits.isEmpty()) return false;
		Cell c=hits.get(pickIndex(x,y,hits.size()));
		marker=c.pos();
		toast(shown.description(c)+" · "+(cycle+1)+"/"+hits.size());
		return true;
	}

	boolean modelOccludes(MapCamera camera,int x,int y,BlockPos point) {
		var shown=shownScene();
		if (shown==null || estimating) return false;
		var hits=shown.pick(camera,x,y,layers.modelClip(),false,detailed,playback);
		return !hits.isEmpty() && camera.depth(hits.get(0).pos())>camera.depth(point)+.5;
	}

	private void fitSelected() {
		if (edit.selected<0 || edit.points.size()<2) { fit(); return; }
		int n=edit.leg();
		var a=edit.points.get(n).pos(); var b=edit.points.get(n+1).pos();
		clip.reset();
		cam.fit(List.of(a.add(-4,-4,-4),a.add(4,4,4),b.add(-4,-4,-4),b.add(4,4,4)));
	}

	private void resetTools() {
		lesson=0;
		objects.reset();
		checks.clear();
		lastEdit=null;
		transform.cancel();
		rulers.cancel();
		rulers.clear();
		layers.reset();
		for (var pane:panes) { pane.camera.unpin(); pane.history.clear(); }
	}

	private void panel(Panel next) {
		layers.modeling.cancel();
		checks.cancel();
		if (collapsed) sidebar();
		panelMode=panelMode==next?Panel.TABS:next;
		scroll=0;
	}

	private void toggleOrbit() {
		active.history.mark(cam);
		cam.finishTransition();
		cam.orbit=!cam.orbit;
		layoutViews();
	}

	private void perspective() {
		active.history.mark(cam);
		if (!cam.orbit) {
			cam.orbit=true;
			cam.perspective=false;
			layoutViews();
		}
		cam.projection(!cam.perspective);
	}

	// A plan block or an actual surveyed centre wins over an intersection with
	// the current drawing plane. This operation must never change the selection.
	private BlockPos targetAt(double x,double y) {
		if (compare==Compare.CURRENT) {
			var node=tools.nearest(x,y,null);
			if (node!=null) return node.pos();
			var hit=tools.pick(view,x,y,layer(),false);
			if (hit!=null) return hit.pos();
		}
		var shown=shownScene();
		if (shown!=null && !estimating && previewError.isEmpty()) {
			var hits=shown.pick(cam,x,y,layers.modelClip(),layers.clearance || compare==Compare.CHANGES,
				detailed && compare!=Compare.CHANGES,playback);
			if (!hits.isEmpty()) return hits.get(0).pos();
		}
		if (layers.references() && reference!=null) {
			var ref=canvas.snapReference(reference.path(),reference.pathBreaks(),x,y);
			if (ref!=null) return ref;
		}
		var p=workPoint(x,y);
		return p!=null && valid(p)?p:null;
	}

	private void pin(BlockPos p) {
		if (p==null) { toast("请指向线路或方块"); return; }
		active.history.mark(cam);
		if (syncPivot) for (var pane:visiblePanes()) if (pane!=active) {
			if (p.equals(cam.pivot())) pane.camera.unpin();
			else pane.camera.pin(p);
		}
		if (p.equals(cam.pivot())) {
			cam.unpin();
			toast("已解除旋转中心");
		} else {
			cam.pin(p);
			toast("旋转中心 "+p.toShortString()+" · 再次点选解除");
		}
	}

	private void focusRange(List<BlockPos> points) {
		if (points.isEmpty()) { toast("先选择控制点或路段"); return; }
		active.history.mark(cam);
		if (points.size()==1) {
			cam.focus(points.get(0));
			cam.zoom=Math.max(9,cam.zoom);
		} else cam.fit(points);
		cam.pin(new BlockPos((int)Math.round(cam.x),(int)Math.round(cam.y),(int)Math.round(cam.z)));
		synchronizeFocus(points);
	}

	void focusRuler(Rulers.Span span) { focusRange(List.of(span.a(),span.b())); }

	void focusSelection() {
		var selected=new ArrayList<BlockPos>();
		for (int i=0;i<edit.points.size();i++)
			if (edit.includes(i) || edit.segment && i==edit.selected+1) selected.add(edit.points.get(i).pos());
		if (selected.isEmpty() && marker!=null) selected.add(marker);
		focusRange(selected);
	}

	private void along(boolean side) {
		active.history.mark(cam);
		int i=edit.leg();
		if (i<0) { toast("请选择一段线路"); return; }
		var a=edit.points.get(i).pos();
		var b=edit.points.get(i+1).pos();
		var bend=RouteTools.elbow(edit.points,i);
		if (bend!=null) {
			if (edit.selected==i+1 || cam.pivot()!=null && onArm(cam.pivot(),bend,b)) a=bend;
			else b=bend;
		}
		int axis=(a.getX()!=b.getX())!=side?0:2;
		int sign=a.getX()!=b.getX()?Integer.signum(a.getX()-b.getX()):Integer.signum(a.getZ()-b.getZ());
		if (side && axis==0) sign=-sign;
		if (cam.pivot()==null) {
			var center=new BlockPos((a.getX()+b.getX())>>1,(a.getY()+b.getY())>>1,(a.getZ()+b.getZ())>>1);
			cam.focus(center);
			cam.pin(center);
		}
		double facing=axis==0?Math.sin(cam.yaw()):Math.cos(cam.yaw());
		if (cam.side() && facing*sign>.999) sign=-sign;
		cam.align(axis,sign);
	}

	private boolean onArm(BlockPos p,BlockPos a,BlockPos b) {
		return p.getX()>=Math.min(a.getX(),b.getX()) && p.getX()<=Math.max(a.getX(),b.getX())
			&& p.getZ()>=Math.min(a.getZ(),b.getZ()) && p.getZ()<=Math.max(a.getZ(),b.getZ());
	}

	private void measure() {
		if (rulers.active) {
			rulers.cancel();
			toast("测量结束 · 已保留 "+rulers.size()+" 条标尺，视图中可查看明细");
			return;
		}
		finishPen();
		boxTool=false;
		rulers.active=true;
		panelMode=Panel.VIEWS;
		scroll=0;
		toast("测量 · 依次点选两处，右键撤回，Esc 结束");
	}

	private void startTransform(boolean duplicate) {
		if (!editing() || playback.active()) { toast("当前不能变换，请先返回可编辑的路线"); return; }
		try {
			transform.begin(edit,duplicate,mx,my,locks(),this::valid,i->!layers.locked(i));
			finishPen();
			rulers.cancel();
			boxTool=false;
		} catch (IllegalArgumentException bad) { toast(bad.getMessage()); }
	}

	private void commitTransform(double x,double y) {
		transform.pointer(tools,x,y);
		var last=LastEdit.capture(edit,transform.duplicating(),locks());
		var delta=transform.offset();
		if (change(()->transform.commit(edit)) && !delta.equals(BlockPos.ORIGIN)) remember(last,delta);
	}

	void remember(LastEdit last,BlockPos offset) {
		lastEdit=last;
		last.result=draft();
		last.delta=offset;
	}

	private void adjust(boolean repeat) {
		var last=lastEdit;
		if (last==null || !last.result.equals(draft()) || !editing()) {
			toast("请先移动、复制、旋转、镜像或创建阵列");
			return;
		}
		if (repeat) {
			try {
				var again=last.repeat(edit,locks());
				var next=again.apply(last.delta,this::valid,i->!layers.locked(i));
				if (change(()->edit.applyPreview(next))) remember(again,last.delta);
			} catch (IllegalArgumentException error) { toast(error.getMessage()); }
			return;
		}
		input(last.title(),last.value(),text->{
			if (lastEdit!=last || !editing() || !draft().equals(last.result)) throw new IllegalArgumentException("工程已变化");
			BlockPos delta=last.parse(text);
			var next=last.apply(delta,this::valid,i->!layers.locked(i));
			next.snapshot().validateBranches();
			layers.validate(draft(),next.snapshot());
			edit.applyPreview(next);
			changed();
			remember(last,delta);
		});
	}

	void isolateRange(int first,int last) {
		layers.leaveLocal();
		layers.enterRetrofit(cam,first,last);
		tab(Tab.ROUTE);
	}

	private void bookmark(int index,boolean save) {
		var b=bookmarks.get(index);
		if (save) {
			toast("已保存视角 "+(index+1)+" · 视图中可改名");
			bookmarks.save(index,b==null?"":b.name(),cam,clip);
		} else if (b==null) toast("空书签 · Ctrl+"+(index+1)+" 保存当前视角");
		else {
			layers.leaveLocal();
			cam.restore(b.camera());
			clip.restore(b.clip());
			toast("书签 "+(index+1)+" · "+b.name());
		}
	}

	private void bookmarkRows() {
		row("返回视图",()->panel(Panel.VIEWS));
		paragraph("Ctrl+1 至 9 保存当前视角，按数字键恢复。书签仅保存在本机。",MUTED);
		for (int i=0;i<9;i++) {
			int slot=i;
			var b=bookmarks.get(i);
			if (b==null) row((i+1)+" · 保存当前视角",()->bookmark(slot,true));
			else {
				row((i+1)+" · "+b.name(),true,()->bookmark(slot,false));
				pair("改名",()->input("书签名",b.name(),s->bookmarks.rename(slot,s)),
					"删除",()->confirm("删除视角书签 "+b.name()+"？",()->bookmarks.remove(slot)));
			}
		}
	}

	private static final int[] TOOLS={'P','G','E','M','B','R','F','H','O','K','N'};
	private static final String[] LABELS={"钢笔","移动","延伸","测量","框选","旋转","全线","隐藏","对象","建模","侧栏"};

	private void openPanel(Panel next) {
		layers.modeling.cancel();
		checks.cancel();
		if (collapsed) sidebar();
		panelMode=next;
		scroll=0;
	}

	private void modeling(Modeling.Page page) {
		openPanel(Panel.MODELING);
		layers.modeling.choose(this,page);
	}

	private void showTab(Tab next) {
		if (collapsed) sidebar();
		tab(next);
	}

	private void header() {
		int n=Math.min(43,(mapW-53)/5);
		int start=mapW-5*n-3;
		if (start>80) text(shorten(edit.route+(dirty?" *":""),start-54),52,8,WHITE);
		else if (dirty) text("*",53,8,GOLD);
		button(start,3,n-1,"视图",panelMode==Panel.VIEWS || panelMode==Panel.BOOKMARKS,()->panel(Panel.VIEWS));
		button(start+n,3,n-1,"对象",panelMode==Panel.OBJECTS,()->panel(Panel.OBJECTS));
		button(start+2*n,3,n-1,"建模",panelMode==Panel.MODELING,()->panel(Panel.MODELING));
		button(start+3*n,3,n-1,"图层",panelMode==Panel.LAYERS,()->panel(Panel.LAYERS));
		button(start+4*n,3,n-1,"搜索",false,this::commands);
	}

	private void extend() {
		if (!editing()) { toast("当前工程只读"); return; }
		if (edit.selected<0) { toast("请选择要延伸的端点"); return; }
		tab(Tab.ROUTE);
		startPen(!edit.end(edit.selected));
	}

	private void box() {
		finishPen();
		rulers.cancel();
		boxTool=!boxTool;
		if (boxTool) toast("按住左键框选 · 选择范围限当前窗口");
	}

	private void toolbar() {
		int y=multi()?HEADER+17:HEADER+46;
		int bottom=height-FOOT-16;
		if (quick>=0 || chart.open && height<320) return;
		String[] labels={"选择","钢笔","移动","框选","测量","检查","设置","撤销","重做","吸附","侧栏"};
		boolean[] on={!pen && !boxTool && !rulers.active,pen,transform.active(),boxTool,rulers.active,
			panelMode==Panel.INSPECT,panelMode==Panel.SETTINGS,false,false,snapEnabled,collapsed};
		Runnable[] actions={()->{finishPen(); boxTool=false; rulers.cancel();},
			()->{ tab(Tab.ROUTE); if (pen) finishPen(); else startPen(false); },()->startTransform(false),
			this::box,this::measure,()->panel(Panel.INSPECT),()->panel(Panel.SETTINGS),this::back,
			()->restoreHistory(true),()->snapEnabled=!snapEnabled,this::sidebar};
		for (int i=0;i<labels.length && y+18<=bottom;i++,y+=19) {
			boolean hot=mx>=4 && mx<23 && my>=y && my<y+18;
			button(4,y,19,"",on[i],actions[i]);
			int x=13,v=y+9,c=hot?GOLD:on[i]?TEAL:WHITE;
			switch (i) {
				case 0 -> {
					for (int j=0;j<8;j++) g.fill(x-4,v-5+j,x-3+j,v-4+j,c);
					cam.line(g,x,v,x+4,v+5,1.8,c);
				}
				case 1 -> {
					cam.line(g,x-4,v+4,x-4,v-3,1.5,c);
					cam.line(g,x-4,v-3,x+4,v-3,1.5,c);
					g.fill(x-6,v+2,x-2,v+6,c);
					g.fill(x+2,v-5,x+6,v-1,c);
				}
				case 2 -> {
					for (int s:new int[]{-1,1}) {
						cam.line(g,x,v,x+6*s,v,1.3,c);
						cam.line(g,x,v,x,v+6*s,1.3,c);
						for (int t:new int[]{-1,1}) {
							cam.line(g,x+6*s,v,x+3*s,v+3*t,1,c);
							cam.line(g,x,v+6*s,x+3*t,v+3*s,1,c);
						}
					}
				}
				case 3 -> { g.drawBorder(x-5,v-4,11,9,c); g.fill(x-1,v-1,x+2,v+2,c); }
				case 4 -> {
					cam.line(g,x-5,v+4,x+5,v-5,2,c);
					for (int j=-4;j<5;j+=4) cam.line(g,x+j,v-j,x+j+2,v-j+2,1,c);
				}
				case 5 -> { g.fill(x-1,v-5,x+1,v+1,GOLD); g.fill(x-1,v+3,x+1,v+5,GOLD); }
				case 6 -> { for (int j=-4;j<5;j+=4) {
					g.fill(x-5,v+j,x+6,v+j+1,c); int a=j==0?3:-3;
					g.fill(x+a-1,v+j-1,x+a+2,v+j+2,c);
				} }
				case 7,8 -> {
					int s=i==7?-1:1;
					cam.line(g,x-4*s,v-2,x+5*s,v-2,1,c);
					for (int t:new int[]{-1,1}) cam.line(g,x+5*s,v-2,x+s,v-2+t*4,1,c);
					cam.line(g,x-4*s,v-2,x-4*s,v+4,1,c);
				}
				case 9 -> { g.drawBorder(x-5,v-5,11,10,c);g.fill(x-2,v-6,x+3,v-2,INK); }
				default -> { g.drawBorder(x-5,v-4,11,9,c);g.fill(x+1,v-4,x+2,v+4,c); }
			}
			if (hot) {
				hint=labels[i];
				g.fill(26,y+1,55,y+17,INK);
				text(labels[i],29,y+5,WHITE);
			}
		}
	}

	private void settingsRows() {
		label("工作区 · "+(beginner?"新手":"专业"),TEAL);
		pair(beginner?"切到专业":"切到新手",()->{beginner=!beginner;tab(Tab.ROUTE);},"教学工程",this::tutorial);
		pair("保存布局与改键",this::saveWorkspace,"读取布局",()->restoreWorkspace(true));
		pair("折叠侧栏 N",this::sidebar,"四视图",this::toggleQuad);
		pair("显示帧耗时",()->stats=!stats,adaptive?"自动精度 开":"自动精度 关",()->adaptive=!adaptive);
		label("快捷键 · 选操作后按字母",TEAL);
		for (int i=0;i<TOOLS.length;i++) {
			int tool=TOOLS[i];
			char letter=(char)(int)keyMap.getOrDefault(tool,tool);
			row(LABELS[i]+"   "+(keyCapture==tool?"按键…":letter),keyCapture==tool,()->keyCapture=tool);
		}
		row("恢复默认按键",keyMap::clear);
		paragraph("改键仅影响编辑器单字母操作。重复按键会互换，保存工作区后下次进入沿用。",MUTED);
	}

	private void tutorial() {
		leaveDraft(()->{
			newProject();
			beginner=true;
			var pos=client.player.getBlockPos();
			var points=List.of(pos.west(16),pos.east(16),pos.east(16).south(28));
			applyDraft(new Draft("练习 · 直角铁路","default",0,points.stream().map(p->new Point(p,false,true,"")).toList(),Map.of(),Map.of()));
			lesson=1;
			fit();
			toast("本地练习 · 右键直道中间插点。不会自动施工");
		});
	}

	private int lesson;
	private void beginnerRows() {
		label("快速绘制 · "+edit.points.size()+" 点",TEAL);
		if (lesson==1 && edit.points.size()>3) lesson++;
		if (lesson==2 && edit.points.stream().anyMatch(Point::branchStart)) lesson++;
		paragraph(switch(lesson) {
			case 1 -> "1 / 3   右键单击直线中间，插入一个控制点。";
			case 2 -> "2 / 3   选择新点，点画支线。沿空白方向单击，按 Esc 收笔。";
			case 3 -> "3 / 3   用中键旋转，去检查页定位路口、命名并确认可用空间。";
			default -> "按 P 启用钢笔。先点起点，移动鼠标再单击画直线，按 Esc 收笔。中拖旋转，右拖平移。";
		},WHITE);
		pair(pen?"收笔":"钢笔",()->{if(pen) finishPen(); else startPen(false);},"画支线",()->startPen(true));
		pair("撤销",this::back,"全线",this::fit);
		pair("检查问题",()->tab(Tab.CHECKS),"保存与管理",()->tab(Tab.WORK));
		pair("教学工程",this::tutorial,"专业模式",()->{beginner=false;scroll=0;});
	}

	private void viewRows() {
		label((split?paneName()+" · ":"")+(cam.perspective()?"透视":cam.orbit?"正交 3D":"俯视"),TEAL);
		pair(split?"合并视图":"双视图",this::toggleSplit,cam.perspective()?"切换正交":"切换透视",this::perspective);
		pair(quad?"退出四视图":"四视图",this::toggleQuad,maximized?"恢复布局":"最大化",this::maximize);
		pair(stacked?"左右双窗":"上下双窗",this::stackViews,clickFocus?"单击激活":"悬停激活",()->clickFocus=!clickFocus);
		pair(detailed?"方块模型":"状态颜色",()->detailed=!detailed,projection?"关闭投影":"开启投影",()->projection=!projection);
		row("3D 精细距离 · "+cam.detailDistance+"×",()->cycleDetailDistance(this));
		pair("聚焦选中 .",this::focusSelection,"书签 1–9",()->panel(Panel.BOOKMARKS));
		pair("沿线路看",()->along(false),"侧面看",()->along(true));
		pair("俯看 +Y",()->align(1,1),"仰看 −Y",()->align(1,-1));
		pair("从东 +X",()->align(0,1),"从西 −X",()->align(0,-1));
		pair("从南 +Z",()->align(2,1),"从北 −Z",()->align(2,-1));
		pair(rulers.active?"结束测量":"测量 M",this::measure,layers.isolated()?"退出隔离":"隔离 /",()->layers.isolate(this,cam));
		if (cam.pivot()!=null) row("解除中心 · "+cam.pivot().toShortString(),true,()->pin(cam.pivot()));
		if (marker!=null) row("以标记为旋转中心",()->pin(marker));
		pair("上一视角",()->history(false),"下一视角",()->history(true));
		pair("工作面 · "+active.plane.title,()->selectPlane(WorkPlane.values()[(active.plane.ordinal()+1)%5]),
			"沿线路",()->selectPlane(WorkPlane.TRACK));
		pair("XY 面",()->selectPlane(WorkPlane.XY),"YZ 面",()->selectPlane(WorkPlane.YZ));
		pair("XZ 面",()->selectPlane(WorkPlane.XZ),"自动工作面",()->selectPlane(WorkPlane.AUTO));
		pair("保存工作区",this::saveWorkspace,"读取布局",()->restoreWorkspace(true));
		pair(syncFocus?"同步定位 开":"同步定位 关",()->syncFocus=!syncFocus,syncPivot?"同步中心 开":"同步中心 关",()->syncPivot=!syncPivot);
		pair(crosshair?"十字线 开":"十字线 关",()->crosshair=!crosshair,"偏好设置",()->panel(Panel.SETTINGS));
		if (rulers.active || rulers.size()>0) rulers.rows(this);
		paragraph("中键拖动旋转，Shift 加中键单击固定中心，拖动平移。点击角落的坐标轴切换方向，再点反向。双视图中拖动分隔线调整宽度。",MUTED);
	}

	private void commands() {
		var list=new ArrayList<Command>();
		list.add(new Command("建模 · 平行线 阵列 镜像 旋转","K",()->modeling(Modeling.Page.PATTERN)));
		list.add(new Command("吸附设置 · 半径 中点 垂足 等距 延长线","",()->modeling(Modeling.Page.SNAP)));
		list.add(new Command("辅助线 · 参考点 偏移 标尺","",()->modeling(Modeling.Page.GUIDE)));
		list.add(new Command("选择 · 站间 路口 相连 桥隧 反选 穿透","",()->modeling(Modeling.Page.SELECT)));
		list.add(new Command("对象树 · 线路 车站 路口 配色 搜索","",()->openPanel(Panel.OBJECTS)));
		list.add(new Command("设计检查 · 修复建议 预算","",()->openPanel(Panel.INSPECT)));
		list.add(new Command("偏好设置 · 快捷键 新手 教学 性能","",()->openPanel(Panel.SETTINGS)));
		list.add(new Command("工作区 · 四视图","Ctrl+Shift+Q",this::toggleQuad));
		list.add(new Command("上下 / 左右双窗","",this::stackViews));
		list.add(new Command("最大化 / 恢复窗口","Ctrl+Space",this::maximize));
		list.add(new Command("收起 / 展开属性栏","N",this::sidebar));
		list.add(new Command("上一个视角","[",()->history(false)));
		list.add(new Command("下一个视角","]",()->history(true)));
		list.add(new Command("保存工作区布局","",this::saveWorkspace));
		list.add(new Command("恢复工作区布局","",()->restoreWorkspace(true)));
		list.add(new Command("专业模式 / 新手模式","",()->{beginner=!beginner;showTab(Tab.ROUTE);}));
		list.add(new Command("打开教学工程","",this::tutorial));
		list.add(new Command("沿线试车模拟","",()->ride(true)));
		list.add(new Command("创建本机恢复点","",()->{ if (backups.checkpoint(project,draft())) toast("已保存恢复点"); }));
		list.add(new Command("分期施工 / 方案分支 / 协作设计","",()->showTab(Tab.WORK)));
		for (var plane:WorkPlane.values()) list.add(new Command("工作面 · "+plane.title,"",()->selectPlane(plane)));
		list.add(new Command("聚焦选中的点或路段",".",this::focusSelection));
		list.add(new Command("切换双视图 / 单视图","Ctrl+Q",this::toggleSplit));
		list.add(new Command("测量距离与坡度","M",this::measure));
		list.add(new Command("隔离所选 / 恢复图层","/",()->layers.isolate(this,cam)));
		list.add(new Command("沿线路观察","",()->along(false)));
		list.add(new Command("从侧面观察坡度","",()->along(true)));
		list.add(new Command("视图与旋转中心","",()->openPanel(Panel.VIEWS)));
		list.add(new Command("切换正交 / 透视投影","",this::perspective));
		list.add(new Command("图层显隐与锁定","",()->openPanel(Panel.LAYERS)));
		list.add(new Command("视角书签","1–9",()->openPanel(Panel.BOOKMARKS)));
		list.add(new Command("查看全线","F",this::fit));
		list.add(new Command("定位玩家","",()->locate(client.player.getBlockPos())));
		list.add(new Command("地下透视 / 剖开至当前高度","",this::toggleCutaway));
		list.add(new Command("剖面范围与净空检查","",()->showTab(Tab.CHECKS)));
		list.add(new Command("纵断面","",()->chart.open=!chart.open));
		list.add(new Command("沿线第一人称预览","",this::ride));
		list.add(new Command("施工预演","",this::startPlayback));
		list.add(new Command("参考线路 / 全服路网","",this::openMap));
		if (editing()) {
			list.add(new Command("钢笔画线","P",()->{tab(Tab.ROUTE);startPen(false);}));
			list.add(new Command("调整上一次变换","F9",()->adjust(false)));
			list.add(new Command("重复变换","Shift+R",()->adjust(true)));
			list.add(new Command("框选控制点","B",this::box));
			list.add(new Command("选择相连线路","Ctrl+L",()->layers.modeling.connected(this)));
			list.add(new Command("精确平移选中项","G",()->startTransform(false)));
			list.add(new Command("复制并移动","Shift+D",()->startTransform(true)));
			list.add(new Command("画支线","",()->{tab(Tab.ROUTE);startPen(true);}));
			list.add(new Command("设为车站 / 移除车站","",()->{
				if (edit.selected<0 || edit.segment || edit.size()!=1) toast("请先选择一个控制点");
				else station(edit.selected);
			}));
			list.add(new Command("撤销路线编辑","Ctrl+Z",this::back));
			list.add(new Command("重做路线编辑","Ctrl+Y",()->restoreHistory(true)));
			list.add(new Command("局部重算选段","",this::calculateWindow));
			list.add(new Command("吸附开关","",()->snapEnabled=!snapEnabled));
		}
		for (Tab t:Tab.values()) list.add(new Command("打开"+t.label+"面板","",()->showTab(t)));
		search(list);
	}

	private void finishPen() {
		layers.modeling.inference.clearTracking();
		pen=branch=false;
		quick=-1;
	}

	private void startPen(boolean fork) {
		if (!editing()) return;
		layers.modeling.cancel();
		checks.cancel();
		rulers.cancel();
		if (fork && (edit.selected<0 || edit.points.size()<2 || edit.points.get(edit.selected).station())) {
			toast("请先选择一个非车站控制点");
			return;
		}
		if (!fork && (edit.selected<0 || !edit.end(edit.selected))) edit.select(edit.points.size()-1,false);
		else edit.select(edit.selected,false);
		if (edit.selected>=0 && layers.locked(edit.selected)) { toast("请选择可编辑线路的终点"); return; }
		quick=-1;
		boxTool=false;
		pen=true;
		branch=fork;
		xFirst=true;
	}

	private int source() {
		if (edit.selected>=0 && (branch || edit.end(edit.selected))) return edit.selected;
		return edit.points.size()-1;
	}

	private Stroke stroke(double x,double y) {
		if (normal()!=1) {
			var from=source()<0?null:edit.points.get(source()).pos();
			var target=workPoint(x,y);
			if (target==null) throw new IllegalArgumentException("请正对工作面");
			if (snapEnabled && !hasAltDown()) {
				var node=tools.nearest(x,y,null);
				if (node!=null && (normal()==2?target.getZ()==node.pos().getZ():target.getX()==node.pos().getX())) target=node.pos();
			}
			return new Stroke(from,null,target,-1,null," · "+WorkPlane.name(normal())+" 高差 "+(from==null?0:target.getY()-from.getY()));
		}
		return tools.stroke(x,y,source(),layer(),snapEnabled && !hasAltDown(),xFirst,layers.references()?reference:null,view);
	}

	private void drawStroke(Stroke stroke) {
		if (stroke.to().equals(stroke.source())) { toast("请沿水平轴移动后再落点"); return; }
		int origin=source();
		if (origin>=0 && layers.locked(origin)) { toast("该线路已隐藏或锁定"); return; }
		if (change(()->edit.drawSnapped(origin,branch,stroke.corner(),stroke.to(),stroke.targetLeg(),this::valid))) {
			branch=false;
			xFirst=true;
		}
	}

	private void lengthInput() {
		if (source()<0 || !cam.inside(mx,my) || workPoint(mx,my)==null) { toast("先放置起点，再将鼠标移到目标方向"); return; }
		Stroke path=stroke(mx,my);
		BlockPos a=path.source(), b=path.corner()==null?path.to():path.corner();
		if (a.equals(b)) { toast("请先指向绘制方向"); return; }
		input("直线长度 · 按当前指向绘制",Integer.toString(Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ())),s->{
			int n=Integer.parseInt(s);
			if (n<=0 || n>32000) throw new IllegalArgumentException("长度须为 1 至 32000");
			var to=a.add(n*Integer.signum(b.getX()-a.getX()),0,n*Integer.signum(b.getZ()-a.getZ()));
			drawStroke(new Stroke(a,null,to.withY(b.getY()),-1,null,""));
		});
	}

	private void station(int index) {
		int i=edit.owner(index);
		Point p=edit.points.get(i);
		if (!p.station() && (edit.shared(i) || junctions.containsKey(p.pos()) || !p.junction().isEmpty())) {
			toast("路口不能同时设站");
			return;
		}
		change(()->edit.points.set(i,new Point(p.pos(),!p.station(),p.xFirst(),"")));
	}

	private void insertHere(Node node,Hit hit) {
		if (node==null && hit==null) return;
		if (layers.locked(node==null?hit.leg():node.index())) { toast("该线路已锁定"); return; }
		finishPen();
		tab(Tab.ROUTE);
		if (node!=null && !node.bend()) edit.select(edit.owner(node.index()),false);
		else {
			if (node==null && !hit.insertable()) { toast("请等待坡道中心线返回，再选择实际高度插点"); return; }
			int i=node==null?hit.leg():node.index();
			BlockPos p=node==null?hit.pos():node.pos();
			if (p.equals(edit.points.get(i).pos())) edit.select(i,false);
			else if (p.equals(edit.points.get(i+1).pos())) edit.select(i+1,false);
			else if (!add(p,i+1)) return;
		}
		quick=edit.selected;
	}

	private void contextMenu() {
		var actions=new ArrayList<Command>();
		var point=workPoint(pressX,pressY);
		if (point!=null && valid(point)) {
			actions.add(new Command("在 "+point.toShortString()+" 固定中心","",()->pin(point)));
			if (clipboard!=null) actions.add(new Command("粘贴到此处","",()->paste(point)));
		}
		actions.add(new Command(pen?"收笔":"钢笔","P",()->{ if (pen) finishPen(); else startPen(false); }));
		if (edit.selected>=0) {
			actions.add(new Command("聚焦选中",".",this::focusSelection));
			actions.add(new Command("从选中位置延伸","E",this::extend));
		}
		actions.add(new Command("框选","B",this::box));
		actions.add(new Command("测量","M",this::measure));
		actions.add(new Command("建模与辅助线","K",()->openPanel(Panel.MODELING)));
		search(actions);
	}

	private void pointMenu() {
		if (quick<0 || quick>=edit.points.size() || quick!=edit.selected || drag!=Drag.IDLE || !editing() || tab!=Tab.ROUTE) return;
		int i=quick;
		Point p=edit.points.get(i);
		int n=edit.gauge==0?3:2;
		int w=Math.min(51,(mapW-8)/n);
		int x=Math.max(3,Math.min(mapW-n*w-3,cam.px(p.pos())-w));
		int y=cam.py(p.pos())-33;
		if (y<HEADER+44) y+=48;
		y=Math.max(HEADER+44,y);
		button(x,y,w-1,p.station()?"撤站":"设站",false,()->station(i));
		button(x+w,y,w-1,"画支线",true,()->startPen(true));
		if (n==3) button(x+w*2,y,w-1,"路口",false,()->renameJunction(p.pos(),!edit.shared(i)));
		int y2=y>cam.py(p.pos())?y+19:y-19;
		if (y2>=HEADER && y2+18<height-FOOT-15) {
			button(x,y2,w-1,"定位",false,this::focusSelection);
			button(x+w,y2,w-1,"中心",false,()->pin(p.pos()));
			if (n==3) button(x+w*2,y2,w-1,"移动",false,()->{quick=-1;startTransform(false);});
		}
	}

	private void beginMove(Node node,Axis axis,Hit line,boolean detour) {
		if (layers.locked(node==null?line.leg():node.index())) { toast("该线路已锁定"); return; }
		RouteDraft work=new RouteDraft();
		work.load(draft());
		int i=line==null?node.index():line.leg();
		BlockPos elbow=RouteTools.elbow(edit.points,i);
		if (line!=null ? elbow!=null : node.bend()) {
			if (work.points.size()>=256) { toast("自动拐点转为控制点将超过 256 点"); return; }
			work.insert(elbow,i+1);
			if (line==null || line.second()) i++;
		}
		int original=line==null?node.index():line.leg();
		edit.select(original,line!=null);
		checkpoint();
		grabbed=line==null?node.pos():line.pos();
		move=new Move(work.snapshot(),i,original,axis,line!=null,detour?i+1:-1,locks());
		drag=Drag.MOVE;
		dragLabel="";
	}

	Set<BlockPos> locks() {
		var fixed=new HashSet<>(junctions.keySet());
		if (view!=null) fixed.addAll(view.plan().junctions());
		for (var key:edit.names.keySet()) fixed.add(BlockPos.fromLong(key));
		return fixed;
	}

	private void dragGeometry(double x,double y) {
		var base=move.base();
		int i=move.index();
		var origin=base.points().get(i).pos();
		BlockPos delta=tools.displacement(move.axis(),x-pressX,y-pressY,grabbed);
		snapped=null;
		if ((snapEnabled || hasShiftDown()) && !delta.equals(BlockPos.ORIGIN)) {
			var next=origin.add(delta);
			for (Axis a:move.axis()==Axis.PLANE?List.of(Axis.X,Axis.Z):List.of(move.axis())) {
				if (RouteTools.component(delta,a)==0) continue;
				var guide=tools.align(base.points(),origin,next,a);
				if (guide!=null) {
					next=RouteTools.aligned(next,guide,a);
					snapped=guide;
				}
			}
			delta=next.subtract(origin);
		}
		try {
			var next=move.apply(delta,this::valid);
			layers.validate(dragBase,next);
			int index=move.indexAfter(next);
			var offset=next.points().get(index).pos().subtract(origin);
			if (!offset.equals(delta)) snapped=null;
			dragLabel=(move.detour()?"绕行":move.segment()?"横移":"移动")+" "+offset.toShortString()+" · "+origin.add(offset).toShortString();
			if (offset.equals(BlockPos.ORIGIN)) next=dragBase;
			if (!next.equals(draft())) {
				edit.load(next);
				edit.select(next==dragBase?move.original():index,move.segment());
				changed();
			}
		} catch (IllegalArgumentException bad) {
			if (!dragBase.equals(draft())) {
				edit.load(dragBase);
				edit.select(move.original(),move.segment());
				changed();
			}
			dragLabel=bad.getMessage();
			snapped=null;
		}
	}

	private void shiftSegment(int leg,int last,boolean detour) {
		var p=edit.points.get(leg).pos();
		var b=edit.points.get(leg+1).pos();
		if ((p.getX()==b.getX())==(p.getZ()==b.getZ())) { toast("请先选一段直线"); return; }
		var axis=p.getX()==b.getX()?Axis.X:Axis.Z;
		input((detour?"局部绕行":"横移直线")+" · 沿 "+axis+" 偏移格数，可为负数","",s->{
			int n=Integer.parseInt(s);
			if (Math.abs((long)n)>32000) throw new IllegalArgumentException("偏移过大");
			BlockPos delta=RouteTools.vector(axis,n);
			var adjusted=LastEdit.drag(new Move(draft(),leg,leg,axis,true,detour?last:-1,locks()));
			var next=adjusted.apply(delta,this::valid,i->!layers.locked(i));
			if (change(()->edit.applyPreview(next))) remember(adjusted,delta);
		});
	}

	private void pressPoint(int i) {
		if (edit.includes(i) && edit.size()>1) edit.selected=i;
		else edit.select(i,false);
	}

	@Override
	public boolean mouseClicked(double x,double y,int button) {
		if (drag!=Drag.IDLE) return true;
		if (transform.active()) {
			if (button==1) transform.cancel();
			else if (button==0 && cam.inside(x,y) && y>HEADER+42 && y<height-FOOT-15
					&& !chart.contains(x,y) && !active.compass.contains(x,y)) commitTransform(x,y);
			return true;
		}
		if (keyCapture!=-1) { keyCapture=-1; return true; }
		if (panelMode==Panel.OBJECTS && !collapsed && button==0 && !modal() && objects.press(this,x,y)) return true;
		if (super.mouseClicked(x,y,button)) return true;
		pressX=x;
		pressY=y;
		moved=false;
		quick=-1;
		if (compare==Compare.CURRENT && chart.open && chart.contains(x,y)) {
			if (rulers.active) return true;
			finishPen();
			if (button!=0) { chart.reset(); return true; }
			if (hasShiftDown() && editing() && view!=null && !view.plan().centers().isEmpty()) {
				var path=view.plan().centers();
				int n=chart.distanceAt(x,path.size()),leg=chart.legAt(n);
				if (leg>=0 && leg+1<edit.points.size()) add(path.get(n),leg+1);
				else toast("请选择两个控制点之间的位置");
				return true;
			}
			int i=chart.pick(x);
			if(i>=0 && i<edit.points.size()) {
				if (hasControlDown()) { edit.toggle(i); return true; }
				pressPoint(i);
				locate(edit.points.get(i).pos());
				if(editing() && !layers.locked(i)) {
					checkpoint();
					drag=Drag.HEIGHT;
				}
			}
			return true;
		}
		if ((quad || stacked) && multi() && button==0 && x<mapW && Math.abs(y-rowDivider)<=3) {
			drag=Drag.ROWS;
			return true;
		}
		if (multi() && !stacked && button==0 && Math.abs(x-divider)<=3 && y>=HEADER && y<height-FOOT-15) {
			drag=Drag.DIVIDER;
			return true;
		}
		paneAt(x,y);
		if (!cam.inside(x,y)) return false;
		if (button==2) { beginNavigation(hasShiftDown()); return true; }
		if (button==0 && active.compass.contains(x,y)) {
			compassTip=active.compass.hit(x,y);
			drag=Drag.COMPASS;
			return true;
		}
		if (rulers.active && button==0) {
			BlockPos target=targetAt(x,y);
			if (target!=null) rulers.click(target);
			else toast("请指向轨道或方块");
			return true;
		}
		if (compare!=Compare.CURRENT && button==0 && inspectCell(x,y)) return true;
		if (button!=0) {
			if (button==1 && (rulers.active || editing() && tab==Tab.ROUTE && !playback.active())) {
				rightNode=tools.nearest(x,y,null);
				rightHit=tools.pick(view,x,y,layer(),false);
				drag=Drag.RIGHT;
				return true;
			}
			drag = Drag.PAN;
			return true;
		}
		if (compare!=Compare.CURRENT) {
			drag=cam.orbit ? Drag.ROTATE : Drag.PAN;
			return true;
		}
		if (boxTool || hasControlDown() && hasShiftDown()) {
			finishPen();
			extendBox=hasControlDown() && boxTool;
			boxTool=false;
			boxX=x;
			boxY=y;
			drag=Drag.BOX;
			return true;
		}
		if (editing() && tab==Tab.ROUTE && pen && !playback.active()) {
			drag=Drag.DRAW;
			return true;
		}
		if (editing() && cam.orbit && edit.size()<=1 && !hasControlDown() && !hasShiftDown() && !hasAltDown()) {
			var node=tools.active(x,y);
			var axis=node==null?null:tools.pickAxis(node,x,y);
			if (axis!=null) {
				tab(Tab.ROUTE);
				beginMove(node,axis,null,false);
				return true;
			}
		}
		List<Integer> pointHits=new ArrayList<>();
		for (int i=0;i<edit.points.size();i++) if(layers.handle(i) && clip.contains(edit.points.get(i).pos()) && canvas.hit(x,y,edit.points.get(i).pos(),0)) pointHits.add(i);
		pointHits.sort(Comparator.comparingDouble((Integer i)->cam.depth(edit.points.get(i).pos())).reversed());
		if (!pointHits.isEmpty() && !hasShiftDown()) {
			int index=pointHits.get(pickIndex(x,y,pointHits.size()));
			if (hasControlDown()) { edit.toggle(index); tab(Tab.ROUTE); return true; }
			pressPoint(index);
			if(pointHits.size()>1) toast("已选 Y "+layer()+" · Alt 单击轮换重叠点");
			tab(Tab.ROUTE);
			if (editing() && !layers.locked(index) && !cam.side()) {
				if (edit.size()==1 && !hasAltDown()) {
					beginMove(new Node(index,edit.points.get(index).pos(),false),Axis.PLANE,null,false);
					return true;
				}
				checkpoint();
				drag=Drag.POINT;
			}
			return true;
		}
		if (hasControlDown()) {
			extendBox=true;
			boxX=x; boxY=y; drag=Drag.BOX;
			return true;
		}
		for (var p : junctions.keySet()) if (editing() && layers.junction(p) && canvas.hit(x,y,p,0)) {
			renameJunction(p);
			return true;
		}
		List<RouteCanvas.Snap> candidates=hasShiftDown() || hasAltDown() || !editing()?snappable(x,y):List.of();
		if(!candidates.isEmpty() && (hasShiftDown() || hasAltDown())) {
			var snap=candidates.get(pickIndex(x,y,candidates.size()));
			if(hasShiftDown() && editing()) {
				if (!snap.pos().equals(edit.points.get(snap.leg()).pos()) && !snap.pos().equals(edit.points.get(snap.leg()+1).pos()))
					add(snap.pos(),snap.leg()+1);
				else toast("此处已有控制点");
			} else {
				edit.select(snap.leg(),true); marker=snap.pos();
				toast("选中第 "+(edit.selected+1)+" 段 · Y "+snap.pos().getY());
			}
			tab(Tab.ROUTE);
			return true;
		}
		if (editing() && !hasShiftDown() && !hasAltDown()) {
			if (!cam.orbit) {
				var node=tools.nearest(x,y,null);
				if (node!=null && node.bend()) {
					beginMove(node,Axis.PLANE,null,false);
					return true;
				}
			}
			Hit hit=tools.pick(view,x,y,layer(),false);
			if (hit!=null) {
				tab(Tab.ROUTE);
				long time=System.nanoTime();
				if (hit.leg()==lastLeg && time-lastClick<320_000_000L && Math.hypot(x-lastX,y-lastY)<4) {
					lastLeg=-1;
					layers.modeling.straight(this,hit.leg());
				} else {
					lastLeg=-1;
					beginMove(null,hit.normal(),hit,tools.betweenCuts(hit));
				}
				return true;
			}
		}
		for (int i=0; i+1<edit.points.size(); i++) {
			if (!layers.leg(i)) continue;
			Point a=edit.points.get(i),b=edit.points.get(i+1);
			var turn=RouteCanvas.bend(a,b,false);
			if (clip.contains(turn) && canvas.hit(x,y,turn,0) && editing() && a.pos().getX()!=b.pos().getX() && a.pos().getZ()!=b.pos().getZ()) {
				if (add(turn,i+1)) drag=Drag.POINT;
				return true;
			}
			if (canvas.near(x,y,a.pos(),turn) || canvas.near(x,y,turn,b.pos())) {
				if (hasShiftDown() && editing()) toast("请等待逐格预览，靠近实际中心线插入");
				else {
					edit.select(i,true);
				}
				tab(Tab.ROUTE);
				return true;
			}
		}
		if(!candidates.isEmpty()) {
			edit.select(candidates.get(0).leg(),true);
			tab(Tab.ROUTE);
			return true;
		}
		if (snapEnabled && layers.references() && reference!=null && editing() && tab==Tab.ROUTE && cam.canProject(x,y,layer()) && canvas.snapReference(reference.path(),reference.pathBreaks(),x,y)!=null) {
			add(snappedPoint(x,y,false),edit.points.size());
			return true;
		}
		if (cam.orbit && !hasShiftDown()) { active.history.mark(cam); drag=Drag.ROTATE; }
		else if (editing() && tab==Tab.ROUTE && cam.canProject(x,y,layer())) add(snappedPoint(x,y,false),edit.points.size());
		else drag=Drag.PAN;
		return true;
	}

	@Override
	public boolean mouseReleased(double x,double y,int button) {
		if (objects.moving()) { objects.release(y); return true; }
		Drag action=drag;
		if (button>=0 && (action==Drag.MIDDLE && button!=2 || action==Drag.RIGHT && button!=1 ||
				(action==Drag.DRAW || action==Drag.MOVE || action==Drag.COMPASS || action==Drag.DIVIDER) && button!=0)) return true;
		if (drag==Drag.BOX) {
			canvas.selectBox(boxX,boxY,x,y,extendBox);
			tab(Tab.ROUTE);
			toast("已选 "+edit.size()+" 个控制点");
		}
		if (dragBase!=null && edit.changed(dragBase) && move!=null) {
			int index=move.indexAfter(draft());
			var delta=edit.points.get(index).pos().subtract(move.base().points().get(move.index()).pos());
			remember(LastEdit.drag(move),delta);
		}
		if (!moved && button==0 && action==Drag.MOVE && move!=null && move.segment()) {
			lastClick=System.nanoTime();
			lastLeg=move.original();
			lastX=pressX;
			lastY=pressY;
		} else lastLeg=-1;
		dragView=null;
		snapped=null;
		dragBase=null;
		drag=Drag.IDLE;
		move=null;
		if (!moved && Math.hypot(x-pressX,y-pressY)<3 && button>=0) {
			if (action==Drag.MIDDLE) {
				if (shiftNavigation) pin(targetAt(pressX,pressY));
				else inspectCell(pressX,pressY);
			}
			if (action==Drag.COMPASS && compassTip!=null) align(compassTip.axis(),ViewCompass.direction(compassTip));
			if (action==Drag.RIGHT && rulers.active) rulers.back();
			else if (action==Drag.RIGHT && editing()) {
				if (rightNode==null && rightHit==null) contextMenu();
				else insertHere(rightNode,rightHit);
			}
			if (action==Drag.DRAW && pen && editing()) {
				if (workPoint(pressX,pressY)!=null) drawStroke(stroke(pressX,pressY));
				else toast("此视角无法落笔，请中拖旋转或切换俯视");
			}
		}
		rightNode=null;
		rightHit=null;
		return true;
	}

	void beginNavigation(boolean shift) {
		shiftNavigation=shift;
		drag=Drag.MIDDLE;
	}

	@Override
	public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		if (!moved && (drag==Drag.RIGHT || drag==Drag.DRAW || drag==Drag.MOVE || drag==Drag.MIDDLE || drag==Drag.COMPASS)) {
			double threshold=drag==Drag.MOVE?Math.min(2,Math.max(.3,cam.zoom*.35)):3;
			if (Math.hypot(x-pressX,y-pressY)<threshold) return true;
			if (drag!=Drag.MOVE) active.history.mark(cam);
			dx=x-pressX;
			dy=y-pressY;
			moved=true;
		}
		switch (drag) {
			case ROWS -> { rows=Math.max(.15,Math.min(.85,(y-HEADER)/mapH)); layoutViews(); }
			case DIVIDER -> { ratio=Math.max(.12,Math.min(.88,x/mapW)); layoutViews(); }
			case MIDDLE,COMPASS -> {
				if (drag==Drag.MIDDLE && shiftNavigation) cam.pan(dx,dy);
				else {
					if (!cam.orbit) toggleOrbit();
					cam.rotate(dx,dy);
				}
			}
			case DRAW -> { if (cam.orbit) cam.rotate(dx,dy); else cam.pan(dx,dy); }
			case RIGHT -> cam.pan(dx,dy);
			case MOVE -> { if (editing()) dragGeometry(x,y); }
			case BOX -> { return true; }
			case ROTATE -> cam.rotate(dx,dy);
			case PAN -> cam.pan(dx,dy);
			case POINT -> {
				if (edit.selected>=0 && editing() && cam.canProject(x,y,layer())) {
					var target=snappedPoint(x,y,true);
					snapped=snapEnabled || hasShiftDown()?target:null;
					if (!valid(target)) { toast("控制点超出世界边界"); return true; }
					if (target.equals(edit.points.get(edit.selected).pos())) return true;
					var previous=draft();
					try {
						edit.translate(target.subtract(edit.points.get(edit.selected).pos()),this::valid);
						layers.validate(previous,draft());
						changed();
					} catch (IllegalArgumentException outside) { rejectDrag(previous,outside); }
				}
			}
			case HEIGHT -> {
				int next=chart.heightAt(y);
				if (next==layer()) return true;
				var previous=draft();
				try {
					height(Math.max(client.world.getBottomY(),Math.min(client.world.getTopY()-1,next)));
					layers.validate(previous,draft());
					changed();
				} catch (IllegalArgumentException outside) { rejectDrag(previous,outside); }
			}
			case IDLE -> { return false; }
		}
		return true;
	}

	private void rejectDrag(Draft previous,IllegalArgumentException failure) {
		if (!draft().equals(previous)) {
			edit.load(previous);
			mouseReleased(0,0,-1);
		}
		toast(failure.getMessage());
	}

	@Override
	public boolean mouseScrolled(double x,double y,double h,double v) {
		if (drag!=Drag.IDLE || transform.active()) return true;
		if (!super.mouseScrolled(x,y,h,v)) {
			if (compare==Compare.CURRENT && chart.contains(x,y)) chart.zoom(x,v);
			else {
				paneAt(x,y);
				if (cam.inside(x,y)) {
					long now=System.currentTimeMillis();
					if (now-lastWheel>300) active.history.mark(cam);
					lastWheel=now;
					lastZoom=System.nanoTime()/1_000_000L;
					cam.wheel(x,y,v);
				}
			}
		}
		return true;
	}

	@Override
	public boolean keyPressed(int key,int scan,int mods) {
		if (keyCapture!=-1) {
			int target=keyCapture;
			keyCapture=-1;
			if (key==GLFW.GLFW_KEY_ESCAPE) return true;
			if (key<'A' || key>'Z' || key=='L') { toast("请选字母 A 至 Z，L 保留给钢笔定长"); return true; }
			int previous=keyMap.getOrDefault(target,target);
			for (int k:TOOLS) if (keyMap.getOrDefault(k,k)==key) keyMap.put(k,previous);
			keyMap.put(target,key);
			toast("已改键，保存工作区可保留设置");
			return true;
		}
		boolean shift=(mods&GLFW.GLFW_MOD_SHIFT)!=0 || hasShiftDown();
		boolean ctrl=(mods&GLFW.GLFW_MOD_CONTROL)!=0 || hasControlDown();
		if (!modal() && transform.active()) {
			if (key==GLFW.GLFW_KEY_ESCAPE) transform.cancel();
			else if (key==GLFW.GLFW_KEY_ENTER || key==GLFW.GLFW_KEY_KP_ENTER) commitTransform(mx,my);
			else transform.key(key,shift);
			return true;
		}
		if (!modal() && key==GLFW.GLFW_KEY_ESCAPE) {
			if (drag!=Drag.IDLE) {
				if (dragBase!=null && !dragBase.equals(draft())) { edit.rollback(dragBase); changed(); }
				dragBase=null;
				drag=Drag.IDLE;
				mouseReleased(0,0,-1);
				return true;
			}
			if (layers.modeling.cancel() || checks.cancel()) return true;
			if (rulers.active) { measure(); return true; }
			if (pen || quick>=0 || boxTool) { finishPen(); boxTool=false; return true; }
			if (layers.isolated()) { layers.leaveLocal(); return true; }
			if (panelMode!=Panel.TABS) { panelMode=Panel.TABS; scroll=0; return true; }
		}
		if (!modal() && drag==Drag.IDLE) {
			if (multi() && key==GLFW.GLFW_KEY_TAB && ctrl) {
				clickFocus=true;
				bind(panes.get((cam.slot+1)%(quad?4:2)));
				toast("键盘切换到"+paneName()+" · 已启用单击激活");
				return true;
			}
			if (key==GLFW.GLFW_KEY_SPACE) { if (ctrl) maximize(); else commands(); return true; }
			if (key==GLFW.GLFW_KEY_LEFT_BRACKET || key==GLFW.GLFW_KEY_RIGHT_BRACKET) { history(key==GLFW.GLFW_KEY_RIGHT_BRACKET); return true; }
			if (key==GLFW.GLFW_KEY_F9) { adjust(false); return true; }
			if (ctrl && key==GLFW.GLFW_KEY_L) { layers.modeling.connected(this); return true; }
			if (key==GLFW.GLFW_KEY_R && shift) { adjust(true); return true; }
			if (key==GLFW.GLFW_KEY_H && (hasAltDown() || (mods&GLFW.GLFW_MOD_ALT)!=0)) { layers.showAll(); return true; }
			if (key==GLFW.GLFW_KEY_H && shift) { layers.isolate(this,cam); return true; }
			if (!ctrl && !shift && key>='A' && key<='Z') {
				int physical=key;
				for (int tool:TOOLS) if (keyMap.getOrDefault(tool,tool)==physical) { key=tool; break; }
				if (key==physical && keyMap.getOrDefault(key,key)!=key) return true;
				switch (key) {
					case 'N' -> { sidebar(); return true; }
					case 'H' -> { layers.hideSelection(); return true; }
					case 'R' -> { layers.modeling.rotate(this,cam); return true; }
					case 'B' -> { box(); return true; }
					case 'E' -> { extend(); return true; }
					case 'O' -> { panel(Panel.OBJECTS); return true; }
					case 'K' -> { panel(Panel.MODELING); return true; }
				}
			}
			if (key==GLFW.GLFW_KEY_PERIOD || key==GLFW.GLFW_KEY_KP_DECIMAL) { focusSelection(); return true; }
			if (key==GLFW.GLFW_KEY_SLASH || key==GLFW.GLFW_KEY_KP_DIVIDE) { layers.isolate(this,cam); return true; }
			if (key==GLFW.GLFW_KEY_M && !ctrl) { measure(); return true; }
			if (!ctrl && (key==GLFW.GLFW_KEY_G || key==GLFW.GLFW_KEY_D && shift)) {
				startTransform(key==GLFW.GLFW_KEY_D);
				return true;
			}
			if (key>=GLFW.GLFW_KEY_1 && key<=GLFW.GLFW_KEY_9 && !hasAltDown()) {
				bookmark(key-GLFW.GLFW_KEY_1,ctrl);
				return true;
			}
			if (key==GLFW.GLFW_KEY_KP_5) { perspective(); return true; }
			if (key==GLFW.GLFW_KEY_KP_1 || key==GLFW.GLFW_KEY_KP_3 || key==GLFW.GLFW_KEY_KP_7) {
				align(key==GLFW.GLFW_KEY_KP_7?1:key==GLFW.GLFW_KEY_KP_3?0:2,ctrl?-1:1);
				return true;
			}
			if (key==GLFW.GLFW_KEY_Q && ctrl) { if (shift) toggleQuad(); else toggleSplit(); return true; }
			if (key==GLFW.GLFW_KEY_P && editing()) {
				tab(Tab.ROUTE);
				if (pen) finishPen(); else startPen(false);
				return true;
			}
			if (pen && key==GLFW.GLFW_KEY_TAB) { xFirst=!xFirst; return true; }
			if (pen && key==GLFW.GLFW_KEY_L) { lengthInput(); return true; }
			if (pen && key==GLFW.GLFW_KEY_ENTER) { finishPen(); return true; }
			if (key==GLFW.GLFW_KEY_C && ctrl) { copy(); return true; }
			if (key==GLFW.GLFW_KEY_V && ctrl) {
				if (!cam.inside(mx,my) || !cam.canProject(mx,my,layer())) toast("请将指针移到地图上的粘贴起点");
				else paste(snappedPoint(mx,my,false));
				return true;
			}
			if (key==GLFW.GLFW_KEY_A && ctrl) { layers.selectAll(); return true; }
			if (key==GLFW.GLFW_KEY_Y && ctrl) { restoreHistory(true); return true; }
			if (key==GLFW.GLFW_KEY_DELETE) { delete(); return true; }
			if (key==GLFW.GLFW_KEY_Z && ctrl) { restoreHistory(shift); return true; }
			if (key==GLFW.GLFW_KEY_F) { fit(); return true; }
		}
		return super.keyPressed(key,scan,mods);
	}

	@Override
	public void filesDragged(List<Path> paths) {
		openWorkshop();
		workshop.filesDragged(paths);
	}
	private void ride() { ride(false); }

	private void ride(boolean simulate) {
		if (view==null || compare!=Compare.CURRENT || view.plan().centers().size()<2) {
			toast("请先取得完整路线预览");
			return;
		}
		int distance=zongheng.modid.Model.centerOffset(edit.points,Math.max(0,edit.leg()));
		int end=view.plan().centers().size();
		for (int start:view.info().draft().centerBreaks()) if (start>distance) end=Math.min(end,start);
		if (end-distance<2) { toast("此段没有完整中心线"); return; }
		var preview=new RidePreview(this,view,scene,distance);
		client.setScreen(simulate?preview.simulation():preview);
	}

	private void routeTab() {
		pair(chart.open?"收起纵断面":"纵断面",()->chart.open=!chart.open,"放大选段",this::fitSelected);
		pair("建模 · K",()->panel(Panel.MODELING),"对象 · O",()->panel(Panel.OBJECTS));
		pair("设计检查",()->panel(Panel.INSPECT),"沿线试车",()->ride(true));
		if (edit.selected>=0 && edit.size()==1) {
			var p=edit.points.get(edit.selected).pos();
			label((edit.segment?"段 ":"点 ")+(edit.selected+1)+" · "+p.toShortString(),TEAL);
			if (editing()) pair("移动 · G",()->startTransform(false),"延伸 · E",this::extend);
		}
		if (editing() && pen) {
			label(branch?"钢笔 · 新支线":"钢笔 · 沿 X / Z 绘制",GOLD);
			pair("收笔",this::finishPen,xFirst?"折线先 X":"折线先 Z",()->xFirst=!xFirst);
			paragraph("单击落点，吸附同层目标可转弯。Tab 换向，指向目标按 L 定长。",MUTED);
		} else if (editing() && edit.selected>=0) {
			int i=edit.selected;
			if (edit.segment) pair("精确横移",()->shiftSegment(i,i+1,false),"局部绕行",()->shiftSegment(i,i+1,true));
			else if (edit.size()==1 && draft().branched()) row("选中所在主线或支线",()->edit.selectBranch(i));
			else if (edit.size()>1 && edit.continuous()) row("选段局部绕行",()->shiftSegment(edit.first(),edit.last(),true));
		}
		if (playback.active()) playback.rows(this);
		else pair("第一人称",this::ride,"施工预演",this::startPlayback);
		if (editing()) auto.draw(draft());
		else if (pending!=null && pending.action()==AUTO) paragraph("正在比较五种方案 · 沿线勘察中…",GOLD);
		if (localMode) windowRows();
		if (reference!=null) {
			label("蓝色参考 · "+reference.info().draft().title()+" v"+reference.info().version(),Blueprint.EMPTY);
			pair("定位参考线",()->cam.fit(reference.path()),"移除参考线",()->reference=null);
		}
		label(edit.points.size()+" 个控制点 · "+(dirty ? "未保存" : stage()), GOLD);
		if (editing()) {
			pair("撤销",this::back,"重做",()->restoreHistory(true));
			pair(boxTool?"取消框选":"框选",()->{ finishPen(); boxTool=!boxTool; if (boxTool) toast("在地图上按住左键拖出矩形"); },
				snapEnabled?"吸附 · 开":"吸附 · 关",()->snapEnabled=!snapEnabled);
			pair("参考线路",this::openMap,clip.cutaway()?"退出透视":"地下透视",this::toggleCutaway);
			if (!localMode && edit.leg()>=0) row("局部重算 · 仅核算选段",this::calculateWindow);
			pair("复制路段",this::copy,"粘贴至…",()->{
				if (clipboard==null) { toast("请先选择连续的路段并复制"); return; }
				var at=edit.points.isEmpty()?client.player.getBlockPos():edit.points.get(edit.points.size()-1).pos();
				input("粘贴首点 X Y Z · 与终点同址时接续",at.toShortString(),value->paste(parse(value)));
			});
			pair("改名",() -> input("工程名称",edit.route,s -> change(() -> edit.route=s)), "全选",layers::selectAll);
			row(gaugeName(edit.gauge)+" · 点击切换",() -> change(() -> {
				edit.gauge = edit.gauge==0 ? 5 : edit.gauge==5 ? 7 : 0;
				edit.choices.clear();
				edit.names.clear();
				edit.points.replaceAll(p -> new Point(p.pos(),p.station(),p.xFirst(),"",p.branchStart()));
			}));
			pair("精确加点",() -> input("追加控制点 · X Y Z",client.player.getBlockPos().toShortString(),
				s -> add(parse(s),edit.points.size())), "脚下加点",() -> add(client.player.getBlockPos(),edit.points.size()));
			if (edit.size()>1) {
				label("已选 "+edit.size()+" 点 · 保留相对高差",TEAL);
				pair("批量平移",()->input("偏移量 · ΔX ΔY ΔZ","0 0 0",
					value->change(()->edit.translate(parse(value),this::valid))),"只留当前点",()->edit.select(edit.selected,false));
				row("删除所选点",()->confirm("删除所选 "+edit.size()+" 点？",this::delete));
			} else if (edit.selected>=0) {
				int i=edit.selected;
				Point p=edit.points.get(i);
				label((edit.segment ? "路段 " : "点 ")+(i+1)+" · "+p.pos().toShortString(),TEAL);
				pair("坐标",() -> input("点 "+(i+1)+" · X Y Z",p.pos().toShortString(),
					s -> change(() -> edit.move(i,parse(s),this::valid))), edit.segment ? "整段高度" : "设置 Y",() -> input("高度 Y",String.valueOf(layer()),
					s -> change(() -> height(Integer.parseInt(s)))));
				if (i+1<edit.points.size() || i>0) {
					int n=edit.leg();
					Point a=edit.points.get(n);
					row("第 "+(n+1)+" 段 · 先沿 "+(a.xFirst() ? "X" : "Z"),() -> change(() ->
						edit.points.set(n,new Point(a.pos(),a.station(),!a.xFirst(),a.junction(),a.branchStart()))));
				}
				pair(p.station() ? "移除车站" : "设为车站",()->station(i),"删除点",this::delete);
				if (edit.gauge==0) {
					boolean connected=edit.shared(i) || junctions.containsKey(p.pos());
					String title=connected?"命名路口":p.junction().isEmpty()?"设为红石路口":"路口 · "+p.junction();
					row(title,()->renameJunction(p.pos(),!connected));
					if (!p.junction().isEmpty()) {
						for (String suffix : List.of("直行","左转","右转")) label(p.junction().strip()+suffix+" × 8",MUTED);
						row("移除路口",() -> change(() -> {
							edit.points.set(i,new Point(p.pos(),false,p.xFirst(),""));
							edit.names.remove(p.pos().asLong());
						}));
					}
				}
			}
			row("管理 · 保存与送审",true,() -> tab(Tab.WORK));
		}
		row("定位玩家",() -> locate(client.player.getBlockPos()));
		paragraph("P 钢笔，右键插点或设站。拖动 XYZ 箭头沿轴移动，中心方块在水平面移动。直线上插两点再拖中间段绕行。Ctrl 多选，Ctrl+Shift 框选。",MUTED);
		if (pagedSelection!=edit.selected) {
			pagedSelection=edit.selected;
			if (pagedSelection>=0) pages.put("控制点",pagedSelection/12);
		}
		int start=pageOf("控制点",edit.points.size(),12);
		for (int i=start;i<Math.min(start+12,edit.points.size());i++) {
			final int n=i;
			Point p=edit.points.get(i);
			row((i+1)+(p.branchStart()?" 支线起点 ":p.station() ? " 站 " : " · ")+p.pos().toShortString(),edit.includes(i),() -> {
				finishPen();
				if (hasControlDown()) { edit.toggle(n); return; }
				locate(p.pos()); edit.select(n,false); scroll=0;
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

	private String presetName() { return presetName(edit.preset); }

	private String presetName(String id) {
		Preset current=find(id);
		return current == null ? ("default".equals(id) ? "纵横原版" : "私有套装") : current.title()+" v"+current.version();
	}

	private void presetsTab() {
		label("默认 · " + presetName(),GOLD);
		if (edit.leg()>=0) {
			label("第 "+(edit.leg()+1)+" 段 · "+presetName(edit.presetAt(edit.leg())),TEAL);
			if (editing()) {
				pair("本段随默认",()->change(()->edit.choosePreset(edit.preset,true)),
					"清除全部分段",()->confirm("全部路段恢复默认套装？",()->change(edit::clearLegs)));
				paragraph("在套装库点名称更换默认，点「只用于本段」覆盖当前选段。",MUTED);
			}
		}
		strategies.draw(this,draft(),editing(),key->{
			if (key.equals(edit.choices.getOrDefault("@strategy","ORIGINAL"))) send(PREVIEW);
			else change(()->edit.choices.put("@strategy",key));
		});
		if (decoding!=null) label("正在识别模板…",MUTED);
		pair("导入校正",this::openWorkshop,"刷新",this::refresh);
		if (sets.containsKey(edit.preset)) {
			paragraph("点变体切换优先、固定、自动",TEAL);
			var variants=sets.get(edit.preset).stream().filter(t->t.width()==edit.gauge || t.width()==-1 && edit.gauge!=0).toList();
			int variantStart=pageOf("变体",variants.size(),10);
			for (Template t : variants.subList(variantStart,Math.min(variantStart+10,variants.size()))) {
				String key = t.kind().name();
				String prefer="@prefer."+key;
				boolean fixed=t.name().equals(edit.choices.get(key)), preferred=t.name().equals(edit.choices.get(prefer));
				row((fixed?"固定 · ":preferred?"优先 · ":"")+t.name(),fixed || preferred,() -> change(() -> {
					edit.choices.remove(key); edit.choices.remove(prefer);
					if (preferred) edit.choices.put(key,t.name());
					else if (!fixed) edit.choices.put(prefer,t.name());
				}));
			}
		} else row("读取套装变体",() -> presetAction(DOWNLOAD,edit.preset,false));
		label("套装库",TEAL);
		if (catalog==null || catalog.presets()==null) return;
		int first=pageOf("套装库",catalog.presets().size(),8);
		for (Preset p : catalog.presets().subList(first,Math.min(first+8,catalog.presets().size()))) {
			if (p.shelved()) {
				label("已归档 · "+p.title()+" v"+p.version(),MUTED);
				if (p.mine()) row("恢复私有版本",()->confirm("恢复 "+p.title()+" v"+p.version()+" 并占用一个版本名额？",
					()->presetAction(RESTORE_PRESET,p.id(),false)));
				continue;
			}
			label((p.published() ? "公开" : p.pending() ? "待审" : "私有")+" · "+p.owner(),MUTED);
			row(p.title()+" v"+p.version(),p.id().equals(edit.preset),() -> {
				if (!(p.mine() || p.published())) { toast("该私有版本仅供审批"); return; }
				change(() -> { edit.choosePreset(p.id(),false); scroll=0; });
				if (!sets.containsKey(p.id())) presetAction(DOWNLOAD,p.id(),false);
			});
			if (editing() && edit.leg()>=0 && (p.mine() || p.published()))
				row("只用于第 "+(edit.leg()+1)+" 段",p.id().equals(edit.presetAt(edit.leg())),()->{
					change(()->edit.choosePreset(p.id(),true));
					if (!sets.containsKey(p.id())) presetAction(DOWNLOAD,p.id(),false);
				});
			if ("default".equals(p.id())) {
				row("查看 31 份原件",() -> {
					client.setScreen(new Workshop(this,p.title(),Map.of(),List.of(),false));
				});
			} else row("检查接口与模型",() -> presetAction(DOWNLOAD,p.id(),true));
			if (p.mine() && !p.published() && !p.pending()) pair(op?"直接公开":"申请公开",() -> confirm(op?"免审批，确认向全服公开这个版本？":"申请将这个版本公开？",() -> presetAction(PUBLISH,p.id(),false)),
				"归档版本",()->{
					if (draft().presets().contains(p.id())) { toast("当前路线仍引用该版本，请先更换"); return; }
					confirm("归档 "+p.title()+" v"+p.version()+"？可在套装库恢复",()->presetAction(SHELVE,p.id(),false));
				});
			if (op && p.pending()) pair("允许发布",() -> presetAction(ALLOW,p.id(),false),"拒绝发布",() -> presetAction(DENY,p.id(),false));
		}
	}

	private int page;
	private void checksTab() {
		row("设计检查 · 预算与修复建议",true,()->openPanel(Panel.INSPECT));
		pair("地表 "+(layers.surface?"开":"关"),() -> layers.surface=!layers.surface,
			"净空 "+(layers.clearance?"开":"关"),() -> layers.clearance=!layers.clearance);
		row(clip.cutaway()?"退出地下透视":"地下透视 · 剖开至当前层",clip.cutaway(),this::toggleCutaway);
		if (repairScene!=null) row("恢复全线投影",()->repairScene=null);
		clip.rows(this);
		label("青色放置 · 金色轨道",TEAL);
		label("绿色保留 · 红色手拆",Blueprint.KEEP);
		label("紫色推导 · 蓝色留空",Blueprint.AUTO);
		label("灰色待勘察",MUTED);
		if (editing() && mayReplan() && edit.points.size()>=2) row("重新勘察与预览",true,() -> send(PREVIEW));
		else if (project!=null && !ProjectPanel.archived(project) && (project.mine() || op || project.invited())
			&& project.stage()!=Stage.BUILDING && project.stage()!=Stage.BUILT) row("复核已存 v"+project.version(),true,() -> send(CHECK));
		if (!previewError.isEmpty()) paragraph(previewError,RED);
		else if (!feedback.isEmpty()) paragraph(feedback,GOLD);
		if (view==null) return;
		label(view.plan().cells().size()+" 格 · 保留 "+view.keep().size(),TEAL);
		panel.extensionRows(view);
		if (!view.plan().supports().isEmpty()) {
			if (!view.underwater().isEmpty()) label("深蓝 · 水下墩位 "+view.underwater().size(),Blueprint.EMPTY);
			label("桥基及接岸支撑 "+view.plan().supports().size(),TEAL);
			var supports=view.plan().supports();
			int start=pageOf("支撑",supports.size(),6);
			for (BlockPos base:supports.subList(start,Math.min(start+6,supports.size()))) row("落点 "+base.toShortString(),() -> locate(base));
		}
		var issues=view.plan().issues();
		int issueStart=pageOf("问题",issues.size(),6);
		for (var issue : issues.subList(issueStart,Math.min(issueStart+6,issues.size()))) {
			paragraph(issue.reason(),issue.blocking()?RED:GOLD);
			var p=issue.pos();
			if (p==null) continue;
			row("定位 "+p.toShortString(),() -> locate(p));
			if (issue.reason().contains("命名") && editing()) row("填写路口名",() -> renameJunction(p));
			if (issue.reason().contains("建议延至") && edit.points.size()>=2 && editing()) {
				int end=edit.points.size()-1;
				int n=issue.reason().startsWith("起点") ? 0 : end;
				boolean keep=issue.reason().contains("保留原端点");
				row((n==0?"起点":"终点")+"延长至建议岸线",() -> confirm((keep?"新增 ":"移动至 ")+p.toShortString()+" 并重新核算？",() -> {
					if (keep) change(()->{
						if (!valid(p) || edit.points.size()>=256) throw new IllegalArgumentException("无法新增接岸控制点");
						// Match the planner's estimate by extending the same preset onto the new leg.
						String preset=edit.presetAt(n==0?0:edit.points.size()-2);
						edit.insert(p,n==0?0:edit.points.size());
						edit.choosePreset(preset,true);
					});
					else change(() -> edit.move(n,p,this::valid));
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
		int junctionStart=pageOf("路口",junctions.size(),6);
		for (var e:junctions.entrySet().stream().skip(junctionStart).limit(6).toList()) {
			row("路口 · "+e.getValue(),() -> locate(e.getKey()));
			if (editing()) row("修改名称",() -> renameJunction(e.getKey()));
		}
		if (!view.plan().filters().isEmpty()) {
			paragraph("初装规格共 "+(view.plan().filters().size()*23)+" 张。每斗使用 2 张方向牌和 21 张占位牌，五槽数量为 2、6、5、5、5。复用旧设备时按物资页缺口备料。",MUTED);
		}
		var filters=view.plan().filters();
		int filterStart=pageOf("装填",filters.size(),6);
		for (Filter filter:filters.subList(filterStart,Math.min(filterStart+6,filters.size()))) {
			label(filter.label()+" ×2 + 占位 21",GOLD);
			row(filter.pos().toShortString(),() -> locate(filter.pos()));
		}
	}

	private String stage() { return project == null ? "新工程" : ProjectPanel.stage(project.stage()); }

	String target() {
		return project==null ? "新工程" : "操作目标 v"+project.version()+(dirty?" 的改线稿":"");
	}

	void newProject() {
		resetTools();
		workY=client.player.getBlockPos().getY();
		finishPen();
		browser.exitArchive();
		boxTool=false;
		backups.saved();
		edit.reset(new Draft("新线路","default",0,List.of(),Map.of(),Map.of()));
		project=null;
		saved=null;
		savedScene=null;
		marker=null;
		show(null,null);
		dirty=false;
		baseline=draft();
		revision++;
		clip.reset();
		countdown=backupIn=0;
		cam.focus(client.player.getBlockPos());
		cam.zoom=3;
		tab(Tab.ROUTE);
	}

	void restoreSaved(LocalDrafts.Copy copy) {
		perform(new Request(GET,copy.project(),copy.version(),null,"",Map.of(),List.of()));
		if (pending!=null) restoring=copy;
	}

	void recover(LocalDrafts.Copy copy) {
		resetTools();
		finishPen();
		backups.resume(copy);
		edit.reset(copy.draft());
		changed();
		fit();
		tab(Tab.ROUTE);
		toast("已恢复本地草稿，请核对后保存");
	}
}
