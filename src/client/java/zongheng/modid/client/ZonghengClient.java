package zongheng.modid.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;

public final class ZonghengClient implements ClientModInitializer {
	private Editor editor;
	private Wire.Inbox inbox = new Wire.Inbox();

	@Override
	public void onInitializeClient() {
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment()
				&& Boolean.parseBoolean(System.getenv("ZONGHENG_CLIENT_CHECK"))) {
			try {
				var check=Class.forName("zongheng.modid.client.ClientCheck")
					.getDeclaredConstructor(java.util.function.Function.class)
					.newInstance((java.util.function.Function<net.minecraft.client.MinecraftClient,Editor>) this::open);
				ClientTickEvents.END_CLIENT_TICK.register((ClientTickEvents.EndTick) check);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("缺少开发客户端测试源集",e);
			}
		}
		var open = key("open", GLFW.GLFW_KEY_J);
		var project = key("project", GLFW.GLFW_KEY_O);
		ClientPlayNetworking.registerGlobalReceiver(Wire.ID, (client, network, buf, sender) ->
			inbox.receive(buf, Reply.class, reply -> client.execute(() -> {
				if (editor != null && client.getNetworkHandler() == network) editor.receive(reply);
			})));
		ClientPlayConnectionEvents.DISCONNECT.register((handler,client) -> {
			if (editor!=null) editor.flush();
			editor = null;
			inbox = new Wire.Inbox();
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.player == null || client.world == null) return;
			String dimension = client.world.getRegistryKey().getValue().toString();
			if (editor != null && !dimension.equals(editor.dimension)) {
				editor.flush();
				if (client.currentScreen==editor) client.setScreen(null);
				editor = null;
			}
			if (editor!=null) editor.expire();
			while (open.wasPressed()) {
				if (!ClientPlayNetworking.canSend(Wire.ID)) {
					client.player.sendMessage(Text.literal("服务器未启用兼容的纵横模组"), true);
					continue;
				}
				open(client);
			}
			while (project.wasPressed()) {
				if (editor == null || editor.scene == null) {
					client.player.sendMessage(Text.literal("请先在纵横规划图完成预览"), true);
				} else {
					editor.projection = !editor.projection;
					client.player.sendMessage(Text.literal(editor.projection ? "纵横 · 已开启现场投影" : "纵横 · 已隐藏投影"), true);
				}
			}
		});
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (editor != null && editor.projection && editor.scene != null) editor.project(context);
		});
	}

	private Editor open(net.minecraft.client.MinecraftClient client) {
		if (editor == null) editor = new Editor(client.world.getRegistryKey().getValue().toString(), client.player.getBlockPos());
		client.setScreen(editor);
		editor.refresh();
		return editor;
	}

	private static KeyBinding key(String name, int key) {
		return KeyBindingHelper.registerKeyBinding(new KeyBinding("key.zongheng." + name, InputUtil.Type.KEYSYM, key, "key.categories.zongheng"));
	}

	static void send(Request request) {
		Wire.send(request, buf -> ClientPlayNetworking.send(Wire.ID, buf));
	}
}
