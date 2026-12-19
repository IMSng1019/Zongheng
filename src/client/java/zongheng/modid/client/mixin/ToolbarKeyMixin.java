package zongheng.modid.client.mixin;

import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import zongheng.modid.client.ZonghengClient;

import java.util.Map;

/** Vanilla indexes one binding per key. Preserve both the toolbar modifier and the active shortcut. */
@Mixin(KeyBinding.class)
abstract class ToolbarKeyMixin {
	@Shadow @Final private static Map<String, KeyBinding> KEYS_BY_ID;
	@Shadow @Final private static Map<InputUtil.Key, KeyBinding> KEY_TO_BINDINGS;
	@Shadow private int timesPressed;

	@Unique
	private static KeyBinding zongheng$sharedShortcut() {
		var shortcut = KEYS_BY_ID.get("key.zongheng.shortcut");
		if (shortcut == null) shortcut = KEYS_BY_ID.get("key.areahint.unified.record");
		var toolbar = KEYS_BY_ID.get("key.loadToolbarActivator");
		return shortcut != null && toolbar != null && !toolbar.isUnbound() && toolbar.equals(shortcut) ? shortcut : null;
	}

	@Inject(method = "setKeyPressed", at = @At("TAIL"))
	private static void zongheng$shareDownState(InputUtil.Key key, boolean down, CallbackInfo ci) {
		var shortcut = zongheng$sharedShortcut();
		if (shortcut == null) return;
		var toolbar = KEYS_BY_ID.get("key.loadToolbarActivator");
		var target = KEY_TO_BINDINGS.get(key);
		if (target == toolbar) shortcut.setPressed(down);
		if (target == shortcut) toolbar.setPressed(down);
	}

	@Inject(method = "onKeyPressed", at = @At("TAIL"))
	private static void zongheng$sharePress(InputUtil.Key key, CallbackInfo ci) {
		var shortcut = zongheng$sharedShortcut();
		if (shortcut == null) return;
		var target = KEY_TO_BINDINGS.get(key);
		if (target == KEYS_BY_ID.get("key.loadToolbarActivator")) {
			((ToolbarKeyMixin) (Object) shortcut).timesPressed++;
		} else if (target != null && shortcut.isPressed() && target.getTranslationKey().startsWith("key.hotbar.")) {
			// Capture the chord here, even if the slot key is released before the next tick.
			ZonghengClient.onToolbarSlot();
		}
	}
}
