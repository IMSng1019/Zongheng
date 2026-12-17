package zongheng.modid.server;

import com.mojang.authlib.GameProfile;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import zongheng.modid.Zongheng;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Optional server integrations. Cache the method binding, never a player's permissions. */
public final class Claims {
	private Claims() {}

	@FunctionalInterface
	public interface Rule {
		boolean mayBuild(ServerWorld world, ServerPlayerEntity actor, BlockPos pos) throws Exception;
	}

	private static final String MOD = "common-protection-api";
	private static final Adapter COMMON = bindCommon();
	private static volatile Adapter[] rules = {};
	private static final ThreadLocal<Boolean> CHECKING = new ThreadLocal<>();

	/** Register once during common initialization. The returned handle only removes this registration. */
	public static synchronized AutoCloseable register(Identifier id, Rule rule) {
		Objects.requireNonNull(id);
		Objects.requireNonNull(rule);
		for (Adapter adapter : rules) {
			if (adapter.name.equals(id.toString())) throw new IllegalArgumentException("重复的领地适配器 " + id);
		}
		Adapter registration = new Adapter(id.toString(), rule);
		Adapter[] next = Arrays.copyOf(rules, rules.length + 1);
		next[next.length - 1] = registration;
		rules = next;
		return () -> unregister(registration);
	}

	private static synchronized void unregister(Adapter adapter) {
		rules = Arrays.stream(rules).filter(existing -> existing != adapter).toArray(Adapter[]::new);
	}

	static boolean allow(ServerWorld world, ServerPlayerEntity actor, BlockPos pos) {
		Adapter[] active = rules;
		if (COMMON == null && active.length == 0) return true;
		if (actor == null || world != actor.getServerWorld() || !world.getServer().isOnThread()
				|| Boolean.TRUE.equals(CHECKING.get())) return false;
		CHECKING.set(true);
		try {
			BlockPos immutable = pos.toImmutable();
			if (COMMON != null && !COMMON.test(world, actor, immutable)) return false;
			for (Adapter adapter : active) {
				if (!adapter.test(world, actor, immutable)) return false;
			}
			return true;
		} finally {
			CHECKING.remove();
		}
	}

	private static Adapter bindCommon() {
		if (!FabricLoader.getInstance().isModLoaded(MOD)) return null;
		try {
			Class<?> api = Class.forName("eu.pb4.common.protection.api.CommonProtection");
			var signature = MethodType.methodType(boolean.class, World.class, BlockPos.class, GameProfile.class, PlayerEntity.class);
			var place = MethodHandles.publicLookup().findStatic(api, "canPlaceBlock", signature);
			Zongheng.LOGGER.info("纵横已接入 Common Protection API 的方块放置检查");
			return new Adapter(MOD, (world, actor, pos) -> {
				try {
					return (boolean) place.invokeExact((World) world, pos, actor.getGameProfile(), (PlayerEntity) actor);
				} catch (Throwable error) {
					if (error instanceof Error fatal) throw fatal;
					if (error instanceof Exception checked) throw checked;
					throw new IllegalStateException(error);
				}
			});
		} catch (ReflectiveOperationException | RuntimeException | LinkageError broken) {
			Zongheng.LOGGER.error("Common Protection API 已安装但无法加载，纵横拒绝施工，请检查服务端版本", broken);
			return new Adapter(MOD, (world, actor, pos) -> false);
		}
	}

	private static final class Adapter {
		private final String name;
		private final Rule rule;
		private long retryAfter;
		private boolean unavailable;

		Adapter(String name, Rule rule) {
			this.name = name;
			this.rule = rule;
		}

		boolean test(ServerWorld world, ServerPlayerEntity actor, BlockPos pos) {
			if (unavailable && System.nanoTime() - retryAfter < 0) return false;
			try {
				boolean granted = rule.mayBuild(world, actor, pos);
				unavailable = false;
				return granted;
			} catch (Exception | LinkageError | AssertionError error) {
				unavailable = true;
				retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				Zongheng.LOGGER.error("领地检查 {} 调用失败，暂时拒绝施工，位置 {}", name, pos.toShortString(), error);
				return false;
			}
		}
	}
}
