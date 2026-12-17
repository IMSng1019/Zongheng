package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.template.Template;
import java.util.*;

import static zongheng.modid.client.ToolScreen.*;

/** Renders control geometry and resolves hit positions against the same camera and route. */
final class RouteCanvas {
	private final Editor screen;
	private final MapCamera cam;
	private final RouteDraft edit;
	private final Clip clip;
	private final Map<String,List<Template>> sets;

	RouteCanvas(Editor screen,MapCamera cam,RouteDraft edit,Clip clip,Map<String,List<Template>> sets) {
		this.screen=screen;
		this.cam=cam;
		this.edit=edit;
		this.clip=clip;
		this.sets=sets;
	}

	void handles(List<Point> displayed,boolean previous,boolean editable,Map<BlockPos,String> junctions) {
		var g=screen.g;
		for (int i = 0; i < displayed.size(); i++) {
			Point p = displayed.get(i);
			if (!clip.contains(p.pos())) continue;
			int a = cam.px(p.pos()), b = cam.py(p.pos());
			int color = !previous && edit.includes(i) ? GOLD : p.station() ? Blueprint.KEEP : WHITE;
			g.fill(a-4,b-4,a+5,b+5,INK);
			g.fill(a-3,b-3,a+4,b+4,color);
			if (i == edit.selected || cam.zoom >= 2) screen.text((p.station() ? "站" : "") + (i+1),a+5,b+2,color);
			if (edit.selected == i && cam.orbit && editable) {
				g.fill(a,b-24,a+1,b-4,GOLD);
				g.fill(a-3,b-27,a+4,b-20,GOLD);
				screen.text("Y " + p.pos().getY(),a+5,b-26,GOLD);
			}
		}
		for (var e : junctions.entrySet()) {
			if (!clip.contains(e.getKey())) continue;
			int a = cam.px(e.getKey()), b = cam.py(e.getKey());
			g.drawBorder(a-6,b-6,13,13,GOLD);
			screen.text(e.getValue().isBlank() ? "命名" : e.getValue(),a+7,b-8,GOLD);
		}
	}

	BlockPos bend(Point from, Point to, boolean alternate) {
		var a = from.pos();
		var b = to.pos();
		boolean horizontal = from.xFirst() ^ alternate;
		int y = (Math.abs(b.getX()-a.getX())>=Math.abs(b.getZ()-a.getZ()))==horizontal ? b.getY() : a.getY();
		if (b.getX()==a.getX() || b.getZ()==a.getZ()) return a;
		return horizontal ? new BlockPos(b.getX(),y,a.getZ()) : new BlockPos(a.getX(),y,b.getZ());
	}

	void lines(List<Point> path, boolean previous) {
		var g=screen.g;
		for (int i=0; i+1<path.size(); i++) {
			Point a=path.get(i), b=path.get(i+1);
			var turn = bend(a,b,false);
			if (!previous && (edit.selected == i || edit.selected == i + 1) &&
					a.pos().getX()!=b.pos().getX() && a.pos().getZ()!=b.pos().getZ()) {
				var alt = bend(a,b,true);
				cam.line(g,a.pos(),alt,1,0xa5fcbf60);
				cam.line(g,alt,b.pos(),1,0xa5fcbf60);
			}
			int c = previous ? RED : edit.selected == i && edit.segment ? GOLD : 0xd46bffe0;
			cam.line(g,a.pos(),turn,previous ? 1 : 1.8,c);
			cam.line(g,turn,b.pos(),previous ? 1 : 1.8,c);
		}
	}

	void reference(List<BlockPos> points) {
		for (int i=1;i<points.size();i++) {
			var a=points.get(i-1);
			var b=points.get(i);
			if (!clip.contains(a) && !clip.contains(b)) continue;
			cam.line(screen.g,a,b,2.2,0xd674b5ff);
		}
	}

	/** Only the server's center line is used. Straight compressed runs are interpolated in block space. */
	BlockPos snapReference(List<BlockPos> path,double x,double y) {
		BlockPos best=null;
		double distance=Math.max(5,cam.zoom*.72);
		for (int i=1;i<path.size();i++) {
			var a=path.get(i-1);
			var b=path.get(i);
			int dx=b.getX()-a.getX(),dy=b.getY()-a.getY(),dz=b.getZ()-a.getZ();
			int length=Math.max(Math.abs(dx),Math.abs(dz));
			if (length==0 || dx!=0 && dz!=0) continue;
			double ax=cam.sx(a.getX(),a.getZ()),ay=cam.sy(a.getX(),a.getY(),a.getZ());
			double u=cam.sx(b.getX(),b.getZ())-ax, v=cam.sy(b.getX(),b.getY(),b.getZ())-ay;
			double t=((x-ax)*u+(y-ay)*v)/Math.max(1e-10,u*u+v*v);
			int n=(int)Math.round(Math.min(1,Math.max(0,t))*length);
			var p=a.add(Integer.signum(dx)*n,(int)Math.round((double)n*dy/length),Integer.signum(dz)*n);
			if (!clip.contains(p)) continue;
			double d=Math.hypot(cam.sx(p.getX(),p.getZ())-x,cam.sy(p.getX(),p.getY(),p.getZ())-y);
			if (d<distance) { distance=d; best=p; }
		}
		return best;
	}

	void selectBox(double x0,double y0,double x1,double y1,boolean extend) {
		if (!extend) edit.select(-1,false);
		for (int i=0;i<edit.points.size();i++) {
			var p=edit.points.get(i).pos();
			if (!clip.contains(p) || edit.includes(i)) continue;
			int x=cam.px(p), y=cam.py(p);
			if (x>=Math.min(x0,x1) && x<=Math.max(x0,x1) && y>=Math.min(y0,y1) && y<=Math.max(y0,y1))
				edit.toggle(i);
		}
	}

	// Snap to the actual surveyed height. During a drag the neighboring legs move too.
	BlockPos snapToRoute(View view,double x,double y,boolean moving) {
		for (var snap:snappable(view,x,y)) {
			int i=snap.leg();
			if (moving && (edit.includes(i) || edit.includes(i+1))) continue;
			return snap.pos();
		}
		return null;
	}

	BlockPos align(BlockPos target,int index) {
		int limit=(int)Math.min(6,Math.floor(6/cam.zoom));
		int dx=limit+1, dz=limit+1;
		int x=target.getX(), z=target.getZ();
		for (int i=0;i<edit.points.size();i++) {
			if (index<edit.points.size() && edit.includes(i)) continue;
			BlockPos p=edit.points.get(i).pos();
			int u=Math.abs(p.getX()-target.getX()),v=Math.abs(p.getZ()-target.getZ());
			if (u<dx) { x=p.getX(); dx=u; }
			if (v<dz) { z=p.getZ(); dz=v; }
		}
		return new BlockPos(x,target.getY(),z);
	}

	record Snap(int leg,BlockPos pos,double distance,double depth) {}
	List<Snap> snappable(View view,double x,double y) {
		if(view==null || view.plan().centers().size()<2) return List.of();
		var centers=view.plan().centers();
		var candidates=new ArrayList<Snap>();
		int from=0;
		var points=view.info().draft().points();
		for (int i=0;i+1<points.size();i++) {
			BlockPos a=points.get(i).pos(), b=points.get(i+1).pos();
			int to=from+Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
			Snap best=null;
			for(int j=from;j<=to && j<centers.size();j++) {
				BlockPos p=centers.get(j);
				if(!clip.contains(p)) continue;
				double distance=Math.hypot(cam.sx(p.getX(),p.getZ())-x,cam.sy(p.getX(),p.getY(),p.getZ())-y);
				if(distance>Math.max(5,cam.zoom*.72)) continue;
				if(best==null || distance<best.distance) best=new Snap(i,p,distance,cam.depth(p));
			}
			if(best!=null) candidates.add(best);
			from=to;
		}
		candidates.sort(Comparator.comparingDouble(Snap::distance).thenComparing(Comparator.comparingDouble(Snap::depth).reversed()));
		return candidates;
	}

	void sketch() {
		var g=screen.g;
		if(edit.points.size()<2) return;
		int begin=edit.size()>1 ? 0 : Math.max(0, edit.selected-1);
		for(int i=begin;i<edit.points.size()-1;i++) {
			if (!edit.includes(i) && !edit.includes(i+1) && !(edit.segment && i==edit.selected+1)) continue;
			Point a=edit.points.get(i),b=edit.points.get(i+1);
			BlockPos turn=bend(a,b,false);
			sketchLeg(a.pos(),turn,edit.presetAt(i));
			sketchLeg(turn,b.pos(),edit.presetAt(i));
		}
		if (edit.selected<0) return;
		for(int i=begin; i<edit.points.size();i++) {
			if (!edit.includes(i) && !edit.includes(i-1) && !edit.includes(i+1)) continue;
			Point p=edit.points.get(i);
			if (!p.station() && p.junction().isEmpty()) continue;
			var kind=p.station()?zongheng.modid.template.Kind.STATION:zongheng.modid.template.Kind.JUNCTION;
			var selectedName=edit.choices.getOrDefault(kind.name(),edit.choices.get("@prefer."+kind.name()));
			for (Template t:sets.getOrDefault(edit.presetAt(Math.min(i,edit.points.size()-2)),List.of())) {
				if(t.kind()!=kind || (t.width()!=edit.gauge && !(edit.gauge>0 && t.width()==-1))) continue;
				if(selectedName!=null && !selectedName.equals(t.name())) continue;
				int dx=t.sizeX()/2,dz=t.sizeZ()/2;
				var end=edit.points.get(i==edit.points.size()-1?i-1:i+1).pos();
				if (!t.ports().isEmpty() && (t.ports().get(0).outward().getOffsetX()!=0)!=(end.getX()!=p.pos().getX())) {
					int swap=dx; dx=dz; dz=swap;
				}
				var p0=p.pos().add(-dx,0,-dz); var p1=p.pos().add(dx,0,-dz);
				var p2=p.pos().add(dx,0,dz); var p3=p.pos().add(-dx,0,dz);
				cam.line(g,p0,p1,2,GOLD); cam.line(g,p1,p2,2,GOLD);
				cam.line(g,p2,p3,2,GOLD); cam.line(g,p3,p0,2,GOLD);
				break;
			}
		}
	}

	private void sketchLeg(BlockPos a,BlockPos b,String preset) {
		var g=screen.g;
		int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		if(length==0) return;
		int radius=edit.gauge==0?1:edit.gauge/2;
		for(int side: new int[]{-radius,radius}) {
			int x=a.getX()==b.getX()?side:0,z=x==0?side:0;
			var from=a.add(x,0,z); var to=b.add(x,0,z);
			cam.line(g,from,to,1.8,GOLD);
			cam.line(g,from.up(3),to.up(3),1,0x997dc4fc);
		}
		int dy=Math.abs(a.getY()-b.getY());
		if(dy>0) {
			String template=edit.choices.getOrDefault("SLOPE",edit.choices.getOrDefault("@prefer.SLOPE",""));
			int run=0;
			int best=-1;
			for(Template t:sets.getOrDefault(preset,List.of())) {
				if(t.kind()!=zongheng.modid.template.Kind.SLOPE || t.width()!=edit.gauge || t.rise()==0) continue;
				if(!template.isEmpty() && !template.equals(t.name())) continue;
				int priority=t.grade()>0 ? 2 : t.quarterSlope()?1:0;
				if(priority>best) {
					int rate=t.grade()>0?t.grade():t.quarterSlope()?4:0;
					run=rate>0?rate*dy:(int)Math.ceil((double)t.run()*dy/t.rise());
					best=priority;
				}
			}
			screen.text("升降 "+dy+" · 水平 "+length+(run>0?" · 约需 "+run:""),(cam.px(a)+cam.px(b))/2,(cam.py(a)+cam.py(b))/2-14,run>length?RED:GOLD);
		}
	}

	boolean hit(double x, double y, BlockPos p, int dy) {
		return Math.hypot(x - cam.px(p),y - cam.py(p) - dy) < 7;
	}

	boolean near(double x,double y,BlockPos a,BlockPos b) {
		double ax=cam.px(a),ay=cam.py(a), dx=cam.px(b)-ax, dy=cam.py(b)-ay;
		if (dx==0 && dy==0) return false;
		double t = Math.min(1,Math.max(0,((x-ax)*dx+(y-ay)*dy)/(dx*dx+dy*dy)));
		return Math.hypot(ax+dx*t-x,ay+dy*t-y)<4;
	}

}
