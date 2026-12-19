package zongheng.modid.client;

import zongheng.modid.Model.Draft;
import zongheng.modid.plan.AutoPlanner.Choice;

import java.util.List;

import static zongheng.modid.Model.Action.AUTO;
import static zongheng.modid.client.ToolScreen.*;

/** Only applies a choice to the local undoable draft. The normal preview remains authoritative. */
final class AutoPanel {
	private final Editor screen;
	private List<Choice> routes = List.of();
	private Draft basis, smooth;
	private String project;
	private boolean expanded;
	private int selected;
	private long timestamp;

	AutoPanel(Editor screen) {
		this.screen = screen;
	}

	private void request(Draft draft, boolean oneClick) {
		if (draft.points().size() < 2) {
			screen.toast("先标出起终点，可增加必须经过的控制点");
			return;
		}
		if (screen.lastReply() == null) {
			screen.toast("请等待当前请求完成");
			return;
		}
		smooth = oneClick ? draft : null;
		screen.send(AUTO);
	}

	void receive(Draft sent, List<Choice> choices) {
		boolean oneClick = sent.equals(smooth);
		smooth = null;
		routes = choices;
		expanded = !routes.isEmpty();
		basis = sent;
		project = scope();
		timestamp = System.currentTimeMillis();
		selected = 0;
		if (oneClick) {
			for (int i = 0; i < routes.size(); i++) if (routes.get(i).goal().equals("最平缓坡度")) {
				selected = i;
				apply(routes.get(i));
				return;
			}
		}
	}

	private void apply(Choice next) {
		if (!screen.editing() || !basis.equals(screen.draft()) || expired()) {
			screen.toast("路线或勘察结果已变，请重新选线");
			return;
		}
		if (next.draft().equals(basis)) {
			screen.toast("当前方案已符合这项建议");
			return;
		}
		screen.applyRoute(next.draft());
	}

	private String scope() {
		var p = screen.project();
		return p == null ? "" : p.id()+"/"+p.version();
	}

	void overlay(MapCamera cam) {
		if (!expanded || routes.isEmpty() || expired() || !basis.equals(screen.draft())) return;
		var points = routes.get(selected).draft().points();
		if (basis.points().equals(points)) return;
		for (int i = 1; i < points.size(); i++) {
			var a = points.get(i-1);
			var b = points.get(i);
			if (b.branchStart()) continue;
			var turn = RouteCanvas.bend(a,b,false);
			cam.line(screen.g,a.pos(),turn,2.5,0xffd5a7ff);
			cam.line(screen.g,turn,b.pos(),2.5,0xffd5a7ff);
		}
	}

	private boolean expired() {
		return !scope().equals(project) || System.currentTimeMillis() - timestamp > 120_000;
	}

	void draw(Draft draft) {
		boolean ready = draft.equals(basis) && !routes.isEmpty();
		screen.pair(ready ? (expanded ? "收起比选" : "展开比选") : "智能选线", () -> {
			if (ready) expanded = !expanded;
			else request(draft,false);
		}, "一键平坡", () -> request(draft,true));
		if (!ready || !expanded) return;
		if (expired()) {
			screen.row("比选已过期 · 重新勘察",() -> request(draft,false));
			return;
		}
		screen.label("里程 / 总用料 / 清障估计",TEAL);
		for (int i = 0; i < routes.size(); i++) {
			int index = i;
			Choice c = routes.get(i);
			screen.row(c.goal() + "  " + c.length() + " / " + c.materials() + " / " + c.clearance(),
					i == selected, () -> selected = index);
		}
		Choice pick = routes.get(selected);
		screen.label(pick.goal() + " · " + pick.draft().points().size() + " 个控制点",GOLD);
		String strategy = switch (pick.draft().choices().getOrDefault("@strategy","ORIGINAL")) {
			case "ECONOMY" -> "节省材料";
			case "CLEARANCE" -> "减少清障";
			case "GENTLE" -> "平缓坡度";
			case "MINIMAL" -> "最少推导";
			default -> "原件优先";
		};
		screen.label((pick.draft().equals(basis) ? "当前草稿" : "尚未应用") + " · " + strategy, TEAL);
		if (!pick.draft().points().equals(basis.points())) screen.label("紫色折线为候选走向",0xffd5a7ff);
		screen.paragraph("桥梁 " + pick.bridge() + " 件 · 隧道 " + pick.tunnel() + " 件 · 其余 "
				+ (pick.materials() - pick.bridge() - pick.tunnel()) + " 件",WHITE);
		screen.paragraph("累计升降 " + pick.rise() + " 格 · 每 8 格最大高差 " + pick.grade() + " 格",WHITE);
		screen.pair("采用并预览", () -> apply(pick), "重新勘察", () -> request(draft,false));
		screen.paragraph("保留必经点。不同目标可能选中同一路线。用料含可复用方块，清障按已采样实心方块估算，应用后查看现场复核。",MUTED);
	}
}
