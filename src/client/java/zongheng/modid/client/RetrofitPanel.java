package zongheng.modid.client;

import zongheng.modid.Model.*;
import java.util.*;

import static zongheng.modid.client.ToolScreen.*;

/** The editable extent belongs to the working design. Only a commissioned replacement can free old cells. */
final class RetrofitPanel {
	private final Editor editor;
	private String key="";
	private RemovalPage page;
	private boolean visible,onlyMatching;
	private long until;

	RetrofitPanel(Editor editor) { this.editor=editor; }

	private static String id(Summary p) { return p.id()+"/"+p.version()+"/"+p.stage(); }

	void received(Summary project,View result,Request request) {
		if (project==null || !project.mine() || result.removal()==null || !project.id().equals(request.id())
				|| project.version()!=request.version() || !id(project).equals(id(result.info()))) return;
		page=result.removal();
		key=id(project);
		until=System.nanoTime()+60_000_000_000L;
		visible=true;
	}

	void draw(Summary project,RouteDraft edit,boolean dirty) {
		if (!key.equals(id(project))) {
			page=null;
			visible=false;
			key=id(project);
		}
		if (project.stage()==Stage.OPEN && editor.editing()) {
			if (editor.layers.isolated()) editor.row("结束局部查看 · 恢复全线",true,editor.layers::leaveLocal);
			else editor.pair("改造选段",()->selected(edit),"指定改造范围",()->editor.input(
				"两个控制点编号 · 例如 2 5","",value->{
					var points=value.strip().split("[,，\\s]+");
					if (points.length!=2) throw new IllegalArgumentException("请输入两个控制点编号");
					enter(edit,Integer.parseInt(points[0])-1,Integer.parseInt(points[1])-1);
				}));
		}
		if (dirty) return;
		editor.row(project.stage()==Stage.RETIRED?"停用路线 · 人工回收":"旧线回收 · 仅已替代版本",visible,()->{
			if (visible) visible=false;
			else request(0);
		});
		if (!visible || page==null) return;
		editor.label("原 v"+page.sourceVersion()+" · 共 "+page.total()+" 格",TEAL);
		if (page.total()==0) {
			editor.label("没有撤出的实体方块",MUTED);
			return;
		}
		int start=page.offset(),next=start+page.entries().size();
		editor.label("本批 "+(start+1)+"–"+next,TEAL);
		if (page.total()>page.batchSize()) {
			int last=((page.total()-1)/page.batchSize())*page.batchSize();
			editor.pair("上一批",()->request(start>0?Math.max(0,start-page.batchSize()):last),
				"下一批",()->request(next<page.total()?next:0));
			editor.row("跳至清单序号",()->editor.input("回收清单位置 · 1–"+page.total(),"",s->{
				int n=Integer.parseInt(s);
				if (n<1 || n>page.total()) throw new IllegalArgumentException("回收位置超出清单");
				request((n-1)/page.batchSize()*page.batchSize());
			}));
		}
		boolean expired=System.nanoTime()>=until;
		editor.pair("复核本批",()->request(start),onlyMatching?"显示全部":"仅看匹配",()->onlyMatching=!onlyMatching);
		var matches=page.entries().stream().filter(Removal::matching).map(Removal::old).toList();
		long absent=page.entries().stream().filter(Removal::absent).count();
		editor.label("匹配 "+matches.size()+" · 已空 "+absent+" · 暂缓 "+(page.entries().size()-absent-matches.size()),GOLD);
		if (expired) editor.label("现场记录已过期，请复核",RED);
		else if (!matches.isEmpty()) editor.row("红框投影 · 本批匹配位置",true,()->{
			if (System.nanoTime()>=until) { editor.toast("请先复核本批"); return; }
			editor.repairProjection(matches,until);
		});
		editor.paragraph("原图匹配不证明归属。先停驶、查清支撑和拆除权限，再手动回收。物品按游戏实际掉落，不计入仓库。",GOLD);
		var rows=onlyMatching?page.entries().stream().filter(Removal::matching).toList():page.entries();
		int first=editor.pageOf("回收明细",rows.size(),6);
		for (var row:rows.subList(first,Math.min(first+6,rows.size()))) {
			var cell=row.old();
			String status=row.absent()?"已空":row.matching()?"匹配 · 核对后手拆":row.hold();
			editor.label(cell.state().getBlock().getName().getString()+" · "+status,row.matching()?WHITE:MUTED);
			editor.row("定位 "+cell.pos().toShortString(),()->editor.locate(cell.pos()));
		}
	}

	private void request(int offset) { editor.send(Action.SALVAGE,Integer.toString(offset)); }

	private void selected(RouteDraft edit) {
		try {
			if (edit.size()==1 && edit.segment) enter(edit,edit.selected,edit.selected+1);
			else if (edit.size()>1 && edit.continuous()) enter(edit,edit.first(),edit.last());
			else throw new IllegalArgumentException("请先选择一段线或同一条线路上的连续控制点");
		} catch (IllegalArgumentException bad) { editor.toast(bad.getMessage()); }
	}

	private void enter(RouteDraft edit,int a,int b) {
		int first=Math.min(a,b),last=Math.max(a,b);
		if (first<0 || first==last || last>=edit.points.size()) throw new IllegalArgumentException("请指定两个不同的已有控制点");
		for (int i=first;i<=last;i++) {
			if (editor.layers.locked(i)) throw new IllegalArgumentException("请先显示并解锁改造范围");
			if (i>first && edit.points.get(i).branchStart()) throw new IllegalArgumentException("改造范围不能跨越支线");
		}
		edit.select(first,false);
		for (int i=first+1;i<=last;i++) edit.toggle(i);
		editor.isolateRange(first,last);
		editor.toast("局部改造 · 锁定两端，请插点改线。按 / 回到全线，仍需审批验收");
	}
}
