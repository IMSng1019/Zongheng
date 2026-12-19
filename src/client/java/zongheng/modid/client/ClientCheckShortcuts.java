package zongheng.modid.client;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

/** Exercises the real key bindings, optional screens and client ticks in a disposable development world. */
final class ClientCheckShortcuts {
	private final boolean area = FabricLoader.getInstance().isModLoaded("areas-hint");
	private final boolean menu = FabricLoader.getInstance().isModLoaded("modmenu");
	private final KeyBinding key;
	private final InputUtil.Key original;
	private int tick;

	ClientCheckShortcuts(MinecraftClient mc) {
		var keys = Arrays.asList(mc.options.allKeys);
		long count = keys.stream().filter(k -> k.getTranslationKey().startsWith("key.zongheng.")).count();
		if (count != (area ? 0 : 1)) throw new IllegalStateException("纵横按键注册数量错误 " + count);
		var name = area ? "key.areahint.unified.record" : "key.zongheng.shortcut";
		key = keys.stream().filter(k -> k.getTranslationKey().equals(name)).findFirst().orElseThrow();
		original = KeyBindingHelper.getBoundKeyOf(key);
		if (!area && key.getDefaultKey().getCode() != GLFW.GLFW_KEY_X) throw new IllegalStateException("默认键不是 X");
		if (menu) mc.setScreen(com.terraformersmc.modmenu.ModMenu.getConfigScreen("zongheng", null));
	}

	boolean tick(MinecraftClient mc, Editor editor) throws IOException {
		switch (++tick) {
			case 6 -> {
				if (!menu) break;
				Screen settings = mc.currentScreen;
				if (settings == null) throw new IllegalStateException("Mod Menu 没有纵横设置页");
				screenshot(mc, area ? "areas-settings" : "settings");
				if (area) {
					click(settings, "menu.zongheng.areas_settings");
					if (!mc.currentScreen.getClass().getName().equals("areahint.gui.AreasHintConfigScreen"))
						throw new IllegalStateException("没有进入 Area Hints 配置页");
					mc.currentScreen.close();
					if (mc.currentScreen != settings) throw new IllegalStateException("设置页返回失败");
				} else {
					click(settings, "menu.zongheng.binding", key.getBoundKeyLocalizedText());
					settings.keyPressed(GLFW.GLFW_KEY_Y, 0, 0);
					if (!key.matchesKey(GLFW.GLFW_KEY_Y, 0)) throw new IllegalStateException("改键失败");
					click(settings, "controls.reset");
					if (!key.isDefault()) throw new IllegalStateException("重置失败");
				}
				settings.close();
			}
			case 7 -> {
				if (!area) {
					press();
					if (!mc.options.loadToolbarActivatorKey.isPressed()) throw new IllegalStateException("原版 X 被覆盖");
					// The number key can be tapped entirely between two client ticks.
					var slot = KeyBindingHelper.getBoundKeyOf(mc.options.hotbarKeys[0]);
					KeyBinding.setKeyPressed(slot, true);
					KeyBinding.onKeyPressed(slot);
					KeyBinding.setKeyPressed(slot, false);
					release(mc);
				}
			}
			case 10 -> {
				if (mc.currentScreen != null || editor.projection) throw new IllegalStateException("初始状态异常");
				press();
			}
			case 26 -> {
				release(mc);
				if (area) {
					if (editor.projection) throw new IllegalStateException("长按同时触发了纵横");
					screenshot(mc, "areas-panel");
					click(mc.currentScreen, "action.zongheng.project");
				}
			}
			case 30 -> {
				if (mc.currentScreen != null || !editor.projection) throw new IllegalStateException(
					"投影切换或长按松开异常 screen=" + mc.currentScreen + " projection=" + editor.projection);
				if (area) {
					key.setBoundKey(InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_Y));
					KeyBinding.updateKeysByCode();
					KeyBinding.setKeyPressed(original, true);
					KeyBinding.onKeyPressed(original);
					KeyBinding.setKeyPressed(original, false);
					if (key.isPressed() || key.wasPressed()) throw new IllegalStateException("旧绑定仍在触发");
				}
			}
			case 32 -> {
				if (mc.currentScreen != null) throw new IllegalStateException("旧绑定打开了规划图");
				press();
			}
			case 33 -> { if (!area) release(mc); }
			case 46 -> {
				if (area) {
					release(mc);
					mc.currentScreen.resize(mc, 320, 240);
					click(mc.currentScreen, "action.zongheng.open");
					key.setBoundKey(original);
					KeyBinding.updateKeysByCode();
				}
			}
			case 50 -> {
				if (mc.currentScreen != editor || !editor.projection) throw new IllegalStateException("规划图或投影状态异常");
				return true;
			}
		}
		return false;
	}

	private void press() {
		KeyBinding.setKeyPressed(KeyBindingHelper.getBoundKeyOf(key), true);
		var mc = MinecraftClient.getInstance();
		if (!key.isPressed() || !mc.isWindowFocused()) throw new IllegalStateException(
			"按键状态 " + key.getTranslationKey() + " pressed=" + key.isPressed()
			+ " toolbar=" + mc.options.loadToolbarActivatorKey.isPressed() + " focused=" + mc.isWindowFocused());
		KeyBinding.onKeyPressed(KeyBindingHelper.getBoundKeyOf(key));
	}

	private void release(MinecraftClient mc) {
		KeyBinding.setKeyPressed(KeyBindingHelper.getBoundKeyOf(key), false);
		if (mc.currentScreen != null) mc.currentScreen.keyReleased(KeyBindingHelper.getBoundKeyOf(key).getCode(), 0, 0);
	}

	private static void click(Screen screen, String id, Object... args) {
		var text = Text.translatable(id, args).getString();
		var buttons = Screens.getButtons(screen).stream().filter(b -> b.getMessage().getString().equals(text)).toList();
		if (buttons.size() != 1) throw new IllegalStateException("按钮数量异常 " + text + " " + buttons.size());
		var button = buttons.get(0);
		int x = button.getX() + button.getWidth() / 2, y = button.getY() + button.getHeight() / 2;
		if (y >= screen.height || !screen.mouseClicked(x, y, 0)) throw new IllegalStateException("点击失败 " + text);
		screen.mouseReleased(x, y, 0);
	}

	private static void screenshot(MinecraftClient mc, String name) throws IOException {
		var path = Files.createDirectories(mc.runDirectory.toPath().resolve("screenshots"));
		try (var image = ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve("shortcut-" + name + ".png"));
		}
	}
}
