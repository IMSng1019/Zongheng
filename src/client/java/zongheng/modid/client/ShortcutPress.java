package zongheng.modid.client;

/** A held key triggers once at ten client ticks. Only an earlier release is a tap. */
final class ShortcutPress {
	enum Action { NONE, OPEN, PROJECT }
	private static final int HOLD_TICKS = 10;
	private int heldTicks;
	private boolean waitForRelease;

	void cancelUntilRelease() {
		waitForRelease = true;
	}

	Action tick(boolean active, boolean pressed, boolean down) {
		if (!active || waitForRelease) {
			heldTicks = 0;
			waitForRelease = down;
			return Action.NONE;
		}
		if (heldTicks == 0 && !pressed) return Action.NONE;
		if (!down) {
			heldTicks = 0;
			return Action.OPEN;
		}
		if (++heldTicks < HOLD_TICKS) return Action.NONE;
		waitForRelease = true;
		return Action.PROJECT;
	}
}
