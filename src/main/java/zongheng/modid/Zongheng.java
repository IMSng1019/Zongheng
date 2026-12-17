package zongheng.modid;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import zongheng.modid.server.Works;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.util.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Zongheng implements ModInitializer {
	public static final String MOD_ID = "zongheng";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	private static final ConcurrentHashMap<MinecraftServer,Works> WORLDS=new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<ServerPlayNetworkHandler,Wire.Inbox> INBOXES=new ConcurrentHashMap<>();

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(server->{
			try { WORLDS.put(server,new Works(server)); }
			catch (Exception e) { LOGGER.error("纵横启动失败，保留存档，暂停操作",e); }
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server->{
			var service=WORLDS.remove(server);
			if (service!=null) service.close();
		});
		ServerTickEvents.END_SERVER_TICK.register(server->{
			var service=WORLDS.get(server);
			if (service!=null) service.tick();
		});
		ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{
			var service=WORLDS.get(server);
			if (service!=null) service.joined(handler.player);
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler,server)->INBOXES.remove(handler));
		ServerPlayNetworking.registerGlobalReceiver(Wire.ID,(server,player,handler,buf,response)->{
			try {
				INBOXES.computeIfAbsent(handler,k->new Wire.Inbox()).receive(buf,Model.Request.class,
					request->server.execute(()->{
						var service=WORLDS.get(server);
						if (service!=null && !player.isDisconnected()) service.receive(player,request);
					}));
			} catch (IllegalArgumentException bad) {
				handler.disconnect(net.minecraft.text.Text.literal("纵横请求损坏或超限"));
			}
		});
	}

	public static Identifier id(String path) {
		return new Identifier(MOD_ID, path);
	}
}
