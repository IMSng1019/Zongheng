package zongheng.modid.client;

import areahint.api.v1.AreasHintApi;
import areahint.api.v1.QuickActionStatus;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ClickableWidget;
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
	private final boolean advanced = area && supportsAdvancedActions();
	private final boolean menu = FabricLoader.getInstance().isModLoaded("modmenu");
	private final KeyBinding key;
	private final InputUtil.Key original;
	private Blueprint preview;
	private java.util.concurrent.CompletableFuture<String> approval;
	private volatile boolean reviewed;
	private int tick;

	private static boolean supportsAdvancedActions() {
		try {
			return AreasHintApi.supports("ADVANCED_QUICK_ACTIONS");
		} catch (NoClassDefFoundError | NoSuchMethodError legacy) {
			return false;
		}
	}

	ClientCheckShortcuts(MinecraftClient mc) {
		var keys = Arrays.asList(mc.options.allKeys);
		long count = keys.stream().filter(k -> k.getTranslationKey().startsWith("key.zongheng.")).count();
		if (count != (area ? 0 : 1)) throw new IllegalStateException("纵横按键注册数量错误 " + count);
		var name = area ? "key.areahint.unified.record" : "key.zongheng.shortcut";
		key = keys.stream().filter(k -> k.getTranslationKey().equals(name)).findFirst().orElseThrow();
		original = KeyBindingHelper.getBoundKeyOf(key);
		if (!area && key.getDefaultKey().getCode() != GLFW.GLFW_KEY_X) throw new IllegalStateException("默认键不是 X");
		if (advanced) checkStatus(false);
	}

	boolean tick(MinecraftClient mc, Editor editor) throws IOException, ReflectiveOperationException {
		switch (++tick) {
			case 1 -> {
				if (advanced) checkStatus(true);
				if (menu) mc.setScreen(com.terraformersmc.modmenu.ModMenu.getConfigScreen("zongheng", null));
			}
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
				if (advanced) {
					// Restore the real preview while the same panel remains open to exercise its live refresh.
					preview = editor.scene;
					editor.scene = null;
				}
				press();
			}
			case 23, 31, 53 -> {
				if (advanced) hoverProject(mc);
			}
			case 26 -> {
				release(mc);
				if (advanced) {
					var panel = mc.currentScreen;
					checkActions(panel, false);
					var project = button(panel, "action.zongheng.project");
					if (panel.mouseClicked(project.getX() + 5, project.getY() + 5, 0)
							|| mc.currentScreen != panel || editor.projection)
						throw new IllegalStateException("禁用投影按钮仍可点击");
					screenshot(mc, "areas-disabled");
					editor.scene = preview;
				}
			}
			case 34 -> {
				if (area) {
					if (advanced) checkActions(mc.currentScreen, true);
					if (editor.projection) throw new IllegalStateException("长按同时触发了纵横");
					screenshot(mc, advanced ? "areas-hidden" : "areas-panel");
					click(mc.currentScreen, "action.zongheng.project");
				}
			}
			case 38 -> {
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
			case 40 -> {
				if (mc.currentScreen != null) throw new IllegalStateException("旧绑定打开了规划图");
				press();
			}
			case 41 -> { if (!area) release(mc); }
			case 56 -> {
				if (area) {
					release(mc);
					if (advanced) screenshot(mc, "areas-visible");
					mc.currentScreen.resize(mc, 320, 240);
					if (advanced) checkActions(mc.currentScreen, true);
					click(mc.currentScreen, "action.zongheng.open");
					key.setBoundKey(original);
					KeyBinding.updateKeysByCode();
				}
			}
			case 60 -> {
				if (mc.currentScreen != editor || !editor.projection) throw new IllegalStateException("规划图或投影状态异常");
				if (!advanced || !AreasHintApi.supports("EXTERNAL_APPROVALS")) return true;
				var reviewer=mc.player.getUuid();
				approval=mc.getServer().submit(()->{
					var form=new areahint.api.v1.ExternalApproval("check.2",java.util.UUID.randomUUID(),"Builder",
						"minecraft:overworld","纵横工程 · 南湖支线 v2","铁路 · 120, 72, 45 → 120, 72, 125 · 2 个控制点 · 820 格（含净空）"
							+" · 预算 486 件。请在纵横工程页核对完整路线和用料。");
					return AreasHintApi.server().registerApproval(FabricLoader.getInstance().getModContainer("zongheng").orElseThrow(),
						form,(id,status,note,done)->{
							reviewed=reviewer.equals(id) && status==areahint.api.v1.ApprovalStatus.APPROVED;
							done.accept(reviewed);
						}).requestId();
				});
			}
			case 70 -> {
				var panel=Class.forName("areahint.approval.ApprovalClientManager");
				panel.getMethod("openList",Screen.class).invoke(null,editor);
			}
			case 78 -> {
				if (!approval.isDone() || !mc.currentScreen.getClass().getSimpleName().equals("ApprovalListScreen"))
					throw new IllegalStateException("未在域名审批列表显示联动申请");
				var panel=Class.forName("areahint.approval.ApprovalClientManager");
				panel.getMethod("openRequest",String.class,Screen.class).invoke(null,approval.join(),mc.currentScreen);
			}
			case 83 -> {
				screenshot(mc,"areas-approval");
				if (mc.currentScreen.shouldPause()) throw new IllegalStateException("审批面板暂停了集成服的异步复核");
				click(mc.currentScreen,"approval.ui.approve");
			}
			case 105 -> {
				if (!reviewed || !mc.currentScreen.getClass().getSimpleName().equals("ApprovalListScreen"))
					throw new IllegalStateException("域名审批结果未送达");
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

	// Send a synthetic mouse move to the development client without moving the desktop pointer.
	private static void hoverProject(MinecraftClient mc) throws ReflectiveOperationException {
		var project = button(mc.currentScreen, "action.zongheng.project");
		var window = mc.getWindow();
		var move = mc.mouse.getClass().getDeclaredMethod("onCursorPos", long.class, double.class, double.class);
		move.setAccessible(true);
		move.invoke(mc.mouse, window.getHandle(),
			(project.getX() + project.getWidth() - 6.0) * window.getWidth() / window.getScaledWidth(),
			(project.getY() + 8.0) * window.getHeight() / window.getScaledHeight());
	}

	private static void checkStatus(boolean ready) {
		var statuses = AreasHintApi.client().quickActions();
		if (statuses.get("zongheng:open") != QuickActionStatus.ENABLED
				|| statuses.get("zongheng:project") != (ready ? QuickActionStatus.ENABLED : QuickActionStatus.DISABLED))
			throw new IllegalStateException("纵横快捷操作状态异常 " + statuses);
	}

	private static void checkActions(Screen panel, boolean ready) {
		checkStatus(ready);
		var open = button(panel, "action.zongheng.open");
		var project = button(panel, "action.zongheng.project");
		var buttons = Screens.getButtons(panel);
		if (!open.active || project.active != ready || buttons.indexOf(project) != buttons.indexOf(open) + 1)
			throw new IllegalStateException("纵横快捷按钮分组或状态异常");
	}

	private static ClickableWidget button(Screen screen, String id, Object... args) {
		var text = Text.translatable(id, args).getString();
		var buttons = Screens.getButtons(screen).stream().filter(b -> b.getMessage().getString().equals(text)).toList();
		if (buttons.size() != 1) throw new IllegalStateException("按钮数量异常 " + text + " " + buttons.size());
		return buttons.get(0);
	}

	private static void click(Screen screen, String id, Object... args) {
		var button = button(screen, id, args);
		int x = button.getX() + button.getWidth() / 2, y = button.getY() + button.getHeight() / 2;
		if (y >= screen.height || !screen.mouseClicked(x, y, 0)) throw new IllegalStateException("点击失败 " + id);
		screen.mouseReleased(x, y, 0);
	}

	private static void screenshot(MinecraftClient mc, String name) throws IOException {
		var path = Files.createDirectories(mc.runDirectory.toPath().resolve("screenshots"));
		try (var image = ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve("shortcut-" + name + ".png"));
		}
	}
}
