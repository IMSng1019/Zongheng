package zongheng.modid.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.resource.ResourceManager;
import net.minecraft.resource.ResourceType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import zongheng.modid.Zongheng;

public final class ZonghengClient implements ClientModInitializer {
	static final GhostRenderer PROJECTION=new GhostRenderer();
	static KeyBinding shortcut;
	private static final ShortcutPress PRESS = new ShortcutPress();
	private Editor editor;
	private Wire.Inbox inbox = new Wire.Inbox();

	@Override
	public void onInitializeClient() {
		ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(new SimpleSynchronousResourceReloadListener() {
			@Override public Identifier getFabricId() { return Zongheng.id("planner_meshes"); }
			@Override public void reload(ResourceManager manager) {
				PROJECTION.close();
				if (MinecraftClient.getInstance().currentScreen instanceof ToolScreen screen) {
					screen.blockMeshes.close();
					screen.surfaceModels.close();
				}
			}
		});
		ClientChunkEvents.CHUNK_LOAD.register((world,chunk)->invalidateTerrain(chunk.getPos()));
		ClientChunkEvents.CHUNK_UNLOAD.register((world,chunk)->invalidateTerrain(chunk.getPos()));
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
		if (!AreaHintsIntegration.register(this)) {
			shortcut = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.zongheng.shortcut",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_X, "key.categories.zongheng"));
		}
		ClientPlayNetworking.registerGlobalReceiver(Wire.ID, (client, network, buf, sender) ->
			inbox.receive(buf, Reply.class, reply -> client.execute(() -> {
				if (editor != null && client.getNetworkHandler() == network) editor.receive(reply);
			})));
		ClientPlayConnectionEvents.DISCONNECT.register((handler,client) -> {
			PROJECTION.close();
			if (editor!=null) editor.flush();
			editor = null;
			inbox = new Wire.Inbox();
			tickShortcut(false);
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.player == null || client.world == null) {
				tickShortcut(false);
				return;
			}
			String dimension = client.world.getRegistryKey().getValue().toString();
			if (editor != null && !dimension.equals(editor.dimension)) {
				editor.flush();
				if (client.currentScreen==editor) client.setScreen(null);
				editor = null;
				tickShortcut(false);
				return;
			}
			if (editor!=null) editor.expire();
			tickShortcut(client.currentScreen == null && client.getOverlay() == null && client.isWindowFocused());
		});
		WorldRenderEvents.AFTER_ENTITIES.register(context -> {
			if (editor != null && editor.projection) editor.project(context);
			else PROJECTION.close();
		});
	}

	private static void invalidateTerrain(ChunkPos chunk) {
		PROJECTION.invalidate(chunk);
		if (MinecraftClient.getInstance().currentScreen instanceof ToolScreen screen) {
			screen.invalidateTerrain(chunk);
			screen.surfaceModels.invalidate(chunk.getCenterX(),chunk.getCenterZ(),9);
		}
	}

	public static void surfaceChanged(BlockPos pos) {
		PROJECTION.invalidate(pos);
		if (MinecraftClient.getInstance().currentScreen instanceof ToolScreen screen)
			screen.surfaceModels.invalidate(pos.getX(),pos.getZ(),1);
	}

	public static void onToolbarSlot() {
		if (shortcut != null) PRESS.cancelUntilRelease();
	}

	private void tickShortcut(boolean active) {
		if (shortcut == null) return;
		boolean pressed = false;
		while (shortcut.wasPressed()) pressed = true;
		switch (PRESS.tick(active, pressed, shortcut.isPressed())) {
			case OPEN -> openPlanner();
			case PROJECT -> toggleProjection();
		}
	}

	boolean canOpenPlanner() {
		var client = MinecraftClient.getInstance();
		return client.player != null && client.world != null && client.getNetworkHandler() != null
			&& ClientPlayNetworking.canSend(Wire.ID);
	}

	void openPlanner() {
		var client = MinecraftClient.getInstance();
		if (client.world == null || client.player == null) return;
		if (!canOpenPlanner()) {
			client.player.sendMessage(Text.translatable("message.zongheng.incompatible"), true);
			return;
		}
		open(client);
	}

	private Editor open(MinecraftClient client) {
		if (editor == null) editor = new Editor(client.world.getRegistryKey().getValue().toString(), client.player.getBlockPos());
		client.setScreen(editor);
		editor.refresh();
		return editor;
	}

	Editor.ProjectionState projectionState() {
		return editor == null ? Editor.ProjectionState.MISSING : editor.projectionState();
	}

	void toggleProjection() {
		var client = MinecraftClient.getInstance();
		if (client.world == null || client.player == null) return;
		if (editor == null || editor.scene == null) {
			client.player.sendMessage(Text.translatable("message.zongheng.preview_first"), true);
			return;
		}
		editor.projection = !editor.projection;
		client.player.sendMessage(Text.translatable(editor.projection
			? "message.zongheng.projection_on" : "message.zongheng.projection_off"), true);
	}

	static void send(Request request) {
		Wire.send(request, buf -> ClientPlayNetworking.send(Wire.ID, buf));
	}
}
