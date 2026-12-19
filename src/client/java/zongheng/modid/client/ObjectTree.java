package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static zongheng.modid.client.ToolScreen.*;

/** Local display order never changes construction order or branch anchors. */
final class ObjectTree {
	private final List<Integer> order=new ArrayList<>();
	private final Set<Integer> folded=new HashSet<>();
	private final Set<Integer> details=new HashSet<>();
	private View source;
	private CompletableFuture<ObjectSummary> summary;
	private final Map<Integer,Integer> rows=new LinkedHashMap<>();
	private int dragging=-1;
	private final int[] palette={0xff6ce5cb,0xff78afff,0xfff5bb59,0xfff7838d,0xffc99aff,0xffaced87};
	private String filter="";
	private long clicked;
	private int last=-1;

	void reset() {
		order.clear();
		folded.clear();
		details.clear();
		source=null;
		summary=null;
		dragging=last=-1;
		filter="";
	}

	private int at(double y) {
		for (var r:rows.entrySet()) if (y>=r.getValue() && y<r.getValue()+19) return r.getKey();
		return -1;
	}

	boolean press(Editor e,double x,double y) {
		if (x<e.mapW+6 || x>=e.mapW+22 || y<e.listStart() || y>=e.height-FOOT) return false;
		dragging=at(y);
		return dragging>=0;
	}

	boolean moving() { return dragging>=0; }

	void release(double y) {
		int target=at(y);
		if (dragging>=0 && target>=0 && dragging!=target) {
			int index=order.indexOf(target);
			order.remove(Integer.valueOf(dragging));
			order.add(index,dragging);
		}
		dragging=-1;
	}

	private void pick(Editor e,int start,int last,int strand) {
		if (e.layers.hidden(start)) e.layers.toggleHidden(start);
		if (e.layers.isolated()) e.layers.leaveLocal();
		if (!e.hasControlDown()) e.edit.selectBranch(start);
		else {
			boolean all=true;
			for (int j=start;j<=last;j++) all&=e.edit.includes(j);
			for (int j=start;j<=last;j++) if (e.edit.includes(j)==all) e.edit.toggle(j);
		}
		long now=System.currentTimeMillis();
		if (this.last==strand && now-clicked<400) e.focusSelection();
		else if (!folded.add(strand)) folded.remove(strand);
		this.last=strand;
		clicked=now;
	}

	private ObjectSummary estimates(Editor e,View view) {
		if (view!=source) {
			source=view;
			summary=view==null || view.plan()==null?null:CompletableFuture.supplyAsync(()->ObjectSummary.build(view));
		}
		if (summary==null) return null;
		try {
			var value=summary.getNow(null);
			if (value==null) e.label("正在汇总各线用料…",MUTED);
			else if (value.unassigned()>0) e.label("未能归属 "+value.unassigned()+" 件",GOLD);
			return value;
		} catch (CompletionException unavailable) {
			e.label("分线估算不可用，请看物资页",GOLD);
			return null;
		}
	}

	private void amounts(Editor e,int strand,ObjectSummary.Line line) {
		boolean expanded=details.contains(strand);
		e.row((expanded?"− ":"+ ")+"估 "+line.cost()+" 件 · "+line.complete()+"/"+line.total()+" 格",expanded,
			()->{if (!details.add(strand)) details.remove(strand);});
		if (line.complete()>0) e.progress(line.complete(),line.total());
		if (!expanded) return;
		e.label("阻挡 "+line.blocked()+" · 待勘察 "+line.unknown()+" 格",GOLD);
		e.paragraph("按模板来源和邻近中心线分摊，进度含净空与保留格。交料请以物资页为准。",MUTED);
		int page=e.pageOf("分线用料 "+(strand+1),line.items().size(),8);
		for (var entry:line.items().entrySet().stream().skip(page).limit(8).toList()) {
			String item=Registries.ITEM.get(new Identifier(entry.getKey())).getName().getString();
			e.label(item+" × "+entry.getValue(),WHITE);
		}
	}

	private void heading(Editor e,int strand,String name,boolean selected,int start,int end) {
		int y=e.rowPosition();
		rows.put(strand,y);
		// Leave a separate, fixed-width grip. Long names never render beneath it.
		e.row("",selected,()->pick(e,start,end,strand));
		if (y<e.listStart()-18 || y>=e.height-FOOT) return;
		e.g.fill(e.mapW+7,y+1,e.mapW+23,y+17,dragging==strand?TEAL:INK);
		for (int i=0;i<3;i++) e.g.fill(e.mapW+10,y+5+i*3,e.mapW+20,y+6+i*3,dragging==strand?INK:e.layers.color(start));
		if (dragging>=0 && at(e.my)==strand) e.g.fill(e.mapW+6,y,e.mapW+e.sideW-8,y+2,TEAL);
		e.text(e.shorten(name,e.sideW-36),e.mapW+27,y+5,selected?0xffcaffef:WHITE);
		if (e.my>=y && e.my<y+18 && e.mx>=e.mapW+6) e.hint=e.mx<e.mapW+23?"按住拖动调整显示顺序":name;
	}

	void draw(Editor e,MapCamera cam,View view,Map<BlockPos,String> junctions,Rulers rulers) {
		var edit=e.edit;
		var layers=e.layers;
		e.pair(filter.isEmpty()?"查找对象":"过滤 · "+filter,()->e.input("线路、站名、路口、桥、隧道、坡道或点编号",filter,s->filter=s),
			"显示全部",()->{filter="";folded.clear();layers.showAll();});
		var starts=new ArrayList<Integer>();
		for (int i=0;i<edit.points.size();i++) if (i==0 || edit.points.get(i).branchStart()) starts.add(i);
		order.removeIf(i->i>=starts.size());
		for (int i=0;i<starts.size();i++) if (!order.contains(i)) order.add(i);
		rows.clear();
		if (view!=null) {
			long need=view.need().values().stream().mapToLong(Integer::longValue).sum();
			e.label("全线 "+need+" 件 · "+view.info().completed()+"/"+view.info().total()+" 格",GOLD);
		}
		var estimate=estimates(e,view);
		e.label("拖动左侧排序 · 双击定位",MUTED);
		for (int n:order) {
			int start=starts.get(n),end=(n+1<starts.size()?starts.get(n+1):edit.points.size())-1;
			String name=layers.label(start);
			int length=0;
			var nodes=new LinkedHashMap<Integer,String>();
			boolean matches=name.contains(filter);
			for (int j=start;j<=end;j++) {
				Point p=edit.points.get(j);
				if (j>start) length+=RouteDraft.length(edit.points.get(j-1),p);
				String station=view!=null && view.team()!=null && view.team().cities()!=null?view.team().cities().get(p.pos().asLong()):null;
				String label=p.station()?"车站 · "+Objects.requireNonNullElse(station,"点 "+(j+1)):
					junctions.containsKey(p.pos()) || !p.junction().isBlank()?"路口 · "+junctions.getOrDefault(p.pos(),p.junction()):"点 "+(j+1);
				if ((matches || label.contains(filter)) && (!filter.isEmpty() || p.station() || label.startsWith("路口") || j==start || j==end))
					nodes.put(j,label);
			}
			var tally=estimate!=null && n<estimate.lines().size()?estimate.lines().get(n):null;
			var structures=tally==null?List.<ObjectSummary.Structure>of():tally.structures();
			if (!matches) structures=structures.stream().filter(s->s.label().contains(filter) ||
				s.kind().equals("路口") && junctions.getOrDefault(s.position(),"").contains(filter)).toList();
			if (!matches && nodes.isEmpty() && structures.isEmpty()) continue;
			boolean open=!folded.contains(n) || !filter.isEmpty();
			boolean selected=edit.selected>=start && edit.selected<=end;
			heading(e,n,(open?"− ":"+ ")+name+" · "+length+" 格",selected,start,end);
			if (!open) continue;
			if (tally!=null) amounts(e,n,tally);
			e.pair(layers.hidden(start)?"显示":"隐藏",()->layers.toggleHidden(start),
				layers.fixed(start)?"解锁":"锁定",()->layers.toggleLock(start));
			if (e.editing() && !layers.locked(start)) e.pair("改名",()->e.input("线路名 · 留空恢复默认",name,
				s->e.change(()->layers.customize(start,s,layers.color(start)))),"换色",()->e.change(()->{
					int next=0;
					for (int i=0;i<palette.length;i++) if (palette[i]==layers.color(start)) next=(i+1)%palette.length;
					layers.customize(start,name,palette[next]);
				}));
			int page=e.pageOf("构筑物 "+(n+1),structures.size(),6);
			for (var item:structures.subList(page,Math.min(structures.size(),page+6))) {
				String title=item.label();
				if (item.kind().equals("路口")) title+=" "+junctions.getOrDefault(item.position(),"");
				e.row(title+" · Y "+item.position().getY(),edit.segment && edit.selected==item.leg(),()->{
					if (layers.isolated()) layers.leaveLocal();
					if (layers.hidden(start)) layers.toggleHidden(start);
					edit.select(item.leg(),true);
					e.locate(item.position());
				});
			}
			for (var node:nodes.entrySet()) {
				int i=node.getKey();
				var pos=edit.points.get(i).pos();
				e.row("  "+node.getValue()+" · Y "+pos.getY(),edit.includes(i),()->{
					if (layers.hidden(i)) layers.toggleHidden(i);
					if (e.hasControlDown()) edit.toggle(i); else edit.select(i,false);
					e.locate(pos);
				});
			}
		}
		if (view!=null) {
			var issues=view.plan().issues();
			e.label("检查 · "+issues.size()+" 项",issues.isEmpty()?TEAL:GOLD);
			for (var issue:issues.stream().filter(i->i.pos()!=null && i.reason().contains(filter)).limit(12).toList())
				e.row(issue.reason(),()->e.locate(issue.pos()));
		}
		if (rulers.size()>0) rulers.rows(e);
		layers.modeling.guideRows(e,cam,rulers);
	}
}
