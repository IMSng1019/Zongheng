package zongheng.modid.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static zongheng.modid.client.ShortcutPress.Action.*;

class ShortcutPressTest {
	private final ShortcutPress press = new ShortcutPress();

	@Test void tapIncludesPressAndReleaseBetweenTicks() {
		assertEquals(OPEN, press.tick(true, true, false));
		assertEquals(NONE, press.tick(true, false, false));
		for (int i = 0; i < 9; i++) assertEquals(NONE, press.tick(true, i == 0, true));
		assertEquals(OPEN, press.tick(true, false, false));
	}

	@Test void holdFiresOnceEvenWithKeyRepeatAndNeverOpensOnRelease() {
		for (int i = 1; i <= 35; i++) {
			assertEquals(i == 10 ? PROJECT : NONE, press.tick(true, true, true));
		}
		assertEquals(NONE, press.tick(true, true, false));
		assertEquals(OPEN, press.tick(true, true, false));
	}

	@Test void interruptionCancelsPressAndRequiresFreshInput() {
		assertEquals(NONE, press.tick(true, true, true));
		assertEquals(NONE, press.tick(false, false, true));
		assertEquals(NONE, press.tick(true, true, true));
		assertEquals(NONE, press.tick(true, false, false));
		assertEquals(NONE, press.tick(false, true, false));
		assertEquals(NONE, press.tick(true, false, true));
		assertEquals(NONE, press.tick(true, false, false));
		assertEquals(OPEN, press.tick(true, true, false));
	}

	@Test void toolbarChordCancelsEvenATapBetweenTicks() {
		press.cancelUntilRelease();
		assertEquals(NONE, press.tick(true, true, false));
		assertEquals(OPEN, press.tick(true, true, false));
	}
}
