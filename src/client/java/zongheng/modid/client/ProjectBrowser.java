package zongheng.modid.client;

import zongheng.modid.Model.*;
import java.util.*;

import static zongheng.modid.Model.Action.*;
import static zongheng.modid.client.ToolScreen.*;

/** The archive page is independent from the live catalog returned by ordinary actions. */
final class ProjectBrowser {
	private final Editor screen;
	private List<Summary> archives;
	private int archivePage, livePage;
	private boolean liveMore, archiveMore;
	private boolean checkpoints;

	ProjectBrowser(Editor screen) { this.screen=screen; }

	boolean live() { return archives==null; }
	void exitArchive() { archives=null; }
	int livePage() { return livePage; }
	void livePage(String number,boolean more) {
		livePage=number.isEmpty()?0:Integer.parseInt(number);
		liveMore=more;
	}

	void receive(Reply reply,int page) {
		archiveMore=reply.more();
		archives=Objects.requireNonNullElse(reply.projects(),List.of());
		archivePage=page;
		screen.scroll=0;
		if (reply.message()!=null && !reply.message().isBlank()) screen.toast(reply.message());
	}

	void draw(Summary project,Reply catalog,LocalDrafts backups) {
		screen.pair("新工程",()->screen.leaveDraft(screen::newProject),"刷新",()->{ if (archives==null) screen.refresh(); else archives(archivePage); });
		if (archives!=null) {
			screen.pair("返回当前工程",()->{ archives=null; screen.scroll=0; screen.refresh(); },"归档 · 第 "+(archivePage+1)+" 页",()->archives(archivePage));
			screen.pair("上一页",()->archives(Math.max(0,archivePage-1)),"下一页",()->{
				if (archiveMore) archives(archivePage+1);
				else screen.toast("已是最后一页");
			});
			if (archives.isEmpty()) screen.label("本页没有可见归档",MUTED);
			projectRows(project,archives);
			return;
		}
		screen.pair("全服路网",screen::openMap,"工程归档",()->archives(0));
		screen.pair("创建恢复点",()->{
			if (backups.checkpoint(project,screen.draft())) screen.toast("已在本机保存恢复点");
		},checkpoints?"收起恢复点":"历史恢复点",()->checkpoints=!checkpoints);
		if (checkpoints) {
			var history=backups.history();
			screen.label("本维度最近 "+history.size()+" / 12 份",GOLD);
			for (var item:history) {
				screen.label(String.format("%1$tm-%1$td %1$tR",item.time())+" · "+item.draft().title(),WHITE);
				screen.pair("载入当前稿",()->screen.confirm("用恢复点替换本地设计？可撤销",()->screen.applyDraft(item.draft())),
					"新工程",()->screen.leaveDraft(()->{ screen.newProject(); screen.applyDraft(item.draft()); }));
			}
		}
		var copies=backups.available();
		if (!copies.isEmpty()) {
			screen.label("本地恢复 · "+copies.size()+" 份",GOLD);
			int start=screen.pageOf("草稿",copies.size(),4);
			for (var copy:copies.subList(start,Math.min(start+4,copies.size()))) {
				screen.label(copy.draft().title()+" · "+String.format("%1$tm-%1$td %1$tR",copy.time()),WHITE);
				if (!copy.project().isEmpty()) screen.row("恢复原工程 v"+copy.version(),()->screen.leaveDraft(()->{
					screen.restoreSaved(copy);
				}));
				screen.pair("恢复为新稿",()->screen.leaveDraft(()->{ screen.newProject(); screen.recover(copy); }),
					"删除备份",()->screen.confirm("删除此本地备份？",()->backups.delete(copy.slot())));
			}
		}
		if (catalog==null || catalog.projects()==null) return;
		screen.label("可见工程 · 第 "+(livePage+1)+" 页",TEAL);
		if (livePage>0 || liveMore) screen.pair("上一页",()->screen.send(LIST,Integer.toString(Math.max(0,livePage-1))),
			"下一页",()->{
				if (liveMore) screen.send(LIST,Integer.toString(livePage+1));
				else screen.toast("已是最后一页");
			});
		projectRows(project,catalog.projects().subList(0,Math.min(20,catalog.projects().size())));
	}

	private void archives(int page) {
		screen.perform(new Request(ARCHIVES,"",0,null,Integer.toString(page),Map.of(),List.of()));
	}

	private void projectRows(Summary project,List<Summary> projects) {
		for (var info:projects) {
			screen.label(ProjectPanel.stage(info.stage())+" · "+info.owner(),info.mine()?GOLD:MUTED);
			screen.row(info.draft().title()+" v"+info.version(),project!=null && info.id().equals(project.id()) && info.version()==project.version(),() -> {
				screen.open(info);
			});
		}
	}
}
