package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.Terrain;
import zongheng.modid.template.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Edits are deterministic operations against unmodified originals and are replayed by the server. */
final class Workshop extends ToolScreen {
	private final Editor parent;
	private final MapCamera cam = new MapCamera();
	private final Map<String,byte[]> files = new LinkedHashMap<>();
	private final List<String> edits = new ArrayList<>();
	private List<Template> pieces = List.of();
	private Blueprint scene;
	private String name;
	private static final int PER_PAGE=12;
	private int index, piecesPage, issuePage;
	private final Clip clip = new Clip();
	private boolean uploading, modified, moved, second, clearance;
	private int pressed = -1, depth, previewSequence;
	private double downX, downY;
	private Plan trial;
	private String trialTitle;
	private BlockPos focus;
	private List<Cell> hits = List.of();
	private boolean fit, busy, models = true;
	private BlockPos mark, corner;
	private String error = "";
	final boolean editable;

	Workshop(Editor parent,String name,Map<String,byte[]> files,List<String> edits,boolean editable) {
		this(parent,name,files,edits,editable,List.of());
	}

	Workshop(Editor parent,String name,Map<String,byte[]> files,List<String> edits,boolean editable,List<Template> decoded) {
		super("纵横 · 模板工坊");
		this.parent = parent;
		this.name = name;
		this.editable = editable;
		cam.orbit = true;
		this.files.putAll(files);
		this.edits.addAll(edits);
		if (!decoded.isEmpty()) {
			pieces=decoded;
			select(0);
		} else if (!editable && files.isEmpty()) {
			pieces = Templates.defaults();
			select(0);
		} else if (!files.isEmpty()) parse(files,edits);
	}

	@Override
	public void close() {
		client.setScreen(parent);
	}

	boolean dirty() {
		return modified || busy;
	}

	BlockPos selectedBlock() { return mark; }
	Plan preview() { return trial; }
	MapCamera camera() { return cam; }

	void uploadReply(boolean success) {
		uploading = false;
		if (success) modified = false;
		else toast("上传未确认，已保留校正");
	}

	private void select(int i) {
		index = Math.max(0, Math.min(i,pieces.size()-1));
		piecesPage=index/PER_PAGE;
		issuePage=0;
		scene = pieces.isEmpty() ? null : new Blueprint(pieces.get(index));
		clip.reset();
		hits = List.of();
		focus = null;
		trial = null;
		trialTitle = null;
		previewSequence++;
		fit = true;
		mark = corner = null;
		scroll = 0;
	}

	private void parse(Map<String,byte[]> source,List<String> commands) {
		if (busy || uploading) return;
		busy = true;
		var copy = Map.copyOf(source);
		var operations = List.copyOf(commands);
		var mc = net.minecraft.client.MinecraftClient.getInstance();
		CompletableFuture.supplyAsync(() -> Templates.read(copy,operations)).whenCompleteAsync((result,bad) -> {
			busy = false;
			if (bad!=null) {
				error = Objects.toString(bad.getCause()==null?bad.getMessage():bad.getCause().getMessage(),"读取失败");
				toast(error);
				return;
			}
			error = "";
			modified |= !copy.equals(files) || !operations.equals(edits);
			files.clear();
			files.putAll(copy);
			edits.clear();
			edits.addAll(operations);
			pieces = result;
			select(index);
		},mc);
	}

	private void edit(String type, String value) {
		if (busy || uploading) return;
		if (edits.size()>=128) { toast("最多 128 次校正"); return; }
		var next = new ArrayList<>(edits);
		next.add(type+" "+index+" "+value);
		parse(files,next);
	}

	private static boolean supported(Path path) {
		String n = path.getFileName().toString().toLowerCase(Locale.ROOT);
		return n.endsWith(".nbt") || n.endsWith(".litematic");
	}

	private void folder() {
		try {
			Path dir = client.runDirectory.toPath().resolve("zongheng/imports");
			Files.createDirectories(dir);
			try (var stream=Files.list(dir)) {
				filesDragged(stream.filter(Workshop::supported).limit(65).toList());
			}
		} catch (IOException e) { toast(e.getMessage()); }
	}

	@Override
	public void filesDragged(List<Path> paths) {
		if (busy || uploading || !editable) return;
		if (paths.isEmpty()) { toast("请放入文件至 zongheng/imports"); return; }
		if (!edits.isEmpty()) {
			confirm("重新分组会清除本地校正，继续？",() -> read(paths));
		} else read(paths);
	}

	private void read(List<Path> paths) {
		var next = new TreeMap<>(files);
		try {
			for (Path p:paths) {
				if (!supported(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) throw new IOException("只接受 .litematic 和 .nbt");
				if (Files.size(p)>3145728 || next.size()>=64) throw new IOException("文件超限");
				String file=p.getFileName().toString();
				if (next.containsKey(file)) throw new IOException("重名文件 "+file);
				try (var input=Files.newInputStream(p)) {
					next.put(file,input.readNBytes(3145729));
				}
				if (next.values().stream().mapToLong(v -> v.length).sum()>3145728) throw new IOException("套装总大小超限");
			}
			parse(next,List.of());
		} catch (IOException e) { toast(e.getMessage()); }
	}

	private static String kind(Kind kind) {
		return switch(kind) {
			case STRAIGHT -> "直线";
			case CORNER -> "转弯";
			case SLOPE -> "斜坡";
			case BRIDGE -> "直桥";
			case BRIDGE_CORNER -> "弯桥";
			case BRIDGE_SLOPE -> "接桥坡";
			case JUNCTION -> "十字口";
			case TEE -> "丁字口";
			case STATION -> "车站";
			case TUNNEL -> "隧道";
			case SLOPE_TUNNEL -> "坡道隧道";
			case FILLER -> "补段";
			case UNKNOWN -> "待识别";
		};
	}

	private static String xyz(BlockPos pos) {
		return pos.getX()+" "+pos.getY()+" "+pos.getZ();
	}

	@Override
	void draw() {
		hint="左拖旋转 · 右拖平移 · 滚轮缩放 · 单击选块，Shift 单击标记另一个角";
		text(shorten("模板工坊 · "+name,mapW-58),52,8,WHITE);
		button(mapW+4,3,sideW-9,"返回规划图",false,this::close);
		cam.layout(mapW,mapH);
		g.enableScissor(0, HEADER, mapW,height-FOOT);
		if (scene!=null && fit) {
			cam.fit(scene.bounds());
			fit=false;
		}
		cam.grid(g);
		if (scene!=null) scene.render(this,cam,models,clip,clearance);
		else {
			g.drawCenteredTextWithShadow(textRenderer,"拖入一组投影或结构",mapW/2,height/2-10,TEAL);
			g.drawCenteredTextWithShadow(textRenderer,".litematic   /   .nbt",mapW/2,height/2+6,MUTED);
		}
		g.getMatrices().push();
		g.getMatrices().translate(0,0,350);
		if (trial!=null) {
			for (Issue issue : trial.issues()) {
				BlockPos at = issue.pos();
				if (clip.contains(at)) g.drawBorder(cam.px(at)-4,cam.py(at)-4,9,9,issue.blocking()?RED:GOLD);
			}
			if (focus!=null) drawZone(focus,focus,TEAL);
		} else if (!pieces.isEmpty()) {
			var template=pieces.get(index);
			for (var zone:template.locks()) drawZone(zone.min(),zone.max(),RED);
			if (mark!=null && corner!=null) drawZone(mark,corner,GOLD);
			for (var stop:template.stops()) text("停",cam.px(stop),cam.py(stop),TEAL);
			for (Port p:template.ports()) {
				cam.line(g,p.center(),p.center().offset(p.outward(),2),2,TEAL);
				text(p.outward().getName(),cam.px(p.center()),cam.py(p.center()),GOLD);
				if (template.width()==0) {
					text("进",cam.px(p.incoming()),cam.py(p.incoming())-10,Blueprint.KEEP);
					text("出",cam.px(p.outgoing()),cam.py(p.outgoing())-10,RED);
				}
			}
			if (mark!=null) g.drawBorder(cam.px(mark)-5,cam.py(mark)-5,11,11,GOLD);
			if (corner!=null) g.drawBorder(cam.px(corner)-5,cam.py(corner)-5,11,11,RED);
			for (var entry:template.filters().entrySet()) {
				BlockPos p=entry.getKey();
				g.drawBorder(cam.px(p)-3,cam.py(p)-3,7,7,GOLD);
				if (cam.zoom>22) text(entry.getValue(),cam.px(p),cam.py(p),GOLD);
			}
		}
		g.disableScissor();
		button(5,HEADER+4,42,"全景",false,() -> { fit=true; clip.reset(); });
		button(49,HEADER+4,42,models?"模型":"状态",models,() -> models=!models);
		button(93,HEADER+4,48,"净空",clearance,() -> clearance=!clearance);
		beginRows(HEADER);
		if (busy) label(trialTitle==null?"正在识别样板…":"正在试拼…",TEAL);
		if (uploading) label("正在上传，暂时锁定校正",GOLD);
		if (trial!=null) {
			trialRows();
			endRows();
			g.getMatrices().pop();
			return;
		}
		if (!error.isBlank()) paragraph(error,RED);
		if (editable && !busy && !uploading) {
			pair("读取目录",this::folder,"清空",() -> confirm("清空当前本地导入和校正？",() -> {
				files.clear(); edits.clear(); pieces=List.of(); modified=false; select(0);
			}));
			if (!files.isEmpty()) {
				row("上传私有版 · "+files.size()+" 文件",true,() -> input("套装名 · 同名创建新版本",name,s -> {
					if (!busy && !uploading) {
						name=s;
						uploading=parent.upload(s,Map.copyOf(files),List.copyOf(edits));
						if (!uploading) toast("还有操作未完成，请稍后上传");
					}
				}));
			} else paragraph("将文件拖入窗口，或放入游戏目录下的 zongheng/imports 后点读取目录。",MUTED);
			if (!edits.isEmpty()) row("撤销 "+edits.get(edits.size()-1),() -> parse(files,edits.subList(0,edits.size()-1)));
		}
		if (!pieces.isEmpty()) {
			Template t=pieces.get(index);
			if (!busy && !uploading) trialChoices(t);
			pair("上一件",() -> select((index+pieces.size()-1)%pieces.size()),"下一件",() -> select((index+1)%pieces.size()));
			paragraph((index+1)+"/"+pieces.size()+"  "+t.name(),GOLD);
			label(kind(t.kind())+" · "+Editor.gaugeName(t.width()),TEAL);
			if (!t.problem().isBlank()) paragraph("待校正 · "+t.problem(),RED);
			if (t.iceLift()) label("已标记实测升降",TEAL);
			for (var stop:t.stops()) row("停靠 "+xyz(stop),()->{cam.focus(stop); cam.zoom=16;});
			for (var zone:t.locks()) paragraph("禁切 "+xyz(zone.min())+" 至 "+xyz(zone.max()),RED);
			label(t.sizeX()+" × "+t.sizeY()+" × "+t.sizeZ()+" · "+t.blocks().size()+" 块",WHITE);
			label("高差 "+t.rise()+" · 跨距 "+t.run()+" · 周期 "+t.repeat(),MUTED);
			if (!t.sourceHash().isEmpty()) label("SHA-256 · "+t.sourceHash().substring(0,12),MUTED);
			if (t.quarterSlope()) label("原件升轨间隔 3 格 · 计划 "+(t.grade()>0?t.grade():4)+" 格",GOLD);
			if (t.protectedCut() || t.machine()) label(t.machine()?"红石整机 · 禁切":"保护区域 · 禁切",GOLD);
			for (String note:t.notes()) paragraph(note,GOLD);
			for (Port p:t.ports()) row(p.outward().getName()+" "+p.center().toShortString(),() -> {
				cam.focus(p.center()); cam.zoom=16; mark=p.center();
			});
			clip.rows(this);
			if (editable && !busy && !uploading) corrections(t);
			int pages=(pieces.size()+PER_PAGE-1)/PER_PAGE;
			label("全部样板 · "+(piecesPage+1)+" / "+pages,TEAL);
			if (pages>1) pair("上一页",()->piecesPage=(piecesPage+pages-1)%pages,
				"下一页",()->piecesPage=(piecesPage+1)%pages);
			int first=piecesPage*PER_PAGE;
			for (int i=first;i<Math.min(first+PER_PAGE,pieces.size());i++) {
				int n=i;
				row((i+1)+" · "+pieces.get(i).name(),i==index,() -> select(n));
			}
		}
		endRows();
		g.getMatrices().pop();
	}

	private void trialChoices(Template t) {
		int unit = t.kind()==Kind.STRAIGHT?t.run()+1:pieces.stream().filter(p->p.kind()==Kind.STRAIGHT &&
				(t.width()<0 || p.width()==t.width())).mapToInt(p->p.run()+1).findFirst().orElse(8);
		int length = Math.min(1024,Math.max(2,unit*2));
		pair("直件相接",()->trial(TrialAssembly.Test.SPLICE,length),"余长补齐",()->
				input("试拼净长 · 2 至 1024 格",""+Math.min(1024,length+3),s->trial(TrialAssembly.Test.SHORT,Integer.parseInt(s))));
		pair("坡底坡顶",()->trial(TrialAssembly.Test.SLOPE,Math.max(10,t.run()+1)),"转角 90°",()->trial(TrialAssembly.Test.TURN,24));
		pair("车站接入",()->trial(TrialAssembly.Test.STATION,24),"路口接入",()->trial(TrialAssembly.Test.CROSS,24));
		pair("跨沟接岸",()->trial(TrialAssembly.Test.BRIDGE,t.kind()==Kind.BRIDGE?t.run()+1:26),
				"隧道接入",()->trial(TrialAssembly.Test.TUNNEL,24));
	}

	private void trial(TrialAssembly.Test test,int size) {
		if (busy || uploading || pieces.isEmpty()) return;
		if (size<2 || size>1024) throw new IllegalArgumentException("请指定 2 至 1024 格");
		var set=pieces;
		var t=set.get(index);
		busy=true;
		error="";
		trialTitle=test.label;
		int token=++previewSequence;
		CompletableFuture.supplyAsync(()->TrialAssembly.run(set,t,test,size)).whenCompleteAsync((plan,bad)->{
			busy=false;
			if (token!=previewSequence) return;
			if (bad!=null) {
				error=Objects.toString(bad.getCause()==null?bad.getMessage():bad.getCause().getMessage(),"试拼失败");
				trialTitle=null;
				return;
			}
			trial=plan;
			scene=new Blueprint(plan);
			fit=true;
			clip.reset();
			hits=List.of();
			scroll=0;
			focus=null;
		},client);
	}

	private void trialRows() {
		row("返回单件校正",true,()->select(index));
		paragraph(trialTitle+" · 试拼地形，不含世界复核",GOLD);
		paragraph("当前样板 "+pieces.get(index).name(),TEAL);
		if (trial.issues().isEmpty()) label("试拼无冲突",TEAL);
		if (focus!=null) {
			label("定位 "+xyz(focus),GOLD);
			pair("南北两侧",()->slice(2),"东西两侧",()->slice(0));
			if (!hits.isEmpty()) paragraph(hits.get(depth).source()+" · "+hits.get(depth).state(),TEAL);
		}
		int pageCount=(trial.issues().size()+PER_PAGE-1)/PER_PAGE;
		if (pageCount>1) {
			label("试拼问题 · "+(issuePage+1)+" / "+pageCount,GOLD);
			pair("上一页",()->issuePage=(issuePage+pageCount-1)%pageCount,"下一页",()->issuePage=(issuePage+1)%pageCount);
		}
		for (Issue issue:trial.issues().stream().skip((long)issuePage*PER_PAGE).limit(PER_PAGE).toList()) {
			row((issue.blocking()?"阻断 ":"提示 ")+xyz(issue.pos()),()->{
				focus=issue.pos();hits=List.of();clip.reset();cam.focus(focus);cam.zoom=13;fit=false;scroll=0;
			});
			paragraph(issue.reason(),issue.blocking()?RED:GOLD);
		}
		clip.rows(this);
	}

	private void slice(int axis) {
		if (focus==null) return;
		int value=axis==0?focus.getX():focus.getZ();
		clip.reset();
		clip.min[axis]=value-1;
		clip.max[axis]=value+1;
		cam.focus(focus);cam.zoom=13;fit=false;
	}

	private void drawZone(BlockPos a,BlockPos b,int color) {
		int[] xs={Math.min(a.getX(),b.getX()),Math.max(a.getX(),b.getX())};
		int[] ys={Math.min(a.getY(),b.getY()),Math.max(a.getY(),b.getY())};
		int[] zs={Math.min(a.getZ(),b.getZ()),Math.max(a.getZ(),b.getZ())};
		for (int n=0;n<8;n++) {
			double x=xs[n&1]+((n&1)==0?-.5:.5);
			double y=ys[n>>1&1]+((n&2)==0?-.5:.5);
			double z=zs[n>>2]+((n&4)==0?-.5:.5);
			if ((n&1)==0) edge(x,y,z,xs[1]+.5,y,z,color);
			if ((n&2)==0) edge(x,y,z,x,ys[1]+.5,z,color);
			if ((n&4)==0) edge(x,y,z,x,y,zs[1]+.5,color);
		}
	}

	private void edge(double x,double y,double z,double x1,double y1,double z1,int color) {
		cam.line(g,cam.sx(x,z),cam.sy(x,y,z),cam.sx(x1,z1),cam.sy(x1,y1,z1),1,color);
	}

	private void corrections(Template t) {
		label("校正 · "+(mark==null?"未选中":mark.toShortString()),TEAL);
		if (corner!=null && mark!=null) {
			long volume = (long)(Math.abs(corner.getX()-mark.getX())+1)*(Math.abs(corner.getY()-mark.getY())+1)
					*(Math.abs(corner.getZ()-mark.getZ())+1);
			label("另一角 "+xyz(corner)+" · "+volume+" 格",GOLD);
			row("清除选区",()->{mark=corner=null;hits=List.of();});
		}
		String pos=mark==null?"0 0 0":xyz(mark);
		pair("改名",() -> input("样板名称",t.name(),v -> edit("name",v)),
			"周期",() -> input("重复长度",""+t.repeat(),v -> edit("repeat",v)));
		pair("拆分",() -> input("切割轴及坐标 · 例如 x 3","x "+(mark==null?1:mark.getX()),v -> edit("split",v)),
			"合并",() -> input("输入同文件的另一件编号","",v -> edit("merge",""+(Integer.parseInt(v)-1))));
		row("标记不可裁切区域",() -> input("两角 X Y Z，留空整件禁切",corner==null?"":pos+" "+xyz(corner),v -> edit("lock",v)));
		row("剔除录入环境",() -> input("仅剔除模板选区，不会删除世界方块",pos+" "+(corner==null?pos:xyz(corner)),
			v->edit("exclude",v)));
		if (t.kind()==Kind.STATION) row("新增停靠点",()->input("选中轨道或冰面 · X Y Z",pos,v->edit("stop",v)));
		if (t.kind()==Kind.SLOPE || t.kind()==Kind.SLOPE_TUNNEL) {
			if (t.width()>0 && !t.iceLift() && t.rise()>0)
				row("确认升降实测",()->confirm("已驾船双向验证升降通道可通行？",()->edit("lift","")));
			if (t.width()==0) row("每升一格 · "+(t.grade()>0?t.grade():t.quarterSlope()?"4 格":"自动"),
					()->input("每升 1 格的水平长度，0 为自动",""+t.grade(),v->edit("grade",v)));
		}
		for (Direction d:Direction.Type.HORIZONTAL) {
			String dir=d.getName();
			if (t.ports().stream().anyMatch(p -> p.outward()==d)) pair(dir,() -> port(dir,pos),"删除接口",() -> edit("remove",dir));
			else row("添加 "+dir+" 接口",() -> port(dir,pos));
		}
		row("切换宽度 · "+Editor.gaugeName(t.width()),() -> edit("kind",t.kind().name()+" "+(t.width()==0?5:t.width()==5?7:0)));
		for (Kind k:Kind.values()) if (k!=Kind.UNKNOWN) row(kind(k),t.kind()==k,() -> edit("kind",k.name()));
	}

	private void port(String dir,String current) {
		input(dir+" 接口中心 · X Y Z",current,v -> edit("port",dir+" "+v));
	}

	@Override
	public boolean mouseClicked(double x,double y,int button) {
		pressed=-1;
		if (super.mouseClicked(x,y,button)) return true;
		if (!cam.inside(x,y)) return false;
		pressed=button;
		moved=false;
		second=hasShiftDown() && mark!=null;
		downX=x;
		downY=y;
		return true;
	}

	@Override
	public boolean mouseReleased(double x,double y,int button) {
		if (pressed!=button) return super.mouseReleased(x,y,button);
		pressed=-1;
		if (button!=0 || moved || Math.hypot(x-downX,y-downY)>3 || modal() || !cam.inside(x,y) || scene==null) return true;
		List<Cell> stack=scene.pick(cam,x,y,clip,clearance);
		if (stack.isEmpty()) return true;
		depth=stack.equals(hits)?(depth+1)%stack.size():0;
		hits=stack;
		Cell hit=stack.get(depth);
		if (trial!=null) focus=hit.pos();
		else if (second) corner=hit.pos();
		else {mark=hit.pos();corner=null;}
		toast((depth+1)+"/"+stack.size()+" · "+xyz(hit.pos())+" "+hit.source());
		return true;
	}

	@Override
	public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		if (pressed==button && !modal()) {
			if (!moved && Math.hypot(x-downX,y-downY)<=3) return true;
			moved=true;
			hits=List.of();
			if (button==0) cam.rotate(dx,dy); else cam.pan(dx,dy);
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseScrolled(double x,double y,double h,double v) {
		if (!super.mouseScrolled(x,y,h,v)) cam.wheel(x,y,v);
		return true;
	}
}
