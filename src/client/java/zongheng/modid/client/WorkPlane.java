package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Point;
import java.util.List;

enum WorkPlane {
	AUTO("自动"),XZ("XZ"),XY("XY"),YZ("YZ"),TRACK("沿线");
	final String title;
	WorkPlane(String title) { this.title=title; }

	int normal(MapCamera cam,List<Point> points,int leg) {
		return switch(this) {
			case AUTO -> cam.side() ? Math.abs(Math.sin(cam.yaw()))>.707?0:2 : 1;
			case XZ -> 1;
			case XY -> 2;
			case YZ -> 0;
			case TRACK -> {
				if (leg<0 || leg+1>=points.size()) yield 2;
				var a=points.get(leg);
				var b=points.get(leg+1);
				yield a.pos().getZ()==b.pos().getZ() || a.pos().getX()!=b.pos().getX() && a.xFirst()?2:0;
			}
		};
	}

	static String name(int normal) { return normal==0?"YZ":normal==1?"XZ":"XY"; }

	static BlockPos project(MapCamera cam,double x,double y,int axis,BlockPos anchor) {
		if (axis==1) return cam.canProject(x,y,anchor.getY())?cam.ground(x,y,anchor.getY()):null;
		return cam.onPlane(x,y,axis,axis==0?anchor.getX():anchor.getZ());
	}
}
