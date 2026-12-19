package zongheng.modid.client;

import areahint.api.v1.AreasHintApi;
import areahint.api.v1.QuickAction;
import areahint.api.v1.QuickActionContext;
import areahint.api.v1.Subscription;
import net.minecraft.text.Text;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Loaded only after the runtime reports support for quick actions. */
final class AreaHintsActions {
	private AreaHintsActions() {}

	static void register(Object owner, ZonghengClient mod, boolean advanced) {
		var panel = AreasHintApi.client();
		var first = advanced ? Advanced.open(owner, mod)
			: panel.registerQuickAction(owner, "open", () -> translate(AreaHintsIntegration.OPEN), mod::openPlanner);
		try {
			if (advanced) Advanced.project(owner, mod);
			else panel.registerQuickAction(owner, "project", () -> translate(AreaHintsIntegration.PROJECT), mod::toggleProjection);
		} catch (RuntimeException | LinkageError failure) {
			// Both overloads share the same IDs. Release the first one before trying the older API.
			first.close();
			throw failure;
		}
	}

	private static String translate(String key) {
		return Text.translatable(key).getString();
	}

	// Keep references to the 1.6 interface out of the 1.5 registration path.
	private record Advanced(String title, BooleanSupplier available, Supplier<String> hint, Runnable action)
			implements QuickAction {
		static Subscription open(Object owner, ZonghengClient mod) {
			return AreasHintApi.client().registerQuickAction(owner, "open", new Advanced(
				"action.zongheng.open.label", mod::canOpenPlanner,
				() -> mod.canOpenPlanner() ? "action.zongheng.open.tooltip" : "message.zongheng.incompatible",
				mod::openPlanner));
		}

		static Subscription project(Object owner, ZonghengClient mod) {
			return AreasHintApi.client().registerQuickAction(owner, "project", new Advanced(
				"action.zongheng.project.label", () -> mod.projectionState().available(),
				() -> mod.projectionState().hint, mod::toggleProjection));
		}

		@Override public String group() { return translate("key.categories.zongheng"); }
		@Override public String label() { return translate(title); }
		@Override public boolean enabled() { return available.getAsBoolean(); }
		@Override public String tooltip() { return translate(hint.get()); }
		@Override public void execute(QuickActionContext context) { action.run(); }
	}
}
