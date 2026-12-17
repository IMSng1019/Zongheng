package zongheng.modid.server;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.block.Block;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Integrated server smoke fixture, explicitly excluded from the release JAR. */
public final class ClientCheckAtp {
	private Project project;
	private Store store;
	private int stage;
	private int wake;
	private BlockPos origin, target;
	private final String first = "zh-test:" + UUID.randomUUID();
	private final String second = "zh-test:" + UUID.randomUUID();

	public boolean done() {
		return stage == 5;
	}

	public void tick(MinecraftServer server, UUID id, String worldName) {
		if (!worldName.startsWith("Zongheng-check-") || !worldName.equals(server.getSaveProperties().getLevelName()) ||
				!Path.of("").toAbsolutePath().endsWith("strict-client")) throw new IllegalStateException("Not an isolated test world");
		if (server.getTicks() < wake) return;
		var player = server.getPlayerManager().getPlayer(id);
		if (player == null) throw new IllegalStateException("Missing testing player");
		var world = server.getOverworld();
		try {
			switch (stage) {
				case 0 -> {
					origin = player.getBlockPos().withY(90).north(24);
					target = origin.south(48);
					project = new Project();
					project.draft = new Draft("严格站点联测", "default", 7, List.of(
							new Point(origin, true, true, ""), new Point(target, true, true, "")), Map.of(), Map.of());
					project.plan = Construction.ordered(RoutePlanner.plan(project.draft, Templates.defaults(), (x,z) -> 89, 30000));
					if (project.plan.issues().stream().anyMatch(Issue::blocking)) throw new IllegalStateException(project.plan.issues().toString());
					for (var c : project.plan.cells()) {
						if (!world.isAir(c.pos())) throw new IllegalStateException("fixture occupied " + c.pos());
						world.setBlockState(c.pos(), c.state(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS);
					}
					store = new Store(Path.of("atp-checks", project.id));
					project.stage = Stage.OPEN;
					project.dimension = world.getRegistryKey().getValue().toString();
					store.write(project.file(), project.plan);
					store.data.projects.put(project.id, project);
					admin(player, "mode strict");
					city(player, first, origin);
					city(player, second, target);
					Atp.tick(server, store, 30000);
					if (project.registered.size() != 3 || !project.atp.startsWith("已同步")) throw new IllegalStateException(project.atp);
					Zongheng.LOGGER.info("ATP 严格联测 · 7 格冰道，两城已登记，{}", project.atp);
					player.teleport(world, origin.getX()+.5, 91, origin.getZ()+24.5, 0, 0);
					wake = server.getTicks() + 80;
				}
				case 1 -> {
					try {
						request(player, target);
						throw new IllegalStateException("Strict mode did not deny stationless travel");
					} catch (CommandSyntaxException denied) {
						if (!denied.getRawMessage().getString().contains("ATP-3002")) throw denied;
						Zongheng.LOGGER.info("ATP 严格联测 · 权限 0 站外被拒绝 {}", denied.getMessage());
					}
					player.teleport(world, origin.getX()+.5, 91, origin.getZ()+.5, 0, 0);
					wake = server.getTicks() + 20;
				}
				case 2 -> {
					checkPosition(player, origin);
					request(player, target);
					wake = server.getTicks() + 40;
				}
				case 3 -> {
					checkPosition(player, target);
					Zongheng.LOGGER.info("ATP 严格联测 · 权限 0 到达终点 {}", player.getPos());
					request(player, origin);
					wake = server.getTicks() + 40;
				}
				case 4 -> {
					checkPosition(player, origin);
					Zongheng.LOGGER.info("ATP 严格联测 · 权限 0 返回起点 {}", player.getPos());
					project.stage = Stage.RETIRED;
					project.nextAudit = 0;
					Atp.tick(server, store, 30000);
					admin(player, "city remove " + first);
					admin(player, "city remove " + second);
					admin(player, "mode default");
					if (!project.registered.isEmpty()) throw new IllegalStateException("leaked entries");
					Zongheng.LOGGER.info("ATP 严格联测 · 往返验证通过，测试道路和城市已撤回");
				}
			}
			stage++;
		} catch (CommandSyntaxException e) {
			if (e.getRawMessage().getString().contains("ATP-3000")) {
				Zongheng.LOGGER.info("ATP 严格联测 · 等待路网更新完成");
				wake = server.getTicks() + 25;
				return;
			}
			throw new IllegalStateException(e);
		}
	}

	private static void city(ServerPlayerEntity player, String id, BlockPos center) throws CommandSyntaxException {
		admin(player, "city begin " + id);
		for (BlockPos p : List.of(center.add(-4,1,-4),center.add(4,1,-4),center.add(4,1,4),center.add(-4,1,4))) {
			player.refreshPositionAndAngles(p.getX(),p.getY(),p.getZ(),0,0);
			admin(player, "city vertex");
		}
		admin(player, "city save");
	}

	private static void admin(ServerPlayerEntity player, String sub) throws CommandSyntaxException {
		int result = player.getServer().getCommandManager().getDispatcher().execute("atp " + sub,
				player.getCommandSource().withLevel(2).withSilent());
		if (result != 1) throw new IllegalStateException(sub);
	}

	private static void request(ServerPlayerEntity player, BlockPos destination) throws CommandSyntaxException {
		// Ask for an off-center point in the city. Only ATP's strict routing lands at the station.
		String command = "atp tp minecraft:overworld " + (destination.getX()+2.5) + " 91 " + (destination.getZ()+.5);
		var source = player.getCommandSource().withLevel(0);
		if (source.hasPermissionLevel(2)) throw new IllegalStateException("Unexpected operator bypass");
		if (player.getServer().getCommandManager().getDispatcher().execute(command, source) != 1)
			throw new IllegalStateException("Command rejected");
	}

	private static void checkPosition(ServerPlayerEntity player, BlockPos destination) {
		if (player.squaredDistanceTo(destination.getX()+.5, 91, destination.getZ()+.5) > 0.01)
			throw new IllegalStateException("Expected " + destination.up() + ", got " + player.getPos());
	}
}
