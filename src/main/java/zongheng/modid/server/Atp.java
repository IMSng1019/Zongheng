package zongheng.modid.server;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.Stage;
import zongheng.modid.Zongheng;

import java.util.List;
import java.util.Map;

/** Optional service boundary. None of these descriptors require ATP on the class path. */
final class Atp {
	interface Provider {
		String reconcile(MinecraftServer server, Store store, Project project);
	}

	private static final Provider SERVICE = load();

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

	static void tick(MinecraftServer server, Store store, int budget) {
		List<Project> candidates = store.data.projects.values().stream()
				.map(p -> p.operating==null?p:p.operating)
				.filter(p -> !p.busy && !p.recover && (p.stage == Stage.OPEN ||
						!p.registered.isEmpty() || !p.pendingRegistration.isEmpty()))
				.filter(p -> p.nextAudit <= server.getTicks()).toList();
		if (candidates.isEmpty()) return;
		Project project = candidates.get(Math.floorMod(server.getTicks(), candidates.size()));
		if (SERVICE == null) {
			project.atp = "未安装兼容 ATP，独立运行";
			project.nextAudit = server.getTicks() + 1200;
			return;
		}
		try {
			if (project.stage == Stage.OPEN) {
				ServerWorld world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, new Identifier(project.dimension)));
				if (world == null || !inspect(world, project, budget)) return;
			}
			Map<String, String> before = Map.copyOf(project.registered);
			boolean pending = !project.pendingRegistration.isEmpty();
			String result = SERVICE.reconcile(server, store, project);
			if (!before.equals(project.registered) || !result.equals(project.atp) || project.auditChanged ||
					pending || !project.pendingRegistration.isEmpty()) {
				project.atp = result;
				project.auditChanged = false;
				store.save();
			}
		} catch (RuntimeException | LinkageError e) {
			String result = "ATP 待重试 · " + e.getMessage();
			if (!result.equals(project.atp)) {
				Zongheng.LOGGER.warn("工程 {} ATP 同步失败", project.id, e);
				project.atp = result;
				if (!store.broken) store.save();
			}
		}
		project.nextAudit = server.getTicks() + 100;
	}

	private static boolean inspect(ServerWorld world, Project p, int budget) {
		var cells = p.plan.cells();
		while (p.monitor < cells.size() && budget-- > 0) {
			Cell cell = cells.get(p.monitor++);
			if (!Site.loaded(world, cell.pos())) continue; // Keep last verified state for unloaded chunks.
			var actual = world.getBlockState(cell.pos());
			boolean intact = Construction.intact(world, p, cell, actual);
			String label=p.filled.get(cell.pos().asLong());
			if (intact && label!=null) {
				if (world.getBlockEntity(cell.pos()) instanceof net.minecraft.block.entity.HopperBlockEntity hopper) {
					intact=Construction.working(hopper,label);
				} else intact=false;
			}
			// Live switch rails may legitimately change curvature.
			if (!intact && actual.getBlock() instanceof AbstractRailBlock && actual.isOf(cell.state().getBlock()) &&
					p.plan.junctions().stream().anyMatch(c -> c.getY() == cell.pos().getY() &&
							c.getSquaredDistance(cell.pos()) <= 8)) intact = true;
			long key = cell.pos().asLong();
			p.auditChanged |= intact ? p.faults.remove(key) : p.faults.add(key);
		}
		if (p.monitor < cells.size()) return false;
		p.monitor = 0;
		return true;
	}
}
