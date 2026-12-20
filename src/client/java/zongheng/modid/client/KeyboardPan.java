package zongheng.modid.client;

import java.util.HashSet;
import java.util.Set;

import static org.lwjgl.glfw.GLFW.*;

/** One continuous hold is one entry in the active viewport's camera history. */
final class KeyboardPan {
	private static final double PIXELS_PER_SECOND=200;
	private static final long MIN_TAP_NANOS=10_000_000L;
	private final Set<Integer> held=new HashSet<>();
	private MapCamera target;
	private long lastFrame;
	private boolean moved,firstFrame;

	boolean active() { return target!=null; }

	boolean press(MapCamera cam,int key,int modifiers,long now) {
		if (cam==null || !cam.orbit || (modifiers & (GLFW_MOD_SHIFT|GLFW_MOD_CONTROL|GLFW_MOD_ALT|GLFW_MOD_SUPER))!=0)
			return false;
		if (key!=GLFW_KEY_W && key!=GLFW_KEY_A && key!=GLFW_KEY_S && key!=GLFW_KEY_D) return false;
		if (target!=cam) {
			clear();
			target=cam;
			lastFrame=now;
			firstFrame=true;
		}
		held.add(key);
		return true;
	}

	boolean release(MapCamera cam,CameraHistory history,int key,long now) {
		if (!held.contains(key)) return false;
		// Both events can arrive in the same frame. Give a tap at least two GUI pixels.
		if (firstFrame) now=Math.max(now,lastFrame+MIN_TAP_NANOS);
		update(cam,history,now);
		held.remove(key);
		if (held.isEmpty()) clear();
		return true;
	}

	void clear() {
		held.clear();
		target=null;
		moved=false;
	}

	boolean update(MapCamera cam,CameraHistory history,long now) {
		if (target==null) return false;
		if (cam!=target || !cam.orbit) {
			clear();
			return false;
		}
		double seconds=Math.min(.1,(now-lastFrame)/1_000_000_000.0);
		lastFrame=now;
		firstFrame=false;
		// pan takes the drag of the scene, opposite to the camera's movement.
		int dx=(held.contains(GLFW_KEY_A)?1:0)-(held.contains(GLFW_KEY_D)?1:0);
		int dy=(held.contains(GLFW_KEY_W)?1:0)-(held.contains(GLFW_KEY_S)?1:0);
		if (seconds<=0 || dx==0 && dy==0) return false;
		if (!moved && history!=null) history.mark(cam);
		moved=true;
		double step=PIXELS_PER_SECOND*seconds/Math.hypot(dx,dy);
		cam.pan(dx*step,dy*step);
		return true;
	}
}
