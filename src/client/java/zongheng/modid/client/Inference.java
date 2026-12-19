package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Point;
import zongheng.modid.client.RouteTools.Axis;

import java.util.*;

import static zongheng.modid.client.RouteTools.*;

/** Guides are local drafting aids. They never become control points or part of a server request. */
final class Inference {
	enum Snap {
		END("端点"), BEND("拐点"), MID("中点"), FOOT("垂足"), CENTER("中心线"), REFERENCE("参考线"),
		CROSS("延长线交点"), EXTEND("延长对齐"), EQUAL("等距"), HEIGHT("同高度"), GUIDE("辅助线");
		final String label;
		Snap(String label) { this.label=label; }
	}

	// A guide carries its line direction; PLANE is a standalone point.
	record Guide(BlockPos origin,Axis along) {
		String title() { return (along==Axis.PLANE?"点":along+" 线")+" · "+origin.toShortString(); }
		boolean accepts(Axis axis) { return along!=axis; }
	}

	record Match(BlockPos pos,int leg,Snap type,BlockPos guide) {}
	private record Ray(BlockPos origin,Axis along,int leg,BlockPos end) {
		boolean covers(BlockPos p) {
			int a=component(origin,along),b=component(end,along),u=component(p,along);
			return leg>=0 && u>=Math.min(a,b) && u<=Math.max(a,b);
		}
	}

	final EnumSet<Snap> enabled=EnumSet.allOf(Snap.class);
	final List<Guide> guides=new ArrayList<>();
	boolean visible=true,locked;
	int radius=7;
	private BlockPos tracked,candidate;
	private long since;
	private final RouteDraft edit;
	private final RouteLayers layers;
	private final Clip clip;

	Inference(RouteDraft edit,RouteLayers layers,Clip clip) {
		this.edit=edit;
		this.layers=layers;
		this.clip=clip;
	}

	void reset() {
		guides.clear();
		visible=true;
		locked=false;
		tracked=candidate=null;
	}

	void add(Guide guide) {
		if (locked) throw new IllegalArgumentException("请先解锁辅助线");
		if (guides.contains(guide)) return;
		if (guides.size()>=64) throw new IllegalArgumentException("最多保留 64 个辅助对象");
		guides.add(guide);
		visible=true;
	}

	void ruler(Rulers.Span span) {
		var a=span.a();
		var b=span.b();
		if (a.getY()==b.getY() && (a.getX()==b.getX() || a.getZ()==b.getZ())) {
			add(new Guide(a,a.getX()==b.getX()?Axis.Z:Axis.X));
		} else {
			if (guides.size()>62) throw new IllegalArgumentException("请先移除部分辅助对象");
			add(new Guide(a,Axis.PLANE));
			add(new Guide(b,Axis.PLANE));
		}
	}

	void parallel(int offset) {
		int leg=edit.leg();
		if (leg<0 || !layers.leg(leg) || RouteTools.elbow(edit.points,leg)!=null)
			throw new IllegalArgumentException("请先选择一条直线");
		if (Math.abs((long)offset)>32000) throw new IllegalArgumentException("偏移最多 32000 格");
		var a=edit.points.get(leg).pos();
		var b=edit.points.get(leg+1).pos();
		if (a.getY()!=b.getY()) throw new IllegalArgumentException("请选择水平直线");
		boolean x=a.getZ()==b.getZ();
		add(new Guide(a.add(x?0:offset,0,x?offset:0),x?Axis.X:Axis.Z));
	}

	void hover(BlockPos p,long now) {
		if (!Objects.equals(candidate,p)) {
			candidate=p;
			since=now;
		} else if (p!=null && now-since>=350) tracked=p;
	}

	void clearTracking() { tracked=candidate=null; }

	private static double distance(MapCamera cam,BlockPos p,double x,double y) {
		return Math.hypot(cam.sx(p.getX(),p.getY(),p.getZ())-x,cam.sy(p.getX(),p.getY(),p.getZ())-y);
	}

	private boolean onScreen(MapCamera cam,BlockPos p) {
		return clip.contains(p) && cam.visible(p) && cam.inside(cam.px(p),cam.py(p));
	}

	private boolean usable(Guide g) { return visible && enabled.contains(Snap.GUIDE) && clip.contains(g.origin); }

	private final class Pick {
		private final BlockPos from,raw;
		private final MapCamera cam;
		private final double x,y;
		private double distance=radius;
		private Match match;
		private Ray across,along;
		private double nearX=Double.POSITIVE_INFINITY,nearZ=Double.POSITIVE_INFINITY;

		Pick(MapCamera cam,BlockPos from,BlockPos raw,double x,double y) {
			this.cam=cam;
			this.from=from;
			this.raw=raw;
			this.x=x;
			this.y=y;
		}

		private void offer(BlockPos p,int leg,Snap type,BlockPos guide) {
			if (!enabled.contains(type) || p.equals(from) || from!=null && p.getY()!=from.getY() || !onScreen(cam,p)) return;
			double d=distance(cam,p,x,y);
			if (d>distance || match!=null && d>=distance) return;
			distance=d;
			match=new Match(p,leg,type,guide);
		}

		private void line(BlockPos a,BlockPos b,int leg,Axis axis) {
			if (a.getY()!=b.getY() || a.getY()!=raw.getY()) return;
			Axis normal=axis==Axis.X?Axis.Z:Axis.X;
			BlockPos onLine=aligned(raw,a,normal);
			double d=distance(cam,onLine,x,y);
			if (axis==Axis.X && d<nearZ) { nearZ=d; across=new Ray(a,axis,leg,b); }
			if (axis==Axis.Z && d<nearX) { nearX=d; along=new Ray(a,axis,leg,b); }
			if (leg<0) {
				offer(onLine,-1,Snap.GUIDE,a);
				return;
			}
			int n=component(b,axis)-component(a,axis);
			if (Math.abs(n)<2) return;
			// Odd lengths have two center blocks. Either may be the closer snap.
			offer(a.add(vector(axis,n/2)),leg,Snap.MID,null);
			if (n%2!=0) offer(b.add(vector(axis,-n/2)),leg,Snap.MID,null);
			if (from==null || !enabled.contains(Snap.FOOT)) return;
			var foot=aligned(from,a,normal);
			int u=component(foot,axis)-component(a,axis);
			if (Integer.signum(u)==Integer.signum(n) && Math.abs(u)<Math.abs(n)) offer(foot,leg,Snap.FOOT,null);
		}

		private void cross() {
			if (across==null || along==null || !enabled.contains(Snap.CROSS)) return;
			var p=aligned(across.origin,along.origin,Axis.X);
			int leg=across.covers(p)?across.leg:along.covers(p)?along.leg:-1;
			if (leg<0 && !enabled.contains(Snap.EXTEND)) return;
			offer(p,leg,Snap.CROSS,across.origin);
		}
	}

	Match resolve(MapCamera cam,BlockPos from,BlockPos raw,double x,double y) {
		var pick=new Pick(cam,from,raw,x,y);
		for (int i=0;i+1<edit.points.size();i++) {
			if (!layers.leg(i)) continue;
			var a=edit.points.get(i);
			var b=edit.points.get(i+1);
			var bend=RouteCanvas.bend(a,b,false);
			if (!bend.equals(a.pos())) pick.line(a.pos(),bend,i,a.xFirst()?Axis.X:Axis.Z);
			if (!bend.equals(b.pos())) pick.line(bend,b.pos(),i,bend.getX()==b.pos().getX()?Axis.Z:Axis.X);
		}
		for (var guide:guides) if (usable(guide)) {
			if (guide.along==Axis.PLANE) pick.offer(guide.origin,-1,Snap.GUIDE,guide.origin);
			else pick.line(guide.origin,guide.origin,-1,guide.along);
		}
		pick.cross();
		return pick.match;
	}

	// This step refines a one-axis displacement; it can never introduce a second axis.
	BlockPos alignment(MapCamera cam,List<Point> points,BlockPos origin,BlockPos next,Axis axis) {
		if (axis==Axis.Y && !enabled.contains(Snap.HEIGHT)) return null;
		int limit=(int)Math.min(6,Math.floor(radius/Math.max(.001,cam.scaleAt(next))));
		BlockPos best=null;
		if (enabled.contains(Snap.EXTEND) || axis==Axis.Y) {
			if (tracked!=null && tracked.getY()==origin.getY() && axis!=Axis.Y &&
					component(tracked,axis)!=component(origin,axis) &&
					Math.abs(component(tracked,axis)-component(next,axis))<=limit) return tracked;
			for (int i=0;i<points.size();i++) {
				if (!layers.handle(i)) continue;
				var p=points.get(i).pos();
				if (!clip.contains(p) || axis!=Axis.Y && p.getY()!=origin.getY()) continue;
				if (component(p,axis)==component(origin,axis)) continue;
				int d=Math.abs(component(p,axis)-component(next,axis));
				if (d<=limit) { best=p; limit=d-1; }
			}
		}
		for (var g:guides) {
			if (!usable(g) || !g.accepts(axis) || axis!=Axis.Y && g.origin.getY()!=origin.getY()) continue;
			if (component(g.origin,axis)==component(origin,axis)) continue;
			int d=Math.abs(component(g.origin,axis)-component(next,axis));
			if (d<=limit) { best=g.origin; limit=d-1; }
		}
		return best;
	}

	BlockPos equalStep(MapCamera cam,int index,BlockPos next,Axis axis) {
		if (!enabled.contains(Snap.EQUAL) || index<1 || !layers.leg(index-1)) return null;
		var origin=edit.points.get(index).pos();
		var previous=RouteTools.elbow(edit.points,index-1);
		if (previous==null) previous=edit.points.get(index-1).pos();
		if (previous.getY()!=origin.getY()) return null;
		int n=previous.getManhattanDistance(origin),delta=component(next,axis)-component(origin,axis);
		if (n==0 || delta==0 || Math.abs(Math.abs(delta)-n)*cam.scaleAt(next)>radius) return null;
		return origin.add(vector(axis,Integer.signum(delta)*n));
	}

	void draw(Editor e,MapCamera cam) {
		if (visible) for (Guide guide:guides) if (clip.contains(guide.origin)) {
			if (guide.along!=Axis.PLANE) drawLine(e,cam,guide.origin,guide.along,0x995eacff);
			if (onScreen(cam,guide.origin)) {
				int x=cam.px(guide.origin),y=cam.py(guide.origin);
				e.g.drawBorder(x-3,y-3,7,7,0xff78adff);
			}
		}
		if (tracked!=null && enabled.contains(Snap.EXTEND) && clip.contains(tracked)) {
			drawLine(e,cam,tracked,Axis.X,0x99ff8070);
			drawLine(e,cam,tracked,Axis.Z,0x9978adff);
		}
	}

	private void drawLine(Editor e,MapCamera cam,BlockPos origin,Axis axis,int color) {
		// Keep endpoints local to the camera so world-border views retain pixel precision.
		int half=(int)Math.min(64000000,Math.max(256,Math.hypot(cam.width(),cam.height())*6/cam.zoom));
		int center=(int)Math.round(axis==Axis.X?cam.x:cam.z);
		int k=axis==Axis.X?0:2;
		int low=Math.max(clip.min[k],center-half), high=Math.min(clip.max[k],center+half);
		if (low>=high) return;
		cam.line(e.g,origin.add(vector(axis,low-component(origin,axis))),
			origin.add(vector(axis,high-component(origin,axis))),1,color);
	}
}
