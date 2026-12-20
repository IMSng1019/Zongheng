package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import zongheng.modid.Model.*;
import java.util.*;

import static zongheng.modid.Model.Action.*;
import static zongheng.modid.Model.Stage.*;
import static zongheng.modid.client.ToolScreen.*;

final class TeamPanel {
	private final Editor e;
	private final DesignPanel design;
	private String tab="",chosen="",projectKey="";
	private int segment;
	TeamPanel(Editor e) { this.e=e; design=new DesignPanel(e); }

	void design(Summary project,View saved,View view,boolean dirty) {
		design.draw(project,saved,view,dirty);
	}

	void overlay(Summary project,View saved,RouteCanvas canvas) {
		design.overlay(project,saved,canvas);
	}

	private void toggle(String next) { tab=tab.equals(next)?"":next; }

	void draw(Summary project,View view,boolean op) {
		var team=view.team();
		if (team==null || team.members().isEmpty()) return;
		String key=project.id()+"-"+project.version();
		if (!projectKey.equals(key)) {
			projectKey=key;
			tab=chosen="";
			segment=0;
		}
		if (!team.traffic().isBlank()) e.paragraph(team.traffic(),GOLD);
		if (project.stage()==OPEN) {
			if (project.mine()) e.row("邀请维修成员",()->e.input("在线玩家名","",v->e.send(INVITE,v)));
			if (project.mine() || project.invited()) e.row("智能维修 · 缺口与投影",tab.equals("修"),()->toggle("修"));
		}
		e.label("工程协作 · "+team.members().size()+" 人",TEAL);
		e.pair("成员与贡献榜",()->toggle("人"),"物资仓库",()->toggle("仓"));
		e.pair("分段承包",()->toggle("段"),"施工日志",()->toggle("记"));
		if (project.draft().points().stream().anyMatch(Point::station))
			e.row("城市与站名",tab.equals("站"),()->toggle("站"));
		switch(tab) {
			case "修" -> repair(project,team);
			case "人" -> members(project,team);
			case "仓" -> stock(project,team);
			case "段" -> sections(project,team);
			case "记" -> {
				e.label("最近 "+team.log().size()+" 条记录",TEAL);
				int start=e.pageOf("日志",team.log().size(),8);
				team.log().stream().skip(start).limit(8).forEach(s->e.paragraph(s,WHITE));
			}
			case "站" -> {
				var points=project.draft().points();
				for(int i=0;i<points.size();i++) {
					var point=points.get(i);
					if (!point.station()) continue;
					int index=i;
					String name=team.cities().getOrDefault(point.pos().asLong(),"");
					e.label(point.pos().toShortString(),MUTED);
					if (project.mine()) e.row(name.isBlank()?"设置城市或站名":name,()->
						e.input("地图站名 · 最多 24 字",name,v->e.send(TEAM,"city "+index+" "+v)));
					else e.label(name,WHITE);
				}
			}
			default -> {}
		}
	}

	private void members(Summary p,Team team) {
		e.label("贡献榜 · 净交付 / 已使用",GOLD);
		int start=e.pageOf("成员",team.members().size(),6);
		for (int i=start;i<Math.min(start+6,team.members().size());i++) {
			var member=team.members().get(i);
			e.label((i+1)+"  "+member.name()+" · "+member.role(),member.self()?TEAL:WHITE);
			e.label(member.given()+" 件 / "+member.used()+" 件",MUTED);
			if (p.mine() && !member.self() && !member.role().equals("历史")) {
				boolean chief=member.role().equals("监工");
				e.pair(chief?"改为成员":"设为监工",()->e.send(TEAM,(chief?"demote ":"promote ")+member.id()),
					"移出",()->e.confirm("移出 "+member.name()+" 并解除分包？",()->e.send(TEAM,"remove "+member.id())));
			}
		}
		e.paragraph("监工可安排分段、暂停、巡检和出维修单。只有发起人能确认施工和维修。",MUTED);
	}

	private static String item(String id) { return Registries.ITEM.get(new Identifier(id)).getName().getString(); }

	private void stock(Summary p,Team team) {
		e.label("本工程库存 · 按交料顺序消耗",TEAL);
		if (team.stock().isEmpty()) e.label("暂无库存",MUTED);
		new TreeMap<>(team.stock()).forEach((id,n)->e.label(item(id)+" × "+n,WHITE));
		if (p.stage()==READY || p.stage()==PAUSED) e.row("去物资页交料",()->e.tab(Editor.Tab.STOCK));
		if (p.stage()==OPEN) e.row("按维修清单补货",()->toggle("修"));
		if ((p.mine() || p.invited()) && !team.stock().isEmpty() &&
				(p.stage()==READY || p.stage()==PAUSED || p.stage()==OPEN))
			e.row("退回我的未用物资",()->e.confirm("转入本人可领取物资，工程可能需要补料。",()->e.send(TEAM,"withdraw")));
	}

	private void sections(Summary p,Team team) {
		var points=p.draft().points();
		if (points.size()<2) return;
		segment=Math.min(segment,points.size()-2);
		boolean available=p.stage()==READY || p.stage()==PAUSED;
		e.paragraph("承包人负责勘察和清障。各段交付后，发起人统一复核开工。",MUTED);
		e.label("已交付 "+team.contracts().stream().filter(Contract::complete).count()+" / "+team.contracts().size(),TEAL);
		e.pair("上一段",()->{
			if (segment>0) segment-=points.get(segment).branchStart()?2:1;
		},"下一段",()->{
			if (segment<points.size()-2) segment+=points.get(segment+2).branchStart()?2:1;
		});
		e.row("第 "+(segment+1)+" 段 · 定位起点",()->e.locate(points.get(segment).pos()));
		e.row("至 "+points.get(segment+1).pos().toShortString(),()->e.locate(points.get(segment+1).pos()));
		var contract=team.contracts().stream().filter(c->c.segment()==segment).findFirst().orElse(null);
		var assigned=contract==null?null:team.members().stream().filter(m->m.id().equals(contract.member())).findFirst().orElse(null);
		e.label(assigned==null?"未分包":assigned.name()+(contract.complete()?" · 已交付":" · 待准备"),GOLD);
		if (!available) { e.label("备料或暂停期间可分包",MUTED); return; }
		if (assigned!=null && assigned.self() && !contract.complete())
			e.row("提交本段",()->e.confirm("确认本段已勘察和清障？",()->e.send(TEAM,"done "+segment)));
		if (!team.supervisor()) return;
		if (assigned!=null) e.pair("撤销分包",()->e.send(TEAM,"clear "+segment),"要求复查",()->e.send(TEAM,"redo "+segment));
		for (var member:team.members()) if (!member.role().equals("历史")) {
			e.row("指派给 "+member.name(),member.id().equals(chosen),()->{
				chosen=member.id();
				e.send(TEAM,"assign "+segment+" "+member.id());
			});
		}
	}

	private void repair(Summary p,Team team) {
		e.paragraph("按已确认故障逐批检查，只补缺失的安全方块。容器、占用和机器保留现场。",MUTED);
		if (team.supervisor()) e.row("检查本批缺口",()->e.send(REPAIR,"scan"));
		var quote=team.repair();
		if (quote==null) { e.label("巡检或出单后刷新工程",GOLD); return; }
		e.label("可补建 "+quote.cells().size()+" 格 · 另有 "+quote.remaining()+" 格待查",TEAL);
		new TreeMap<>(quote.cost()).forEach((id,n)->e.label(item(id)+" × "+n+" · 库存 "+team.stock().getOrDefault(id,0),WHITE));
		if (!quote.cells().isEmpty()) {
			e.row("切换维修投影",()->e.repairProjection(quote.cells()));
			boolean free=p.mine() && e.freeMaterials();
			boolean ready=free || quote.cost().entrySet().stream().allMatch(x->team.stock().getOrDefault(x.getKey(),0)>=x.getValue());
			if (!ready) e.row("提交背包中所缺物资",()->e.confirm("仅提交本批维修所缺的普通材料？",()->e.send(REPAIR,"give "+quote.token())));
			if (ready && p.mine()) e.row("确认维修",true,()->e.confirm((free?"免耗材补建 ":"从仓库取料补建 ")+quote.cells().size()+" 格？",()->e.send(REPAIR,"fix "+quote.token())));
			int first=e.pageOf("补建",quote.cells().size(),4);
			for(var cell:quote.cells().subList(first,Math.min(first+4,quote.cells().size())))
				e.row("补建 "+cell.pos().toShortString(),()->e.locate(cell.pos()));
		}
		for (var issue:quote.manual()) {
			e.label(issue.reason(),RED);
			e.row(issue.pos().toShortString(),()->e.locate(issue.pos()));
		}
	}
}
