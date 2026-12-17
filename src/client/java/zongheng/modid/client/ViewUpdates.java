package zongheng.modid.client;

import zongheng.modid.Model.View;

/** Sparse replies can only augment the exact project and version they were requested for. */
final class ViewUpdates {
	static View history(View current,View old) {
		if (current==null || !old.info().id().equals(current.info().id()) ||
				current.beforeVersion()!=old.beforeVersion() || old.beforeCells()==null) return null;
		return new View(current.info(),current.plan(),current.before(),current.previous(),current.need(),
			current.given(),current.mine(),current.keep(),current.blocked(),current.unknown(),current.underwater(),
			current.added(),current.released(),old.beforeCells(),old.beforeVersion(),old.beforeStops(),old.beforeFilters(),current.survey());
	}

	static View materials(View current,View update) {
		if (current==null || !current.info().id().equals(update.info().id()) ||
				current.info().version()!=update.info().version() || !current.info().draft().equals(update.info().draft())) return null;
		return new View(update.info(),current.plan(),update.before(),update.previous(),update.need(),
			update.given(),update.mine(),current.keep(),current.blocked(),current.unknown(),current.underwater(),
			update.added(),update.released(),current.beforeCells(),current.beforeVersion(),current.beforeStops(),current.beforeFilters(),update.survey());
	}
}
