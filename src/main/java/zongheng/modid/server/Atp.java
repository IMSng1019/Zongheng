package zongheng.modid.server;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import zongheng.modid.Model.Issue;
import zongheng.modid.Model.Stage;
import zongheng.modid.Zongheng;

import java.util.List;
import java.util.Map;

/** Optional service boundary. None of these descriptors require ATP on the class path. */
final class Atp {
	interface Provider {
		String reconcile(MinecraftServer server, Store store, Project project);
	}

	private static final class Integration {
		static final Provider INSTANCE = load();
	}

	private static Provider load() {
		var mod = FabricLoader.getInstance().getModContainer("advanced_teleport");
		try {
			if (mod.isEmpty() || !VersionPredicate.parse(">=1.2.0 <2.0.0").test(mod.get().getMetadata().getVersion())) return null;
			return (Provider) Class.forName("zongheng.modid.server.AtpProvider").getDeclaredConstructor().newInstance();
		} catch (ReflectiveOperationException | VersionParsingException | LinkageError e) {
			Zongheng.LOGGER.warn("ATP 联动不可用", e);
			return null;
		}
	}

	private static Project operating(Project project) {
		return project.operating == null ? project : project.operating;
	}

	static void request(Project project) {
		var p = operating(project);
		p.require(Stage.OPEN);
		p.audit.requested = true;
		p.nextAudit = 0;
	}

	static String status(Project project) {
		var p = operating(project);
		return p.stage == Stage.OPEN ? p.audit.status(p) : "";
	}

	static List<Issue> issues(Project project, int limit) {
		var p = operating(project);
		return p.stage == Stage.OPEN ? p.audit.issues(p, limit) : List.of();
	}

	static void tick(MinecraftServer server, Store store, int budget) {
		var service = Integration.INSTANCE;
		var candidates = java.util.stream.Stream.concat(store.data.projects.values().stream(),store.data.withdrawals.values().stream())
				.map(Atp::operating)
				.filter(p -> !p.busy && !p.recover && p.prepared.isEmpty() && p.filling==null && (p.stage == Stage.OPEN ||
						service != null && (!p.registered.isEmpty() || !p.pendingRegistration.isEmpty())))
				.filter(p -> p.nextAudit <= server.getTicks()).toList();
		if (candidates.isEmpty()) return;
		Project project = candidates.get(Math.floorMod(server.getTicks(), candidates.size()));
		try {
			if (project.stage == Stage.OPEN) {
				ServerWorld world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, new Identifier(project.dimension)));
				if (world == null) throw new IllegalStateException("运营维度不可用 " + project.dimension);
				if (!project.audit.inspect(world, project, budget)) return;
			}
			Map<String, String> before = Map.copyOf(project.registered);
			boolean pending = service != null && !project.pendingRegistration.isEmpty();
			String result = service == null ? "未安装兼容 ATP，独立运行" : service.reconcile(server, store, project);
			boolean finished = project.registered.isEmpty() && project.pendingRegistration.isEmpty()
					&& store.data.withdrawals.remove(project.id,project);
			if (finished || !before.equals(project.registered) || !result.equals(project.atp) || project.auditChanged ||
					pending || service != null && !project.pendingRegistration.isEmpty()) {
				project.atp = result;
				project.auditChanged = false;
				store.save();
			}
		} catch (RuntimeException | LinkageError e) {
			project.checkedRevision = -1;
			String result = "巡检或同步待重试 · " + e.getMessage();
			if (!result.equals(project.atp) || project.auditChanged) {
				Zongheng.LOGGER.warn("工程 {} 巡检或同步失败", project.id, e);
				project.atp = result;
				project.auditChanged = false;
				if (!store.broken) store.save();
			}
		}
		project.nextAudit = server.getTicks() + project.audit.interval();
	}
}
