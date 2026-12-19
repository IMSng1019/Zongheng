package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.Transit;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Map rows arrive in pages. The server selects visible versions in the player's dimension. */
final class NetworkScreen extends ToolScreen {
	private static final int ICE=0xff80bbff, LILAC=0xffcf9cff;
	private final Editor editor;
	private final List<Line> lines=new ArrayList<>();
	private List<String> dimensions=List.of();
	private String dimension;
	private final Set<Long> labels=new HashSet<>();
	private final Map<BlockPos,String> places=new LinkedHashMap<>();
	private boolean started,loaded,fewer=true,searching;
	private int page,delay,revision,gauge,limit;
	private double centerX,centerZ,zoom=1;
	private String search="";
	private BlockPos start,end;
	private Line selected;
	private Transit.Trip trip;

	NetworkScreen(Editor editor) {
		super("纵横 · 全服路网");
		this.editor=editor;
		dimension=editor.dimension;
	}

	@Override protected void init() {
		super.init();
		if (!started) reload();
	}

	boolean loaded() { return loaded; }
	int count() { return lines.size(); }

	private void reload() {
		started=true;
		loaded=false;
		places.clear();
		lines.clear();
		selected=null;
		start=end=null;
		page=scroll=0;
		refreshTrip();
		request();
	}

	private void request() {
		limit=1800;
		editor.perform(new Request(zongheng.modid.Model.Action.MAP,dimension,0,null,Integer.toString(page),Map.of(),List.of()));
	}

	@Override public void tick() {
		if (!loaded && delay>0 && --delay==0) request();
		if (!loaded && --limit<=0) {
			loaded=true;
			toast("加载超时，请刷新重试");
		}
	}

	void receive(Reply reply) {
		if (reply.lines()==null || !reply.message().isBlank()) {
			loaded=true;
			toast(reply.message());
			return;
		}
		if (page==0 && reply.dimensions()!=null) dimensions=reply.dimensions();
		for (var l:reply.lines()) {
			if (l.path().size()<2) continue;
			lines.add(l);
			for (var city:l.cities().entrySet()) places.put(BlockPos.fromLong(city.getKey()),city.getValue());
			places.putIfAbsent(l.path().get(0),l.info().draft().title()+" · 起");
			places.putIfAbsent(l.path().get(l.path().size()-1),l.info().draft().title()+" · 终");
			for (int start:l.pathBreaks()) {
				places.putIfAbsent(l.path().get(start-1),l.info().draft().title()+" · 终");
				places.putIfAbsent(l.path().get(start),l.info().draft().title()+" · 分支");
			}
		}
		if (reply.more()) { page++; delay=3; return; }
		loaded=true;
		if (lines.size()==1) selected=lines.get(0);
		if (start!=null && end!=null) refreshTrip();
		fit(lines);
	}

	@Override public void close() { client.setScreen(editor); }

	private void fit(List<Line> all) {
		double left=Double.POSITIVE_INFINITY,right=-left,top=left,bottom=-top;
		for (var line:all) for (var p:line.path()) {
			left=Math.min(left,p.getX());
			right=Math.max(right,p.getX());
			top=Math.min(top,p.getZ());
			bottom=Math.max(bottom,p.getZ());
		}
		if (left>right) return;
		centerX=(left+right)/2;
		centerZ=(top+bottom)/2;
		zoom=Math.max(0.000001,Math.min(16,Math.min((mapW-60)/Math.max(1,right-left),(mapH-72)/Math.max(1,bottom-top))));
	}

	private int x(int x) { return (int)Math.round((x-centerX)*zoom+mapW/2.0); }
	private int y(int z) { return (int)Math.round((z-centerZ)*zoom+HEADER+mapH/2.0); }

	private void focus(BlockPos pos) {
		centerX=pos.getX();
		centerZ=pos.getZ();
		zoom=Math.max(2,zoom);
	}

	private int color(Line l) {
		if (l.info().stage()!=Stage.OPEN) return GOLD;
		if (l.faultCount()>0) return RED;
		return l.info().draft().width()==0?TEAL:ICE;
	}

	private void drawPath(Line l) {
		int size=l==selected?2:1;
		int color=color(l);
		int px=x(l.path().get(0).getX()),py=y(l.path().get(0).getZ());
		for (int i=1;i<l.path().size();i++) {
			var p=l.path().get(i);
			int nx=x(p.getX()),ny=y(p.getZ());
			if (l.pathBreaks().contains(i)) { px=nx; py=ny; continue; }
			int x1=Math.max(-5,Math.min(px,nx)),x2=Math.min(mapW+5,Math.max(px,nx));
			int y1=Math.max(HEADER-5,Math.min(py,ny)),y2=Math.min(height,Math.max(py,ny));
			if (x1<=x2 && y1<=y2 && (nx!=px || ny!=py)) {
				g.fill(x1-size-1,y1-size-1,x2+size+2,y2+size+2,INK);
				g.fill(x1-size,y1-size,x2+size+1,y2+size+1,color);
			}
			px=nx;
			py=ny;
		}
	}

	private void mark(BlockPos p,int color,String label) {
		int px=x(p.getX()),py=y(p.getZ());
		if (px<0 || px>=mapW || py<HEADER || py>=HEADER+mapH) return;
		g.fill(px-4,py-4,px+5,py+5,INK);
		g.fill(px-3,py-3,px+4,py+4,color);
		g.fill(px-1,py-1,px+2,py+2,INK);
		boolean hover=Math.abs(mx-px)<7 && Math.abs(my-py)<7;
		if (hover) hint=label+" · "+p.toShortString();
		if (hover || !label.isEmpty() && (places.size()<16 || zoom>=2 || p.equals(start) || p.equals(end))) {
			String s=shorten(label,Math.min(112,mapW/2));
			int w=textRenderer.getWidth(s);
			int tx=Math.max(3,Math.min(px-w/2,mapW-w-3)),ty=py<HEADER+40?py+8:py-17;
			if (!hover && !p.equals(start) && !p.equals(end)) {
				for (int i=tx/6;i<=(tx+w)/6;i++) for (int j=ty/6;j<=(ty+10)/6;j++)
					if (labels.contains((long)i<<32 | j)) return;
			}
			for (int i=tx/6;i<=(tx+w)/6;i++) for (int j=ty/6;j<=(ty+10)/6;j++) labels.add((long)i<<32 | j);
			g.fill(tx-2,ty-1,tx+w+2,ty+10,INK);
			text(s,tx,ty,color);
		}
	}

	private void drawMap() {
		g.enableScissor(0,HEADER,mapW,height-FOOT);
		g.fillGradient(0,HEADER,mapW,height-FOOT,0xff193036,0xff101b21);
		int span=16;
		while (span*zoom<32) span*=2;
		double grid=zoom*span;
		for (double i=x(0)%grid;i<mapW;i+=grid) g.fill((int)i,HEADER,(int)i+1,height-FOOT,0x274f888f);
		for (double j=y(0)%grid;j<height-FOOT;j+=grid) g.fill(0,(int)j,mapW,(int)j+1,0x274f888f);
		for (var l:lines) if (l!=selected) drawPath(l);
		if (selected!=null) drawPath(selected);
		for(var l:lines) {
			for (var pos:l.junctions()) mark(pos,WHITE,"");
			for (var pos:l.jams()) mark(pos,LILAC,"堵");
			for (var pos:l.faults()) mark(pos,RED,"!");
		}
		labels.clear();
		places.forEach((p,name)->{if (!p.equals(start) && !p.equals(end)) mark(p,WHITE,name);});
		if (start!=null) mark(start,TEAL,"起点");
		if (end!=null) mark(end,GOLD,"终点");
		text("网格 "+span+" 格",7,height-FOOT-13,MUTED);
		if (lines.isEmpty()) g.drawCenteredTextWithShadow(textRenderer,loaded?"本维度暂无可见在建或运营线路":"正在读取路网…",mapW/2,height/2,WHITE);
		g.disableScissor();
	}

	@Override void draw() {
		text("路网",52,8,WHITE);
		button(mapW-95,3,43,"全图",false,()->fit(lines));
		button(mapW-49,3,44,"刷新",false,()->{if(loaded) reload();});
		button(mapW+4,3,sideW-8,"返回规划图",false,this::close);
		hint="左键查看线路或选站 · 右拖平移 · 滚轮缩放";
		drawMap();
		g.fill(0,HEADER,mapW,HEADER+16,0xdf101719);
		text("铁路",5,HEADER+4,TEAL);
		text("冰道",33,HEADER+4,ICE);
		text("在建",61,HEADER+4,GOLD);
		text("故障",89,HEADER+4,RED);
		text("拥堵",117,HEADER+4,LILAC);
		text("北 ↑",mapW-30,HEADER+4,MUTED);
		beginRows(HEADER);
		label("线路 "+lines.size()+" · 站点及端点 "+places.size()+(loaded?"":" · 加载中"),TEAL);
		String dimName=switch(dimension) {
			case "minecraft:overworld" -> "主世界";
			case "minecraft:the_nether" -> "下界";
			case "minecraft:the_end" -> "末地";
			default -> dimension;
		};
		if (dimensions.size()>1) row(dimName+" · 切换维度",()->{
			if (!loaded) return;
			dimension=dimensions.get((dimensions.indexOf(dimension)+1)%dimensions.size());
			reload();
		});
		else label(dimName,MUTED);
		pair("选起终点",()->{selected=null;scroll=0;},"清空选择",()->{start=end=null;selected=null;scroll=0;refreshTrip();});
		if (selected!=null) detail();
		if (start!=null) {
			label("起 · "+places.get(start),TEAL);
			if (end==null) label("请点选终点",GOLD);
			else itinerary();
		}
		row(search.isBlank()?"查找城市、站点或线路":"搜索 · "+search,()->input("输入地名或线路名，留空显示全部",search,v->{search=v.strip();scroll=0;}));
		if (!search.isBlank()) row("清除搜索",()->search="");
		label("城市、车站与端点",GOLD);
		for (var entry:places.entrySet()) if (entry.getValue().contains(search)) {
			var pos=entry.getKey();
			row(entry.getValue(),pos.equals(start)||pos.equals(end),()->{pick(pos);focus(pos);});
		}
		label("线路详情",GOLD);
		for (var line:lines) if (line.info().draft().title().contains(search))
			row(line.info().draft().title()+" · "+ProjectPanel.stage(line.info().stage()),line==selected,()->{
				selected=line; fit(List.of(line)); scroll=0;
			});
		endRows();
	}

	private void detail() {
		var l=selected;
		var info=l.info();
		paragraph(info.draft().title()+" · v"+info.version()+" · "+Editor.gaugeName(info.draft().width()),color(l));
		label(ProjectPanel.stage(info.stage())+" · "+info.owner(),WHITE);
		progress(info.completed(),info.total());
		if (info.stage()!=Stage.OPEN) label(info.completed()+" / "+info.total()+" 格",MUTED);
		paragraph(info.atp(),MUTED);
		if (!l.traffic().isBlank()) paragraph(l.traffic(),GOLD);
		if (dimension.equals(editor.dimension)) {
			var newest=lines.stream().filter(row->row.info().id().equals(info.id()))
				.max(Comparator.comparingInt(row->row.info().version())).orElse(l);
			pair(newest==l?"工程与用料":"查看改线版本",()->editor.open(newest.info()),"吸附参考",()->{close();editor.reference(l);});
		} else label("切回工程所在维度可编辑",MUTED);
		if (l.faultCount()>0) label("确认故障 "+l.faultCount()+" 处",RED);
		for(var pos:l.faults()) row("故障 "+pos.toShortString(),()->focus(pos));
		for(var pos:l.jams()) row("堵点 "+pos.toShortString(),()->focus(pos));
	}

	private void itinerary() {
		label("终 · "+places.get(end),GOLD);
		pair(fewer?"✓ 少换乘":"少换乘",()->{fewer=true;refreshTrip();},fewer?"短距离":"✓ 短距离",()->{fewer=false;refreshTrip();});
		if (searching) label("正在计算换乘",MUTED);
		else if (trip==null) paragraph("暂无正常通车路径，可规划连接线。",RED);
		else {
			label("约 "+trip.distance()+" 格 · 换乘 "+trip.transfers()+" 次",TEAL);
			for (var leg:trip.steps()) {
				paragraph((leg.transfer()?"换乘 "+leg.line()+" · 步行 ":"乘 "+leg.line()+" · ")+leg.distance()+" 格",leg.transfer()?GOLD:WHITE);
				row("至 "+places.getOrDefault(leg.to(),leg.to().toShortString()),()->focus(leg.to()));
			}
			paragraph("仅供规划。邻站步行请核对地形。",MUTED);
		}
		if (!dimension.equals(editor.dimension)) { label("请先进入此维度再创建工程",MUTED); return; }
		row("新线制式 · "+Editor.gaugeName(gauge),()->gauge=gauge==0?5:gauge==5?7:0);
		row("创建城际连接草稿",true,()->{
			String title=places.get(start)+" → "+places.get(end);
			var draft=new Draft(title.substring(0,Math.min(title.length(),48)),"default",gauge,
				List.of(new Point(start,false,true,""),new Point(end,false,true,"")),Map.of(),Map.of());
			close();
			editor.leaveDraft(()->{editor.newProject();editor.applyDraft(draft);editor.toast("已设起终点。可增设必经点，再点智能选线");});
		});
	}

	private void pick(BlockPos pos) {
		selected=null;
		scroll=0;
		if (start==null || end!=null) { start=pos; end=null; }
		else if (!pos.equals(start)) end=pos;
		refreshTrip();
	}

	private void refreshTrip() {
		int ticket=++revision;
		trip=null;
		searching=start!=null && end!=null;
		if (!searching) return;
		var a=start;
		var b=end;
		var routes=List.copyOf(lines);
		boolean mode=fewer;
		CompletableFuture.supplyAsync(()->Transit.route(routes,a,b,mode)).whenCompleteAsync((value,error)->{
			if (ticket!=revision || client.currentScreen!=this) return;
			searching=false;
			trip=value;
			if (error!=null) toast("换乘计算失败，请刷新");
		},client);
	}

	@Override public boolean mouseClicked(double px,double py,int button) {
		if (super.mouseClicked(px,py,button)) return true;
		if (px>=mapW || py<HEADER || py>=height-FOOT || button!=0) return false;
		double best=9;
		BlockPos choice=null;
		for(var p:places.keySet()) {
			double distance=Math.hypot(x(p.getX())-px,y(p.getZ())-py);
			if (distance<best) { best=distance; choice=p; }
		}
		if (choice!=null) { pick(choice); return true; }
		selected=null;
		for (var line:lines) for (int i=1;i<line.path().size();i++) {
			if (line.pathBreaks().contains(i)) continue;
			var a=line.path().get(i-1);
			var b=line.path().get(i);
			int x1=x(a.getX()),x2=x(b.getX()),y1=y(a.getZ()),y2=y(b.getZ());
			double dx=Math.max(0,Math.max(Math.min(x1,x2)-px,px-Math.max(x1,x2)));
			double dy=Math.max(0,Math.max(Math.min(y1,y2)-py,py-Math.max(y1,y2)));
			double distance=Math.hypot(dx,dy);
			if (distance<best) {best=distance;selected=line;}
		}
		scroll=0;
		return true;
	}

	@Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		if (!modal() && button==1 && x<mapW) {centerX-=dx/zoom;centerZ-=dy/zoom;return true;}
		return super.mouseDragged(x,y,button,dx,dy);
	}

	@Override public boolean mouseScrolled(double x,double y,double h,double v) {
		if (super.mouseScrolled(x,y,h,v)) return true;
		double next=Math.max(.000001,Math.min(32,zoom*Math.pow(1.25,v)));
		centerX+=(x-mapW/2.0)*(1/zoom-1/next);
		centerZ+=(y-HEADER-mapH/2.0)*(1/zoom-1/next);
		zoom=next;
		return true;
	}
}
