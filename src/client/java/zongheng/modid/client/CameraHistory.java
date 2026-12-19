package zongheng.modid.client;

import java.util.ArrayDeque;

final class CameraHistory {
	private final ArrayDeque<MapCamera.State> past=new ArrayDeque<>(),future=new ArrayDeque<>();
	void clear() { past.clear(); future.clear(); }
	void mark(MapCamera cam) {
		cam.finishTransition();
		var state=cam.snapshot();
		if (state.equals(past.peek())) return;
		past.push(state);
		if (past.size()>40) past.removeLast();
		future.clear();
	}
	boolean go(MapCamera cam,boolean forward) {
		var from=forward?future:past;
		cam.finishTransition();
		while (!from.isEmpty() && from.peek().equals(cam.snapshot())) from.pop();
		if (from.isEmpty()) return false;
		(forward?past:future).push(cam.snapshot());
		cam.restore(from.pop());
		return true;
	}
}
