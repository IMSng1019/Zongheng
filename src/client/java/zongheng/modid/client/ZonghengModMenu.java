package zongheng.modid.client;

import com.terraformersmc.modmenu.ModMenu;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.KeybindsScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;

public final class ZonghengModMenu implements ModMenuApi {
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return ShortcutScreen::new;
	}

	private static final class ShortcutScreen extends Screen {
		private final Screen parent;
		private final KeyBinding key = ZonghengClient.shortcut;
		private boolean listening;
		private ButtonWidget bind, reset;

		ShortcutScreen(Screen parent) {
			super(Text.translatable("menu.zongheng.title"));
			this.parent = parent;
		}

		@Override
		protected void init() {
			int x = width / 2 - 105, y = height / 2 + 4;
			if (key == null) {
				addDrawableChild(ButtonWidget.builder(Text.translatable("menu.zongheng.areas_settings"), button -> {
					var settings = ModMenu.getConfigScreen(AreaHintsIntegration.MOD_ID, this);
					client.setScreen(settings != null ? settings : new KeybindsScreen(this, client.options));
				}).dimensions(x, y, 210, 20).build());
			} else {
				bind = addDrawableChild(ButtonWidget.builder(Text.empty(), button -> {
					listening = true;
					button.setMessage(Text.translatable("menu.zongheng.listening"));
				}).dimensions(x, y, 136, 20).build());
				reset = addDrawableChild(ButtonWidget.builder(Text.translatable("controls.reset"),
					button -> rebind(key.getDefaultKey())).dimensions(x + 140, y, 70, 20).build());
				refresh();
			}
			addDrawableChild(ButtonWidget.builder(ScreenTexts.DONE, button -> close()).dimensions(x, y + 30, 210, 20).build());
		}

		private void refresh() {
			listening = false;
			boolean conflict = !key.isUnbound() && Arrays.stream(client.options.allKeys)
				.anyMatch(k -> k != key && k != client.options.loadToolbarActivatorKey && key.equals(k));
			bind.setMessage(Text.translatable("menu.zongheng.binding", key.getBoundKeyLocalizedText())
				.withColor(conflict ? 0xff8070 : 0xffffff));
			reset.active = !key.isDefault();
		}

		private void rebind(InputUtil.Key next) {
			client.options.setKeyCode(key, next);
			KeyBinding.updateKeysByCode();
			refresh();
		}

		@Override
		public boolean keyPressed(int code, int scan, int modifiers) {
			if (!listening) return super.keyPressed(code, scan, modifiers);
			if (code == GLFW.GLFW_KEY_ESCAPE) refresh();
			else rebind(InputUtil.fromKeyCode(code, scan));
			return true;
		}

		@Override
		public boolean mouseClicked(double x, double y, int button) {
			if (!listening) return super.mouseClicked(x, y, button);
			rebind(InputUtil.Type.MOUSE.createFromCode(button));
			return true;
		}

		@Override
		public void close() {
			client.setScreen(parent);
		}

		@Override
		public void render(DrawContext context, int mouseX, int mouseY, float delta) {
			super.render(context, mouseX, mouseY, delta);
			int x = width / 2, y = height / 2;
			context.drawCenteredTextWithShadow(textRenderer, title, x, y - 66, ToolScreen.TEAL);
			Text first = key == null ? Text.translatable("menu.zongheng.areas_hold",
				KeyBinding.getLocalizedName("key.areahint.unified.record").get()) : Text.translatable("menu.zongheng.tap");
			context.drawCenteredTextWithShadow(textRenderer, first, x, y - 40, ToolScreen.WHITE);
			context.drawCenteredTextWithShadow(textRenderer, Text.translatable(key == null
				? "menu.zongheng.areas_actions" : "menu.zongheng.hold"), x, y - 24, ToolScreen.WHITE);
		}
	}
}
