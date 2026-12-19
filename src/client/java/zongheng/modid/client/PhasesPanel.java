package zongheng.modid.client;

import zongheng.modid.Model.*;
import static zongheng.modid.client.ToolScreen.*;

final class PhasesPanel {
	static void rows(Editor editor,Summary p, View saved,boolean dirty) {
		if (p==null || !p.mine() || saved==null || saved.team()==null || ProjectPanel.archived(p)) return;
		var phases=saved.team().phases();
		if (phases==null) {
			if (!dirty && p.operatingVersion()==0 && (p.stage()==Stage.DRAFT || p.stage()==Stage.RETURNED)
				&& p.draft().points().size()>=3)
				editor.row("分期施工 · 选择各期终点",()->editor.input("输入各期末点编号，空格分隔。末点自动追加","",s->{
					if (s.isBlank()) throw new IllegalArgumentException("请填写控制点编号");
					editor.send(Action.TEAM,"phases "+s);
				}));
			return;
		}
		int i=phases.index(p.draft()),n=phases.ends().size();
		boolean initial=(p.stage()==Stage.DRAFT || p.stage()==Stage.RETURNED) && p.operatingVersion()==0 && phases.full().equals(p.draft());
		int next=initial?0:p.stage()==Stage.OPEN?i+1:i;
		editor.label("分期施工 · "+(initial?"全线蓝图":"第 "+(i+1)+" / "+n+" 期"),TEAL);
		if (dirty && (next>=n || next<0 || !editor.draft().equals(phases.stage(next))))
			editor.paragraph("草稿已偏离分期蓝图。保存改线前请先解除分期，或重新载入对应期。",GOLD);
		editor.paragraph("各期末点 "+phases.ends()+"。按期送审、备料、通车。下一期延伸原线，沿用已验收结构。",MUTED);
		if (next>=0 && next<n && (initial || p.stage()==Stage.OPEN || p.stage()==Stage.DRAFT || p.stage()==Stage.RETURNED)) {
			var stage=phases.stage(next);
			if (!editor.draft().equals(stage)) {
				Runnable load=()->editor.applyDraft(stage);
				editor.row("载入第 "+(next+1)+" 期 · 至点 "+phases.ends().get(next),true,()->{
					if (dirty) editor.confirm("用本期蓝图替换当前未保存编辑？",load);
					else load.run();
				});
			} else editor.label("本期已载入 · 复核后提交",GOLD);
		}
		if ((p.stage()==Stage.OPEN || p.stage()==Stage.READY || p.stage()==Stage.PAUSED ||
			p.stage()==Stage.DRAFT || p.stage()==Stage.RETURNED || p.stage()==Stage.RETIRED))
			editor.row("解除分期",()->editor.confirm("清除后续分期，保留本期工程与本地改动？",()->editor.send(Action.TEAM,"phases clear")));
	}
}
