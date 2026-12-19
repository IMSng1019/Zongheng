package zongheng.modid.server;

import zongheng.modid.Model.*;
import java.util.*;

import static zongheng.modid.server.LibraryService.ensure;

/** A phase is a real revision. It goes through the normal survey, approval, ledger and commissioning gates. */
final class PhaseSchedule {
	private PhaseSchedule() {}

	static String configure(Project p,String text) {
		if ("clear".equals(text)) {
			p.require(Stage.DRAFT,Stage.RETURNED,Stage.OPEN,Stage.RETIRED,Stage.READY,Stage.PAUSED);
			p.phases=null;
			if (p.operating!=null) p.operating.phases=null;
			return "已解除分期，本期工程和现场保持不变";
		}
		p.require(Stage.DRAFT,Stage.RETURNED);
		ensure(p.operating==null,"运营改线不能缩短为第一期");
		ensure(p.phases==null,"请先解除已有分期");
		var ends=new ArrayList<Integer>();
		for (String value:text.strip().split("[,，\\s]+")) ends.add(Integer.parseInt(value));
		ends.add(p.draft.points().size());
		p.phases=new Phases(p.draft,ends);
		return "已保存全线蓝图 · 共 "+ends.size()+" 期，请载入第一期并送审";
	}

	static void validate(Project p,Draft next) {
		if (p.phases==null) return;
		int stage=p.phases.index(next);
		int active=p.phases.index(p.draft);
		if (p.stage==Stage.OPEN) {
			ensure(active>=0 && stage==active+1,"上期已通车，请载入下一期。改动分期设计前请先解除分期");
		} else if ((p.stage==Stage.DRAFT || p.stage==Stage.RETURNED) && p.operating==null && p.phases.full().equals(p.draft)) {
			ensure(stage==0,"请先在管理页载入第一期");
		} else ensure(stage>=0 && stage==active,"请按已保存的分期施工，变更规划前请先解除分期");
	}
}
