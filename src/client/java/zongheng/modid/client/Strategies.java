package zongheng.modid.client;

import zongheng.modid.Model.*;
import java.util.*;
import java.util.function.Consumer;

/** Only compare server estimates for the same route, template choices and survey. */
final class Strategies {
	private static final String KEY="@strategy";
	private enum Mode {
		ORIGINAL("原件优先"), ECONOMY("节省材料"), CLEARANCE("减少清障"), GENTLE("平缓坡度"), MINIMAL("最少推导");
		final String title;
		Mode(String title) { this.title=title; }
	}
	private record Estimate(long items,int blocked,long derived,long errors,int unknown,long survey,long time) {}
	private long survey;
	private final EnumMap<Mode,Estimate> results=new EnumMap<>(Mode.class);
	private Draft base;

	private static Draft withoutMode(Draft d) {
		Map<String,String> choices=new HashMap<>(d.choices());
		choices.remove(KEY);
		return new Draft(d.title(),d.preset(),d.width(),d.points(),choices,d.names());
	}

	private static Mode mode(Draft draft) {
		try { return Mode.valueOf(draft.choices().getOrDefault(KEY,"ORIGINAL")); }
		catch (IllegalArgumentException unknown) { return Mode.ORIGINAL; }
	}

	void surveyed(View view) {
		if (withoutMode(view.info().draft()).equals(base)) survey=view.survey();
	}

	void remember(View view) {
		Draft d=view.info().draft();
		Draft normalized=withoutMode(d);
		if (!normalized.equals(base)) results.clear();
		base=normalized;
		survey=view.survey();
		results.put(mode(d),new Estimate(view.need().values().stream().mapToLong(Integer::longValue).sum(),
			view.blocked().size(),view.plan().cells().stream().filter(c->c.derived() && !c.state().isAir()).count(),
			view.plan().issues().stream().filter(Issue::blocking).count(),view.unknown().size(),survey,System.currentTimeMillis()));
	}

	void draw(ToolScreen screen,Draft draft,boolean editable,Consumer<String> select) {
		Mode current=mode(draft);
		if (!editable) {
			screen.label("策略 · "+current.title,ToolScreen.TEAL);
			return;
		}
		screen.label("方案对比 · 点选试算",ToolScreen.TEAL);
		boolean same=withoutMode(draft).equals(base);
		for (Mode opt:Mode.values()) {
			screen.row(opt.title,opt==current,()->{ select.accept(opt.name()); });
			Estimate cost=same ? results.get(opt) : null;
			if (cost==null) continue;
			boolean stale=cost.survey!=survey || cost.survey==0 || System.currentTimeMillis()-cost.time>120_000;
			String stamp=String.format("%1$tT · %2$08x",cost.time,(int)(cost.survey^(cost.survey>>>32)));
			screen.label(stamp,stale?ToolScreen.GOLD:ToolScreen.MUTED);
			if (stale) {
				screen.label("估算已过期 · 点选重算",ToolScreen.GOLD);
				continue;
			}
			if (cost.errors>0) screen.label("阻断 "+cost.errors+" · 未查 "+cost.unknown,ToolScreen.RED);
			else {
				screen.label("用料 "+cost.items+" · 推导 "+cost.derived,ToolScreen.WHITE);
				screen.label("手拆 "+cost.blocked+" · 未查 "+cost.unknown,ToolScreen.MUTED);
			}
		}
		screen.paragraph("时间后为勘察指纹，变化或超过两分钟需重算。现场施工后请重新勘察。",ToolScreen.MUTED);
	}
}
