package zongheng.modid.server;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import zongheng.modid.Zongheng;
import zongheng.modid.template.Templates;

public final class ServerCheck implements ModInitializer {
	@Override public void onInitialize() {
		if (!Boolean.getBoolean("zongheng.test.stop") || !FabricLoader.getInstance().isDevelopmentEnvironment()) return;
		if (Boolean.getBoolean("zongheng.test.restart")) {
			var check=new RestartCheck();
			ServerTickEvents.END_SERVER_TICK.register(check::tick);
			return;
		}
		ServerTickEvents.END_SERVER_TICK.register(server->{
			if (server.isDedicated() && server.getTicks()==60) {
				Zongheng.LOGGER.info("专服启动检查 · 样板 {} · ATP {}",Templates.defaults().size(),
					FabricLoader.getInstance().isModLoaded("advanced_teleport"));
				server.stop(false);
			}
		});
	}
}
