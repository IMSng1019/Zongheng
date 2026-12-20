package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import java.util.*;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceTest {
	@Test void oldWorkspacesDefaultToThreeTimesDetailWithoutChangingTheCamera() {
		var state=new MapCamera().snapshot();
		var layout=new Workspace(1,0,.5,.5,Collections.nCopies(4,state),Collections.nCopies(4,WorkPlane.AUTO),
			false,false,true,false,Map.of(),false,false,false,true,8);
		var json=Wire.JSON.toJsonTree(layout).getAsJsonObject();
		assertEquals(8,Wire.JSON.fromJson(json,Workspace.class).detailDistance());
		json.remove("detailDistance");
		var restored=Wire.JSON.fromJson(json,Workspace.class);
		assertEquals(3,restored.detailDistance());
		assertEquals(state,restored.cameras().get(0));
	}

	@Test void lowerWindowHasItsOwnPickingAndProjection() {
		var cam=new MapCamera();
		cam.layout(204,180,200,150);
		var p=new BlockPos(22,68,7);
		cam.focus(p);
		assertEquals(255,cam.py(p));
		assertFalse(cam.inside(260,179));
		assertTrue(cam.inside(260,180));
		assertEquals(p,cam.ground(cam.px(p),cam.py(p),68));
	}

	@Test void sidePlaneMapsHeightAndLocksTheChosenDepth() {
		var cam=new MapCamera();
		cam.layout(400,300);
		cam.restore(new MapCamera.State(0,64,0,10,0,0,true,false,null));
		var p=new BlockPos(5,69,7);
		assertEquals(p,cam.onPlane(cam.px(p),cam.py(p),2,7));
		assertNull(cam.onPlane(cam.px(p),cam.py(p),1,64));
		cam.restore(new MapCamera.State(0,64,0,10,Math.PI/2,0,true,true,null));
		assertEquals(p,cam.onPlane(cam.px(p),cam.py(p),0,5));
	}

	@Test void historyIsBoundedAndSurvivesSaving(@TempDir Path dir) {
		var history=new LocalDrafts(dir,m->fail(m));
		for (int i=0;i<15;i++) {
			var d=new Draft("线路"+i,"default",0,List.of(),Map.of(),Map.of());
			history.checkpoint(null,d);
			history.checkpoint(null,d);
		}
		history.saved();
		var restored=new LocalDrafts(dir,m->fail(m));
		assertEquals(12,restored.history().size());
		assertEquals("线路14",restored.history().get(0).draft().title());
		assertTrue(restored.available().isEmpty());
	}

	@Test void cameraHistoryRestoresBothDirections() {
		var cam=new MapCamera();
		var h=new CameraHistory();
		var initial=cam.snapshot();
		h.mark(cam);
		cam.focus(new BlockPos(9,60,7));
		var after=cam.snapshot();
		assertTrue(h.go(cam,false));
		assertEquals(initial,cam.snapshot());
		assertTrue(h.go(cam,true));
		assertEquals(after,cam.snapshot());
	}
}
