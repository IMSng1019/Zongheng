package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;

import static zongheng.modid.Model.Action.*;
import static zongheng.modid.client.Editor.Compare;
import static zongheng.modid.client.Editor.Tab;
import static zongheng.modid.client.ToolScreen.*;

/** Version information and allowed actions for the management and materials tabs. */
final class ProjectPanel {
	private final Editor screen;
	private record Difference(BlockPos pos,String detail) {}
	private final List<Difference> configurations=new ArrayList<>();
	private final RetrofitPanel retrofit;

	ProjectPanel(Editor screen) { this.screen=screen; retrofit=new RetrofitPanel(screen); }

	void salvage(Summary project,View result,Request sent) { retrofit.received(project,result,sent); }

	void configurationChanges(View source) {
		configurations.clear();
		if (source==null || source.before()==null || source.beforeCells()==null || source.beforeCells().isEmpty()) return;
		var previous=new HashSet<>(source.beforeFilters());
		for (Filter f:source.plan().filters()) if(!previous.remove(f)) {
			configurations.add(new Difference(f.pos(),"新增装填 "+f.label()));
		}
		for (Filter f:previous) configurations.add(new Difference(f.pos(),"撤出装填 "+f.label()));
		for (var entry:source.beforeStops().entrySet()) {
			var now=source.plan().stationStops().getOrDefault(entry.getKey(),List.of());
			for (BlockPos p:entry.getValue()) if (!now.contains(p)) configurations.add(new Difference(p,"撤出停靠"));
		}
		for (var entry:source.plan().stationStops().entrySet()) {
			var was=source.beforeStops().getOrDefault(entry.getKey(),List.of());
			for (BlockPos p:entry.getValue()) if (!was.contains(p)) configurations.add(new Difference(p,"新增停靠"));
		}
	}

	static String stage(Stage stage) {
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

	void work(Summary project,View view,Compare compare,boolean op,boolean dirty,RouteDraft edit,String presetName) {
		screen.label((project==null?"新工程":stage(project.stage()))+(project==null?"":" · v"+project.version()),TEAL);
		screen.paragraph(edit.route+" · "+presetName+" · "+Editor.gaugeName(edit.gauge),WHITE);
		if (project!=null) {
			screen.label("发起人 "+project.owner(),MUTED);
			screen.label("施工 "+project.completed()+" / "+project.total(),TEAL);
			screen.progress(project.completed(),project.total());
			screen.paragraph("ATP · "+project.atp(),MUTED);
			if (!project.note().isBlank()) screen.paragraph(project.note(),GOLD);
		}
		boolean supervisor=view!=null && view.team()!=null && view.team().supervisor();
		if (view!=null && project!=null && project.operatingVersion()>0 && !dirty && compare==Compare.CURRENT &&
				(project.mine() || op || supervisor)) {
			screen.pair("巡检 v"+project.operatingVersion(),()->screen.send(AUDIT),"定位故障",()->screen.tab(Tab.CHECKS));
		}
		if (view!=null && !configurations.isEmpty()) {
			screen.label("设备配置变更 "+configurations.size(),GOLD);
			int start=screen.pageOf("变化",configurations.size(),4);
			for(var change:configurations.subList(start,Math.min(start+4,configurations.size()))) {
				screen.label(change.detail(),WHITE);
				screen.row(change.pos().toShortString(),()->screen.locate(change.pos()));
			}
		}
		if (compare!=Compare.CURRENT) {
			screen.paragraph(screen.target()+" · 对照期间仅可查看",GOLD);
			screen.row("返回当前版",true,()->screen.compare(Compare.CURRENT));
			screen.pair("上一版",()->screen.compare(Compare.BEFORE),"逐格差异",()->screen.compare(Compare.CHANGES));
			return;
		}
		if (project==null || project.mine() && screen.editing() && (dirty || project.stage()==Stage.DRAFT || project.stage()==Stage.RETURNED)) {
			if (project!=null && project.stage()!=Stage.DRAFT && project.stage()!=Stage.RETURNED)
				screen.row("另存改线版本",() -> screen.confirm("保存当前改线方案？",() -> screen.send(SAVE)));
			else screen.row("保存草稿",() -> screen.send(SAVE));
			screen.row(op?"免审批提交":"提交审批",true,() -> screen.confirm(screen.target()+" · 确认提交？",() -> screen.send(SUBMIT)));
		}
		if (project==null) return;
		if (project.mine() && (project.stage()==Stage.OPEN || project.stage()==Stage.RETIRED))
			retrofit.draw(project,edit,dirty);
		if (view!=null && view.before()!=null) {
			if (view.beforeCells()==null || view.beforeCells().isEmpty()) screen.label("点选后读取旧版及设备变动",MUTED);
			screen.pair("上一版",()->screen.compare(Compare.BEFORE),"逐格差异",()->screen.compare(Compare.CHANGES));
			screen.label("原线路 "+screen.previousName()+" · "+view.before().points().size()+" 点",RED);
			screen.label("占地含净空 +"+view.added()+" / -"+view.released(),GOLD);
			var previous=view.before().points();
			int start=screen.pageOf("旧点",previous.size(),4);
			for (Point p:previous.subList(start,Math.min(start+4,previous.size()))) screen.row(p.pos().toShortString(),() -> screen.locate(p.pos()));
			screen.row("查看材料差额",() -> screen.tab(Tab.STOCK));
		}
		if (archived(project)) {
			screen.label("归档只读 · 保留结算记录",GOLD);
			screen.row("查看用料",()->screen.tab(Tab.STOCK));
			return;
		}
		Stage s=project.stage();
		boolean owner=project.mine();
		if (s==Stage.REVIEW && op) {
			screen.row(dirty?"批准修改版":"批准原方案",true,() -> screen.input(screen.target()+" · 审批意见（可空）","",v -> screen.send(dirty?AMEND:APPROVE,v)));
			screen.pair("打回",() -> screen.input("修改建议","",v -> screen.send(RETURN,v)),"拒绝",() -> screen.input("拒绝原因","",v -> screen.send(REJECT,v)));
		}
		if (dirty) {
			screen.row("放弃编辑",() -> screen.leaveDraft(() -> screen.send(GET)));
			return;
		}
		if (owner && s==Stage.WAITING) screen.row("确认改线版本",true,() -> screen.confirm(screen.target()+" · 接受路线及材料变化？",() -> screen.send(ACCEPT)));
		if (supervisor && !owner && !op) {
			if (s==Stage.READY || s==Stage.PAUSED) screen.row("复核清障与用料",() -> screen.send(CHECK));
			if (s==Stage.BUILDING || s==Stage.BUILT) screen.row("暂停施工",() -> screen.send(PAUSE));
		}
		if (owner || op) {
			if (s==Stage.READY || s==Stage.PAUSED) {
				screen.row("复核清障与用料",() -> screen.send(CHECK));
				if (owner) {
					screen.row("邀请贡献者",() -> screen.input("在线玩家名","",v -> screen.send(INVITE,v)));
					if (screen.freeMaterials()) screen.paragraph("创造 OP 免耗材。仍需清障和复核。",TEAL);
					screen.row(s==Stage.READY?"确认开工":"复核续建",true,() -> screen.confirm(screen.target()+
						(screen.freeMaterials()?" · 免耗材施工？":" · 按锁定版本施工？"),() -> screen.send(START)));
				}
			}
			if (s==Stage.BUILDING || s==Stage.BUILT) screen.row("暂停施工",() -> screen.send(PAUSE));
			if (s==Stage.LOADED) screen.row("试车验收",() -> screen.confirm("已实测通行与回牌，确认通车？",() -> screen.send(VERIFY)));
			if (s==Stage.LOADED && project.operatingVersion()>0) {
				screen.row("放弃改线 · 恢复 v"+project.operatingVersion(),()->screen.confirm(
					"放弃新版并继续运营 v"+project.operatingVersion()+"？已放方块保留",()->screen.send(RETIRE)));
			} else if (s==Stage.OPEN || s==Stage.LOADED) screen.row("停用道路",() -> screen.confirm("撤下线路及自有 ATP 记录？",() -> screen.send(RETIRE)));
			if (EnumSet.of(Stage.DRAFT,Stage.READY,Stage.REVIEW,Stage.RETURNED,Stage.WAITING,Stage.PAUSED,Stage.BUILDING).contains(s))
				screen.row("取消工程",() -> screen.confirm("终止工程并退回未用物资？",() -> screen.send(CANCEL)));
		}
		screen.row("刷新工程进度",() -> screen.send(GET));
		if (view!=null && (s==Stage.OPEN || s==Stage.LOADED)) {
			Set<String> labels=new LinkedHashSet<>();
			for (Filter f:view.plan().filters()) labels.add(f.label());
			if (!labels.isEmpty()) screen.label(screen.freeMaterials()?"创造 OP 免费制作行车牌":"一张普通命名牌换一张",GOLD);
			for (String label:labels) screen.row("制作 "+label,() -> screen.send(TAG,label));
		}
	}

	private String item(String id) {
		return Registries.ITEM.get(new Identifier(id)).getName().getString();
	}

	void extensionRows(View view) {
		if (view.plan().extensionCost().isEmpty()) return;
		screen.label("建议接岸 · 合计差额",GOLD);
		for (var entry:view.plan().extensionCost().entrySet()) {
			int n=entry.getValue();
			screen.label(item(entry.getKey())+" "+(n>0?"+":"")+n,n>0?GOLD:Blueprint.KEEP);
		}
	}

	static boolean archived(Summary project) {
		return project!=null && (project.stage()==Stage.REJECTED || project.stage()==Stage.CANCELLED);
	}

	void stock(Summary project,View view,Compare compare,boolean dirty,Reply catalog) {
		if (compare==Compare.CURRENT && catalog!=null && catalog.refunds()!=null && !catalog.refunds().isEmpty()) {
			screen.row("领取未用物资",true,() -> screen.send(CLAIM));
			catalog.refunds().forEach((key,n) -> screen.label(item(key)+" × "+n,GOLD));
		}
		if (view==null) {
			screen.paragraph("规划路线后查看材料预算。审批生效后，发起人和受邀玩家可分批交料。",MUTED);
			return;
		}
		boolean free=screen.freeMaterials() && (project==null || project.mine());
		boolean canGive=!free && compare==Compare.CURRENT && !dirty && project!=null && (project.mine() || project.invited())
			&& (project.stage()==Stage.READY || project.stage()==Stage.PAUSED);
		screen.label(canGive?"复核清单":"工程用料",TEAL);
		if (free) screen.paragraph("创造 OP 免耗材，以下为预算。已交余料按原贡献者退回。",TEAL);
		extensionRows(view);
		if (canGive) {
			screen.row("提交背包所有欠料",true,() -> screen.confirm(screen.target()+" · 按缺口提交背包物资？",() -> screen.send(GIVE)));
			screen.label("点物品可指定交料数",MUTED);
		}
		Set<String> ids=new TreeSet<>(view.need().keySet());
		ids.addAll(view.previous().keySet());
		ids.addAll(view.given().keySet());
		for (String id:ids) {
			int n=view.need().getOrDefault(id,0), given=view.given().getOrDefault(id,0), lack=Math.max(0,n-given);
			int delta=n-view.previous().getOrDefault(id,0);
			String s=item(id)+" × "+n;
			if (canGive && lack>0) screen.row(s,() -> screen.input(screen.target()+" · 交付 "+item(id)+" ≤ "+lack,""+lack,v -> screen.send(GIVE,id+" "+Integer.parseInt(v))));
			else screen.label(s,lack==0?Blueprint.KEEP:WHITE);
			screen.label("已交 "+given+(free?" · 免交":" · 缺 "+lack),MUTED);
			screen.label("本人 "+view.mine().getOrDefault(id,0)+(view.previous().isEmpty()?"":" · 差额 "+(delta>0?"+":"")+delta),GOLD);
		}
	}

}
