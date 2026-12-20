package zongheng.modid.client;

import zongheng.modid.Wire;
import java.util.*;
import java.io.IOException;
import java.nio.file.*;

record Workspace(int count,int active,double ratio,double rows,List<MapCamera.State> cameras,List<WorkPlane> planes,
		boolean syncPivot,boolean syncFocus,boolean crosshair,boolean beginner,Map<Integer,Integer> keys,
		boolean stacked,boolean clickFocus,boolean stats,boolean adaptive,int detailDistance) {
	Workspace {
		// Older layouts have no distance setting.
		if (detailDistance<MapCamera.DEFAULT_DETAIL || detailDistance>MapCamera.MAX_DETAIL)
			detailDistance=MapCamera.DEFAULT_DETAIL;
		if (count!=1 && count!=2 && count!=4 || active<0 || active>=count || cameras.size()!=4 || planes.size()!=4
			|| !Double.isFinite(ratio) || !Double.isFinite(rows)) throw new IllegalArgumentException("布局无效");
		cameras=List.copyOf(cameras);
		planes=List.copyOf(planes);
		keys=Map.copyOf(keys);
		for (var c:cameras) if (!Double.isFinite(c.x()+c.y()+c.z()+c.yaw()+c.pitch()+c.zoom()) || c.zoom()<=0)
			throw new IllegalArgumentException("相机数据异常");
	}

	static Workspace load(Path file) throws IOException {
		if (file==null || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return null;
		try (var in=Files.newInputStream(file)) { return Wire.read(in,Workspace.class,65536); }
	}
}
