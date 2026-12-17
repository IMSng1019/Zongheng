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
	private record Estimate(long items,int blocked,long derived,long errors,int unknown) {}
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

	void remember(View view) {
		Draft d=view.info().draft();
		Draft normalized=withoutMode(d);
		if (!normalized.equals(base)) results.clear();
		base=normalized;
		results.put(mode(d),new Estimate(view.need().values().stream().mapToLong(Integer::longValue).sum(),
			view.blocked().size(),view.plan().cells().stream().filter(c->c.derived() && !c.state().isAir()).count(),
			view.plan().issues().stream().filter(Issue::blocking).count(),view.unknown().size()));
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
			screen.row(opt.title,opt==current,()->{ if (opt!=current) select.accept(opt.name()); });
			Estimate cost=same ? results.get(opt) : null;
			if (cost==null) continue;
			if (cost.errors>0) screen.label("阻断 "+cost.errors+" · 未查 "+cost.unknown,ToolScreen.RED);
			else {
				screen.label("用料 "+cost.items+" · 推导 "+cost.derived,ToolScreen.WHITE);
				screen.label("手拆 "+cost.blocked+" · 未查 "+cost.unknown,ToolScreen.MUTED);
			}
		}
		screen.paragraph("按同一草稿各次预览对照，固定变体优先。现场变化后请复核。",ToolScreen.MUTED);
	}
}
