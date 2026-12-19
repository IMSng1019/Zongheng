package zongheng.modid.client;

import zongheng.modid.Model.*;
import java.util.*;

/** Sparse replies can only augment the exact project and version they were requested for. */
final class ViewUpdates {
	/** A non-list response carries only the affected live row. Never merge a preview or an archive as a new version. */
	static Reply catalog(Reply previous,Reply reply) {
		boolean same=previous!=null && previous.op()==reply.op();
		List<Preset> presets=reply.presets()!=null?reply.presets():same?previous.presets():List.of();
		if (reply.projects()!=null) return reply.catalog(reply.projects(),presets);
		List<Summary> rows=same?previous.projects():List.of();
		if (reply.view()==null || reply.action()==Action.PREVIEW || reply.action()==Action.HISTORY)
			return reply.catalog(rows,presets);
		var item=reply.view().info();
		if (ProjectPanel.archived(item) && reply.action()==Action.GET) return reply.catalog(rows,presets);
		var result=new ArrayList<>(rows);
		boolean found=false;
		for (int i=0;i<result.size();i++) {
			if (!result.get(i).id().equals(item.id())) continue;
			if (reply.action()==Action.GET && result.get(i).version()>item.version()) return reply.catalog(rows,presets);
			if (ProjectPanel.archived(item)) result.remove(i);
			else result.set(i,item);
			found=true;
			break;
		}
		if (!found && !ProjectPanel.archived(item)) {
			if (result.size()>20) result.remove(result.size()-1);
			result.add(item);
		}
		return reply.catalog(List.copyOf(result),presets);
	}

	/** A design-only reply carries no plan and must not reset a dirty preview or its undo history. */
	static View withTeam(View v,Team team) {
		return new View(v.info(),v.plan(),v.before(),v.previous(),v.need(),v.given(),v.mine(),v.keep(),v.blocked(),
			v.unknown(),v.underwater(),v.added(),v.released(),v.beforeCells(),v.beforeVersion(),
			v.beforeStops(),v.beforeFilters(),v.survey(),team);
	}

	static View history(View current,View old) {
		if (current==null || !old.info().id().equals(current.info().id()) ||
				current.beforeVersion()!=old.beforeVersion() || old.beforeCells()==null) return null;
		return new View(current.info(),current.plan(),current.before(),current.previous(),current.need(),
			current.given(),current.mine(),current.keep(),current.blocked(),current.unknown(),current.underwater(),
			current.added(),current.released(),old.beforeCells(),old.beforeVersion(),old.beforeStops(),old.beforeFilters(),current.survey(),current.team());
	}

	static View materials(View current,View update) {
		if (current==null || !current.info().id().equals(update.info().id()) ||
				current.info().version()!=update.info().version() || !current.info().draft().equals(update.info().draft())
				|| current.survey()!=update.survey()) return null;
		return new View(update.info(),current.plan(),update.before(),update.previous(),update.need(),
			update.given(),update.mine(),current.keep(),current.blocked(),current.unknown(),current.underwater(),
			update.added(),update.released(),current.beforeCells(),current.beforeVersion(),current.beforeStops(),current.beforeFilters(),update.survey(),update.team()==null?current.team():update.team());
	}
}
