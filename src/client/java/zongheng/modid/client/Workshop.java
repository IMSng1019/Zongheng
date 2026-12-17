package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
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
	private int index, clip = Integer.MAX_VALUE;
	private boolean fit, busy, models = true;
	private BlockPos mark, corner;
	private String error = "";
	final boolean editable;

	Workshop(Editor parent,String name,Map<String,byte[]> files,List<String> edits,boolean editable) {
		super("纵横 · 模板工坊");
		this.parent = parent;
		this.name = name;
		this.editable = editable;
		cam.orbit = true;
		this.files.putAll(files);
		this.edits.addAll(edits);
		if (!editable && files.isEmpty()) {
			pieces = Templates.defaults();
			select(0);
		} else if (!files.isEmpty()) parse(files,edits);
	}

	@Override
	public void close() {
		client.setScreen(parent);
	}

	private void select(int i) {
		index = Math.max(0, Math.min(i,pieces.size()-1));
		scene = pieces.isEmpty() ? null : new Blueprint(pieces.get(index));
		clip = Integer.MAX_VALUE;
		fit = true;
		mark = corner = null;
		scroll = 0;
	}

	private void parse(Map<String,byte[]> source,List<String> commands) {
		if (busy) return;
		busy = true;
		var copy = Map.copyOf(source);
		var operations = List.copyOf(commands);
		var mc = net.minecraft.client.MinecraftClient.getInstance();
		CompletableFuture.supplyAsync(() -> Templates.read(copy,operations)).whenCompleteAsync((result,bad) -> {
			busy = false;
			if (bad!=null) {
				error = Objects.toString(bad.getCause().getMessage(),"读取失败");
				toast(error);
				return;
			}
			error = "";
			files.clear();
			files.putAll(copy);
			edits.clear();
			edits.addAll(operations);
			pieces = result;
			select(index);
		},mc);
	}

	private void edit(String type, String value) {
		if (busy) return;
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
		if (busy || !editable) return;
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
			cam.fit(pieces.get(index).blocks().keySet());
			fit=false;
		}
		cam.grid(g);
		if (scene!=null) scene.render(this,cam,models,clip,false);
		else {
			g.drawCenteredTextWithShadow(textRenderer,"拖入一组投影或结构",mapW/2,height/2-10,TEAL);
			g.drawCenteredTextWithShadow(textRenderer,".litematic   /   .nbt",mapW/2,height/2+6,MUTED);
		}
		g.getMatrices().push();
		g.getMatrices().translate(0,0,350);
		if (!pieces.isEmpty()) {
			var template=pieces.get(index);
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
		button(5,HEADER+4,42,"全景",false,() -> fit=true);
		button(49,HEADER+4,42,models?"模型":"状态",models,() -> models=!models);
		button(93,HEADER+4,48,clip==Integer.MAX_VALUE?"剖面":"Y "+clip,false,
			() -> input("显示至 Y 层，留空还原","",s -> clip=s.isBlank()?Integer.MAX_VALUE:Integer.parseInt(s)));
		beginRows(HEADER);
		if (busy) label("正在识别样板…",TEAL);
		if (!error.isBlank()) paragraph(error,RED);
		if (editable) {
			pair("读取目录",this::folder,"清空",() -> confirm("清空当前本地导入和校正？",() -> {
				files.clear(); edits.clear(); pieces=List.of(); select(0);
			}));
			if (!files.isEmpty()) {
				row("上传私有版 · "+files.size()+" 文件",true,() -> input("套装名 · 同名创建新版本",name,s -> {
					if (!busy) {
						name=s;
						parent.upload(s,files,edits);
					}
				}));
			} else paragraph("将文件拖入窗口，或放入游戏目录下的 zongheng/imports 后点读取目录。",MUTED);
			if (!edits.isEmpty()) row("撤销 "+edits.get(edits.size()-1),() -> parse(files,edits.subList(0,edits.size()-1)));
		}
		if (!pieces.isEmpty()) {
			Template t=pieces.get(index);
			pair("上一件",() -> select((index+pieces.size()-1)%pieces.size()),"下一件",() -> select((index+1)%pieces.size()));
			paragraph((index+1)+"/"+pieces.size()+"  "+t.name(),GOLD);
			label(kind(t.kind())+" · "+Editor.gaugeName(t.width()),TEAL);
			label(t.sizeX()+" × "+t.sizeY()+" × "+t.sizeZ()+" · "+t.blocks().size()+" 块",WHITE);
			label("高差 "+t.rise()+" · 跨距 "+t.run()+" · 周期 "+t.repeat(),MUTED);
			if (t.protectedCut() || t.machine()) label(t.machine()?"红石整机 · 禁切":"保护区域 · 禁切",GOLD);
			for (String note:t.notes()) paragraph(note,GOLD);
			for (Port p:t.ports()) row(p.outward().getName()+" "+p.center().toShortString(),() -> {
				cam.focus(p.center()); cam.zoom=16; mark=p.center();
			});
			if (editable) corrections(t);
			label("全部样板",TEAL);
			for (int i=0;i<pieces.size();i++) {
				int n=i;
				row((i+1)+" · "+pieces.get(i).name(),i==index,() -> select(n));
			}
		}
		endRows();
		g.getMatrices().pop();
	}

	private void corrections(Template t) {
		label("校正 · "+(mark==null?"未选中":mark.toShortString()),TEAL);
		String pos=mark==null?"0 0 0":xyz(mark);
		pair("改名",() -> input("样板名称",t.name(),v -> edit("name",v)),
			"周期",() -> input("重复长度",""+t.repeat(),v -> edit("repeat",v)));
		pair("拆分",() -> input("切割轴及坐标 · 例如 x 3","x "+(mark==null?1:mark.getX()),v -> edit("split",v)),
			"合并",() -> input("输入同文件的另一件编号","",v -> edit("merge",""+(Integer.parseInt(v)-1))));
		row("标记不可裁切区域",() -> input("两角 X Y Z，留空整件禁切",corner==null?"":pos+" "+xyz(corner),v -> edit("lock",v)));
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
		if (super.mouseClicked(x,y,button)) return true;
		if (!cam.inside(x,y)) return false;
		if (button==0 && scene!=null && scene.hover!=null) {
			if (hasShiftDown()) corner=scene.hover.pos(); else mark=scene.hover.pos();
		}
		return true;
	}

	@Override
	public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		if (!modal() && cam.inside(x,y)) {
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
