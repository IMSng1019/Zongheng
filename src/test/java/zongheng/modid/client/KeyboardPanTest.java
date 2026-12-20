package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class KeyboardPanTest {
	private final MapCamera cam=new MapCamera();
	private final KeyboardPan keys=new KeyboardPan();
	private final CameraHistory history=new CameraHistory();
	private static final long MS=1_000_000L;

	@Test void tapBetweenFramesNudgesTheCameraUnlessInputWasInterrupted() {
		cam.orbit=true;
		cam.layout(320,200);
		var start=cam.snapshot();
		keys.press(cam,GLFW_KEY_S,0,0);
		assertTrue(keys.release(cam,history,GLFW_KEY_S,0));
		assertTrue(cam.sy(0,0,0)<cam.sy(cam.x,cam.y,cam.z));
		assertFalse(keys.update(cam,history,50*MS));
		assertTrue(history.go(cam,false));
		assertEquals(start,cam.snapshot());
		keys.press(cam,GLFW_KEY_S,0,50*MS);
		keys.release(null,history,GLFW_KEY_S,51*MS);
		assertEquals(start,cam.snapshot());
		assertFalse(history.go(cam,false));
	}

	@Test void diagonalSpeedMatchesSingleKeyAcrossFramesAndRepeatedPresses() {
		cam.orbit=true;
		cam.layout(320,200);
		cam.rotate(83,15);
		cam.pin(new BlockPos(2,3,4));
		for (boolean perspective:new boolean[]{false,true}) {
			cam.projection(perspective);
			var start=cam.snapshot();
			var p=cam.pivot();
			double x=cam.sx(p.getX(),p.getY(),p.getZ()), y=cam.sy(p.getX(),p.getY(),p.getZ());
			assertTrue(keys.press(cam,GLFW_KEY_W,0,0));
			keys.update(cam,history,50*MS);
			double distance=cam.sy(p.getX(),p.getY(),p.getZ())-y;
			assertTrue(distance>0);
			assertTrue(keys.release(cam,history,GLFW_KEY_W,50*MS));
			assertTrue(history.go(cam,false));
			keys.press(cam,GLFW_KEY_W,0,0);
			keys.press(cam,GLFW_KEY_D,0,0);
			keys.update(cam,history,20*MS);
			keys.press(cam,GLFW_KEY_D,0,35*MS);
			keys.update(cam,history,50*MS);
			assertEquals(x-distance/Math.sqrt(2),cam.sx(p.getX(),p.getY(),p.getZ()),1e-8);
			assertEquals(y+distance/Math.sqrt(2),cam.sy(p.getX(),p.getY(),p.getZ()),1e-8);
			keys.release(cam,history,GLFW_KEY_W,50*MS);
			keys.release(cam,history,GLFW_KEY_D,50*MS);
			assertFalse(keys.update(cam,history,80*MS));
			assertTrue(history.go(cam,false));
			assertEquals(start,cam.snapshot());
		}
	}

	@Test void oppositeKeysCancelAndOnlyTheRemainingKeyMovesOnRelease() {
		cam.align(0,1);
		cam.finishTransition();
		var start=cam.snapshot();
		keys.press(cam,GLFW_KEY_S,0,0);
		keys.press(cam,GLFW_KEY_W,0,0);
		assertFalse(keys.update(cam,history,30*MS));
		assertEquals(start,cam.snapshot());
		assertFalse(history.go(cam,false));
		keys.release(cam,history,GLFW_KEY_W,30*MS);
		assertTrue(keys.update(cam,history,60*MS));
		assertTrue(cam.y<start.y());
		assertEquals(start.x(),cam.x);
		assertEquals(start.z(),cam.z);
	}

	@Test void onlyPlainKeysMoveTheActive3dCameraAndInterruptionsCancelTheHold() {
		assertFalse(keys.press(cam,GLFW_KEY_A,0,0));
		cam.orbit=true;
		cam.layout(320,200);
		assertFalse(keys.press(cam,GLFW_KEY_A,GLFW_MOD_CONTROL,0));
		assertFalse(keys.press(cam,GLFW_KEY_D,GLFW_MOD_SHIFT,0));
		assertFalse(keys.press(cam,GLFW_KEY_W,GLFW_MOD_ALT,0));
		assertFalse(keys.press(cam,GLFW_KEY_P,0,0));
		var other=new MapCamera();
		other.orbit=true;
		var start=cam.snapshot();
		for (MapCamera target:new MapCamera[]{other,null}) {
			assertTrue(keys.press(cam,GLFW_KEY_A,0,0));
			assertFalse(keys.update(target,history,20*MS));
			assertFalse(keys.update(cam,history,40*MS));
			assertEquals(start,cam.snapshot());
		}
	}
}
