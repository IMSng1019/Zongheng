package zongheng.modid.client;

import zongheng.modid.Model.*;

import java.util.*;

import static zongheng.modid.Model.Action.*;
import static zongheng.modid.Model.Stage.*;
import static zongheng.modid.client.ToolScreen.*;

/** The saved project owns the design permissions. Unsaved previews are separate, disposable views. */
final class DesignPanel {
	private final Editor editor;
	private String projectId="",overlayId="",baseId="";
	private boolean sharing,branches;
	private Design last;
	private long updated;

	DesignPanel(Editor editor) { this.editor=editor; }

	static boolean shared(Summary p) {
		return p.stage()==DRAFT || p.stage()==RETURNED;
	}

	private static Design info(Summary p,View saved) {
		if (p==null || saved==null || saved.team()==null || !p.id().equals(saved.info().id())
				|| p.version()!=saved.info().version()) return null;
		return saved.team().design();
	}

	static boolean editable(Summary p,View saved) {
		var board=info(p,saved);
		return board!=null && board.mine() || p.mine() && (board==null || board.holder().isEmpty());
	}

	private static Scheme scheme(Design board,String id) {
		if (id.isEmpty() || board==null) return null;
		for (var scheme:board.schemes()) if (scheme.id().equals(id)) return scheme;
		return null;
	}

	void overlay(Summary p,View saved,RouteCanvas canvas) {
		if (p==null || !projectId.equals(p.id()) || overlayId.isEmpty() || !canvas.layers.references()) return;
		var overlay=scheme(info(p,saved),overlayId);
		if (overlay!=null) canvas.lines(overlay.draft().points(),true,List.of());
	}

	void draw(Summary p,View saved,View preview,boolean dirty) {
		var board=info(p,saved);
		if (board==null || ProjectPanel.archived(p)) return;
		if (!projectId.equals(p.id())) {
			projectId=p.id();
			sharing=!p.mine();
			branches=false;
			overlayId=baseId="";
		}
		if (last!=board) {
			last=board;
			updated=System.nanoTime();
			if (scheme(board,overlayId)==null) overlayId="";
			if (scheme(board,baseId)==null) baseId="";
		}
		if (shared(p)) {
			editor.pair(sharing?"收起协作":"协作设计",()->sharing=!sharing,
				"方案分支 "+board.schemes().size(),()->branches=!branches);
			if (!board.holder().isEmpty()) {
				long left=Math.max(0,board.remaining()-(System.nanoTime()-updated)/1_000_000);
				String status=left==0?"可能已过期，请刷新":"剩约 "+(left+59999)/60000+" 分钟";
				editor.label("编辑锁 · "+board.holder()+" · "+status,board.mine()?TEAL:GOLD);
			}
			if (!p.mine() && board.mine() && dirty)
				editor.row("保存协作主稿并释放锁",true,()->editor.confirm(
					"保存为新草稿版本？送审由发起人完成",()->editor.send(SAVE,board.lease())));
			if (sharing) access(p,board,dirty);
		} else if (p.mine()) {
			editor.row("方案分支 · "+board.schemes().size()+" / 8",branches,()->branches=!branches);
		}
		if (branches) alternatives(p,board,preview);
		else if (!overlayId.isEmpty())
			editor.row("关闭方案对照",true,()->overlayId="");
	}

	private void access(Summary p,Design board,boolean dirty) {
		if (board.holder().isEmpty() || board.mine())
			editor.row(board.mine()?"续期至 10 分钟":"取得编辑锁 · 10 分钟",()->editor.send(DESIGN,"take"));
		if (board.mine() || p.mine() && !board.holder().isEmpty())
			editor.row(board.mine()?"释放编辑锁":"收回编辑锁",()->editor.confirm(
				board.mine()?"释放后保留本机改动，对方可以接手":"收回后，对方的本机修改将无法直接保存",
				()->editor.send(DESIGN,"release "+board.lease())));
		editor.pair("刷新锁与方案",()->editor.send(DESIGN,"status"),"重读主稿",()->editor.open(p));
		if (p.mine()) {
			editor.row("邀请在线设计者",()->editor.input("在线玩家名 · 可读方案和修改主稿","",value->
				editor.send(DESIGN,"invite "+value.strip())));
			for (var member:board.editors().entrySet())
				editor.row("撤回授权 · "+member.getValue(),()->editor.confirm(
					"撤回 "+member.getValue()+" 的设计权限和编辑锁？",()->editor.send(DESIGN,"revoke "+member.getKey())));
			editor.paragraph("授权覆盖本工程草稿和方案分支。保存草稿保留授权，送审后解除。设计权限不含施工或交料。",MUTED);
		} else {
			editor.paragraph("先取得编辑锁，再修改线路并保存主稿。保存或超时后其他人可接手。新版本请重读主稿。",MUTED);
		}
		if (dirty) editor.paragraph("未保存时可刷新锁与方案，重读主稿会请求确认。",GOLD);
	}

	private void alternatives(Summary p,Design board,View preview) {
		editor.label("方案分支 · "+board.schemes().size()+" / 8",TEAL);
		if (editor.editing() && board.schemes().size()<8)
			editor.row("保存当前设计为分支",()->editor.input("方案名 · 最多 24 字","",title->{
				String lease=board.lease().isEmpty()?"-":board.lease();
				editor.perform(new Request(DESIGN,p.id(),p.version(),editor.draft(),"branch "+lease+" "+title.strip(),Map.of(),List.of()));
			}));
		editor.row("刷新方案列表",()->editor.send(DESIGN,"status"));
		editor.paragraph("仅留存设计和当时的试算结果。切换方案后重新勘察，保存主稿前可撤销。",MUTED);
		if (board.schemes().isEmpty()) return;
		Scheme base=scheme(board,baseId);
		var data=base==null?editor.draft():base.draft();
		Long cost=base==null?null:base.materials();
		if (base==null && preview!=null && data.equals(preview.info().draft()))
			cost=preview.need().values().stream().mapToLong(Integer::longValue).sum();
		editor.row(base==null?"基准 · 当前编辑":"基准 · "+base.name()+"  ×",base!=null,()->baseId="");
		String overlay=overlayId;
		if (!overlay.isEmpty()) editor.row("关闭红色对照线",true,()->overlayId="");
		int start=editor.pageOf("分支方案",board.schemes().size(),3);
		for (var item:board.schemes().subList(start,Math.min(start+3,board.schemes().size()))) {
			var draft=item.draft();
			editor.label(item.name()+" · v"+item.version()+" · "+item.author(),TEAL);
			int n=length(draft);
			editor.label("里程 "+n+" 格 "+delta(n-length(data)),WHITE);
			editor.label("材料 "+item.materials()+" 件 "+(cost==null?"":delta(item.materials()-cost)),WHITE);
			editor.label("站点 "+stations(draft)+" "+delta(stations(draft)-stations(data))+
				" · 控制点 "+draft.points().size(),MUTED);
			editor.label("阻碍 "+item.blocked()+" · 待查 "+item.unknown()+" · 规划错误 "+item.errors(),
				item.errors()==0?MUTED:RED);
			editor.pair("设为基准",()->baseId=item.id(),
				overlay.equals(item.id())?"取消对照":"红线对照",()->overlayId=overlay.equals(item.id())?"":item.id());
			if (editor.editing()) editor.row("切换至 "+item.name(),()->editor.confirm(
				"载入此设计并重新试算？主稿尚不会改变",()->{
					overlayId=baseId="";
					editor.applyDraft(draft);
					editor.tab(Editor.Tab.ROUTE);
				}));
			if (p.mine()) editor.row("删除此分支",()->editor.confirm("永久删除方案「"+item.name()+"」？",
				()->editor.send(DESIGN,"delete "+item.id())));
		}
	}

	static int length(Draft draft) {
		int n=0;
		var points=draft.points();
		for (int i=1;i<points.size();i++) if (!points.get(i).branchStart())
			n+=RouteDraft.length(points.get(i-1),points.get(i));
		return n;
	}

	private static long stations(Draft draft) { return draft.points().stream().filter(Point::station).count(); }

	private static String delta(long value) {
		return value==0?"(持平)":value>0?"(+"+value+")":"("+value+")";
	}
}
