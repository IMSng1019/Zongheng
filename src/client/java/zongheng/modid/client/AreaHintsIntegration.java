package zongheng.modid.client;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import zongheng.modid.Zongheng;

import java.util.function.Supplier;

final class AreaHintsIntegration {
	static final String MOD_ID = "areas-hint";
	private static final String OPEN = "action.zongheng.open";
	private static final String PROJECT = "action.zongheng.project";

	private AreaHintsIntegration() {}

	static boolean register(Runnable open, Runnable project) {
		var loader = FabricLoader.getInstance();
		if (!loader.isModLoaded(MOD_ID)) return false;
		try {
			// Resolve only the public SDK at startup. A standalone build needs no Area Hints JAR.
			var api = Class.forName("areahint.api.v1.AreasHintApi");
			var feature = Class.forName("areahint.api.v1.ApiFeature");
			var actions = feature.getField("QUICK_ACTIONS").get(null);
			if (Boolean.TRUE.equals(api.getMethod("supports", feature).invoke(null, actions))) {
				var client = api.getMethod("client");
				var register = client.getReturnType().getMethod("registerQuickAction",
					Object.class, String.class, Supplier.class, Runnable.class);
				var owner = loader.getModContainer(Zongheng.MOD_ID).orElseThrow();
				var panel = client.invoke(null);
				var first = (AutoCloseable) register.invoke(panel, owner, "open", label(OPEN), open);
				try {
					register.invoke(panel, owner, "project", label(PROJECT), project);
				} catch (ReflectiveOperationException | LinkageError failure) {
					first.close();
					throw failure;
				}
				Zongheng.LOGGER.info("纵横快捷操作已接入 Area Hints API");
				return true;
			}
		} catch (ClassNotFoundException | NoSuchFieldException legacy) {
			// The original 4.9.5 panel predates QUICK_ACTIONS.
		} catch (Exception | LinkageError failure) {
			Zongheng.LOGGER.warn("Area Hints 快捷操作注册失败，尝试兼容旧面板", failure);
		}
		return legacyPanel(open, project);
	}

	private static Supplier<String> label(String key) {
		return () -> Text.translatable(key).getString();
	}

	private static boolean legacyPanel(Runnable open, Runnable project) {
		Class<?> panel;
		try {
			panel = Class.forName("areahint.commandui.CommandPanelScreen", false, AreaHintsIntegration.class.getClassLoader());
		} catch (ClassNotFoundException | LinkageError missing) {
			Zongheng.LOGGER.warn("未找到 Area Hints 快捷面板，保留纵横独立按键");
			return false;
		}
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!panel.isInstance(screen)) return;
			addButtons(screen, open, project);
			// A change of approval permissions can rebuild this panel without a new Screen.init.
			ScreenEvents.afterTick(screen).register(current -> addButtons(current, open, project));
		});
		Zongheng.LOGGER.info("纵横快捷操作已接入旧版 Area Hints 面板");
		return true;
	}

	private static void addButtons(Screen screen, Runnable open, Runnable project) {
		var buttons = Screens.getButtons(screen);
		if (buttons.isEmpty() || buttons.stream().anyMatch(b -> b.getMessage().equals(Text.translatable(OPEN)))) return;
		int top = buttons.stream().mapToInt(b -> b.getY()).min().orElseThrow();
		int bottom = buttons.stream().mapToInt(b -> b.getY() + b.getHeight()).max().orElseThrow();
		int shift = Math.max(0, Math.min(24, top - 38));
		buttons.forEach(button -> button.setY(button.getY() - shift));
		int y = bottom - shift + 4;
		buttons.add(button(screen, y, OPEN, open));
		buttons.add(button(screen, y + 24, PROJECT, project));
	}

	private static ButtonWidget button(Screen screen, int y, String label, Runnable action) {
		int width = Math.min(180, screen.width - 40);
		return ButtonWidget.builder(Text.translatable(label), button -> {
			screen.close();
			action.run();
		}).dimensions((screen.width - width) / 2, y, width, 20).build();
	}
}
