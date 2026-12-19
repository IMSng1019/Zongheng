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
	final RouteLayers layers;
	private final Map<String,List<Template>> sets;
	private static final int MAX_SKETCH_LENGTH=32000;

	RouteCanvas(Editor screen,MapCamera cam,RouteDraft edit,Clip clip,Map<String,List<Template>> sets) {
		this.screen=screen;
		this.cam=cam;
		this.edit=edit;
		this.clip=clip;
		this.layers=screen==null?new RouteLayers(edit,clip):screen.layers;
		this.sets=sets;
	}

	void handles(List<Point> displayed,boolean previous,Map<BlockPos,String> junctions) {
		var g=screen.g;
		var seen=new HashSet<BlockPos>();
		for (int i = 0; i < displayed.size(); i++) {
			Point p = displayed.get(i);
			if (!clip.contains(p.pos()) || !cam.visible(p.pos()) || !previous && !layers.handle(i)) continue;
			int a = cam.px(p.pos()), b = cam.py(p.pos());
			if (!seen.add(p.pos())) {
				g.drawBorder(a-6,b-6,13,13,!previous&&edit.includes(i)?GOLD:TEAL);
				continue;
			}
			int color = !previous && edit.includes(i) ? GOLD : p.station() ? Blueprint.KEEP : WHITE;
			if (!previous && layers.locked(i)) color=MUTED;
			if (cam.blockScale() && !previous && edit.includes(i)) cam.frame(g,p.pos(),p.pos(),false,GOLD);
			g.fill(a-4,b-4,a+5,b+5,INK);
			g.fill(a-3,b-3,a+4,b+4,color);
			if ((!layers.junctions || !junctions.containsKey(p.pos())) && (i == edit.selected || cam.zoom >= 2))
				screen.text((p.station() ? "站" : "") + (i+1),a+5,b+2,color);
		}
		for (var e : junctions.entrySet()) {
			if (!layers.junction(e.getKey()) || !cam.visible(e.getKey())) continue;
			int a = cam.px(e.getKey()), b = cam.py(e.getKey());
			g.drawBorder(a-6,b-6,13,13,GOLD);
			screen.text(e.getValue().isBlank() ? "命名" : e.getValue(),a+7,b-8,GOLD);
		}
	}

	static BlockPos bend(Point from, Point to, boolean alternate) {
		var a = from.pos();
		var b = to.pos();
		boolean horizontal = from.xFirst() ^ alternate;
		int y = (Math.abs(b.getX()-a.getX())>=Math.abs(b.getZ()-a.getZ()))==horizontal ? b.getY() : a.getY();
		if (b.getX()==a.getX() || b.getZ()==a.getZ()) return a;
		return horizontal ? new BlockPos(b.getX(),y,a.getZ()) : new BlockPos(a.getX(),y,b.getZ());
	}

	void lines(List<Point> path, boolean previous, List<BlockPos> centers) {
		var g=screen.g;
		int from=0;
		for (int i=0; i+1<path.size(); i++) {
			Point a=path.get(i), b=path.get(i+1);
			if (b.branchStart()) { from++; continue; }
			int to=from+RouteDraft.length(a,b);
			if (!previous && !layers.leg(i)) { from=to; continue; }
			var turn = bend(a,b,false);
			if (!previous && (edit.selected == i || edit.selected == i + 1) &&
					a.pos().getX()!=b.pos().getX() && a.pos().getZ()!=b.pos().getZ()) {
				var alt = bend(a,b,true);
				cam.line(g,a.pos(),alt,1,0xa5fcbf60);
				cam.line(g,alt,b.pos(),1,0xa5fcbf60);
			}
			int c = previous ? RED : edit.selected == i && edit.segment ? GOLD : layers.color(i);
			if (!previous && layers.locked(i)) c=MUTED;
			if (cam.blockScale() && !centers.isEmpty() && to<centers.size()) {
				// Inclines can have long level approaches. Follow the same blocks used for snapping.
				for (int j=from;j<to;j++) {
					var p=centers.get(j);
					var q=centers.get(j+1);
					if (!clip.contains(p) || !clip.contains(q)) continue;
					if (cam.inside(cam.px(p),cam.py(p)) || cam.inside(cam.px(q),cam.py(q)))
						cam.line(g,p,q,1.2,c);
				}
			} else {
				cam.line(g,a.pos(),turn,previous ? 1 : 1.8,c);
				cam.line(g,turn,b.pos(),previous ? 1 : 1.8,c);
			}
			from=to;
		}
	}

	void reference(Line line) {
		if (!layers.references()) return;
		var points=line.path();
		for (int i=1;i<points.size();i++) {
			if (line.pathBreaks().contains(i)) continue;
			var a=points.get(i-1);
			var b=points.get(i);
			if (!clip.contains(a) && !clip.contains(b)) continue;
			cam.line(screen.g,a,b,2.2,0xd674b5ff);
		}
	}

	/** Only the server's center line is used. Straight compressed runs are interpolated in block space. */
	BlockPos snapReference(List<BlockPos> path,double x,double y) {
		return snapReference(path,Set.of(),x,y);
	}

	BlockPos snapReference(List<BlockPos> path,Set<Integer> breaks,double x,double y) {
		if (!layers.references()) return null;
		BlockPos best=null;
		double distance=Double.POSITIVE_INFINITY;
		for (int i=1;i<path.size();i++) {
			if (breaks.contains(i)) continue;
			var a=path.get(i-1);
			var b=path.get(i);
			int dx=b.getX()-a.getX(),dy=b.getY()-a.getY(),dz=b.getZ()-a.getZ();
			int length=Math.max(Math.abs(dx),Math.abs(dz));
			if (length==0 || dx!=0 && dz!=0) continue;
			double t=fraction(x,y,a,b);
			int n=(int)Math.round(Math.min(1,Math.max(0,t))*length);
			var p=a.add(Integer.signum(dx)*n,(int)Math.round((double)n*dy/length),Integer.signum(dz)*n);
			if (!clip.contains(p) || !cam.visible(p) || cam.blockScale() && !hit(x,y,p,0)) continue;
			double d=Math.hypot(cam.sx(p.getX(),p.getY(),p.getZ())-x,cam.sy(p.getX(),p.getY(),p.getZ())-y);
			if (d<distance && d<Math.max(5,cam.scaleAt(p)*.72)) { distance=d; best=p; }
		}
		return best;
	}

	void selectBox(double x0,double y0,double x1,double y1,boolean extend) {
		if (!extend) edit.select(-1,false);
		for (int i=0;i<edit.points.size();i++) {
			var p=edit.points.get(i).pos();
			if (!layers.handle(i) || layers.locked(i) || !cam.visible(p) || !clip.contains(p) || edit.includes(i)) continue;
			int x=cam.px(p), y=cam.py(p);
			if (x<Math.min(x0,x1) || x>Math.max(x0,x1) || y<Math.min(y0,y1) || y>Math.max(y0,y1)) continue;
			if (!cam.inside(x,y) || !layers.modeling.through && behindOtherHandle(i,x,y,p)) continue;
			edit.toggle(i);
		}
	}

	private boolean behindOtherHandle(int index,int x,int y,BlockPos p) {
		if (screen!=null && screen.modelOccludes(cam,x,y,p)) return true;
		for (int i=0;i<edit.points.size();i++) {
			if (i==index || !layers.handle(i)) continue;
			var q=edit.points.get(i).pos();
			if (!cam.visible(q) || !clip.contains(q) || cam.depth(q)<=cam.depth(p)) continue;
			if (Math.abs(cam.px(q)-x)<=4 && Math.abs(cam.py(q)-y)<=4) return true;
		}
		return false;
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
			if (!layers.handle(i) || index<edit.points.size() && edit.includes(i)) continue;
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
			if (points.get(i+1).branchStart()) { from++; continue; }
			BlockPos a=points.get(i).pos(), b=points.get(i+1).pos();
			int to=from+Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
			if (!layers.leg(i)) { from=to; continue; }
			Snap best=null;
			for(int j=from;j<=to && j<centers.size();j++) {
				BlockPos p=centers.get(j);
				if(!clip.contains(p) || !cam.visible(p)) continue;
				double radius=Math.max(5,cam.scaleAt(p)*.72);
				double dx=cam.sx(p.getX(),p.getY(),p.getZ())-x;
				if (Math.abs(dx)>radius) continue;
				double dy=cam.sy(p.getX(),p.getY(),p.getZ())-y;
				if (dx*dx+dy*dy>radius*radius || cam.blockScale() && !hit(x,y,p,0)) continue;
				double distance=Math.sqrt(dx*dx+dy*dy);
				if(best==null || distance<best.distance || distance==best.distance && cam.depth(p)>best.depth)
					best=new Snap(i,p,distance,cam.depth(p));
			}
			if(best!=null) candidates.add(best);
			from=to;
		}
		candidates.sort(Comparator.comparingDouble(Snap::distance).thenComparing(Comparator.comparingDouble(Snap::depth).reversed()));
		return candidates;
	}

	void sketch() {
		var g=screen.g;
		if(edit.points.size()<2 || !layers.lines()) return;
		int begin=edit.size()>1 ? 0 : Math.max(0, edit.selected-1);
		for(int i=begin;i<edit.points.size()-1;i++) {
			if (!edit.includes(i) && !edit.includes(i+1) && !(edit.segment && i==edit.selected+1)) continue;
			Point a=edit.points.get(i),b=edit.points.get(i+1);
			if (b.branchStart() || !layers.leg(i)) continue;
			BlockPos turn=bend(a,b,false);
			var start=a.pos();
			var end=b.pos();
			if (turn.equals(start)) sketchLeg(start,end,edit.presetAt(i),0,0);
			else {
				int incoming=Integer.signum(turn.getX()-start.getX()+turn.getZ()-start.getZ());
				int outgoing=Integer.signum(end.getX()-turn.getX()+end.getZ()-turn.getZ());
				sketchLeg(start,turn,edit.presetAt(i),0,outgoing);
				sketchLeg(turn,end,edit.presetAt(i),incoming,0);
			}
		}
		if (edit.selected<0) return;
		for(int i=begin; i<edit.points.size();i++) {
			if (!edit.includes(i) && !edit.includes(i-1) && !edit.includes(i+1)) continue;
			Point p=edit.points.get(i);
			if (!layers.handle(i)) continue;
			if (!p.station() && p.junction().isEmpty()) continue;
			var kind=p.station()?zongheng.modid.template.Kind.STATION:zongheng.modid.template.Kind.JUNCTION;
			var selectedName=edit.choices.getOrDefault(kind.name(),edit.choices.get("@prefer."+kind.name()));
			for (Template t:sets.getOrDefault(edit.presetAt(edit.end(i)?i-1:i),List.of())) {
				if(t.kind()!=kind || (t.width()!=edit.gauge && !(edit.gauge>0 && t.width()==-1))) continue;
				if(selectedName!=null && !selectedName.equals(t.name())) continue;
				int dx=t.sizeX()/2,dz=t.sizeZ()/2;
				var end=edit.points.get(edit.end(i)?i-1:i+1).pos();
				if (!t.ports().isEmpty() && (t.ports().get(0).outward().getOffsetX()!=0)!=(end.getX()!=p.pos().getX())) {
					int swap=dx; dx=dz; dz=swap;
				}
				cam.frame(g,p.pos().add(-dx,0,-dz),p.pos().add(dx,0,dz),false,GOLD);
				break;
			}
		}
	}

	static BlockPos estimate(BlockPos a,BlockPos b,int length,int run,int index) {
		int rise=b.getY()-a.getY();
		int progress=rise<0?length-index:index;
		int span=run>0?Math.min(length,run):length;
		int offset=(length+1-span)/2;
		int climbed=Math.min(span,Math.max(0,progress-offset));
		int y=Math.min(a.getY(),b.getY())+(int)((long)climbed*Math.abs(rise)/span);
		return a.add(Integer.signum(b.getX()-a.getX())*index,
			y-a.getY(),Integer.signum(b.getZ()-a.getZ())*index);
	}

	private void sketchLeg(BlockPos a,BlockPos b,String preset,int incoming,int outgoing) {
		var g=screen.g;
		int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		if(length==0) return;
		int radius=edit.gauge==0?1:edit.gauge/2;
		int run=0;
		int dy=Math.abs(a.getY()-b.getY());
		if(dy>0) {
			String template=edit.choices.getOrDefault("SLOPE",edit.choices.getOrDefault("@prefer.SLOPE",""));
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
		}
		boolean blocks=cam.blockScale() && length<=MAX_SKETCH_LENGTH;
		if (blocks) {
			double sideLength=1-.8/cam.zoom;
			boolean alongZ=a.getX()==b.getX();
			double margin=(radius+2)*cam.zoom;
			for (int i=-radius;i<=length+radius;i++) {
				var p=estimate(a,b,length,run,i);
				int x=cam.px(p),y=cam.py(p);
				if (!cam.visible(p) || x < cam.left()-margin || x>cam.left()+cam.width()+margin || y<cam.top()-margin || y>cam.top()+cam.height()+margin) continue;
				for (int side=-radius;side<=radius;side++) {
					if (edit.gauge==0 && side==0) continue;
					// Extend the outside lane through the bend and trim the inside one to the same corner.
					if (i < -incoming*side || i > length-outgoing*side) continue;
					var tile=p.add(alongZ?side:0,0,alongZ?0:side);
					if (clip.contains(tile))
						cam.tile(g,tile.getX(),tile.getY(),tile.getZ(),sideLength,
							Math.abs(side)==radius?0xdcffcf74:0x76ffcf74);
				}
			}
		}
		for (int side:new int[]{-radius,radius}) {
			int x=a.getX()==b.getX()?side:0,z=x==0?side:0;
			var from=a.add(x,0,z); var to=b.add(x,0,z);
			if (!blocks) cam.line(g,from,to,1.8,GOLD);
			if (cam.orbit) cam.line(g,from.up(3),to.up(3),1,0x997dc4fc);
		}
		if (dy>0) screen.text("升降 "+dy+" · 水平 "+length+(run>0?" · 约需 "+run:""),(cam.px(a)+cam.px(b))/2,(cam.py(a)+cam.py(b))/2-14,run>length?RED:GOLD);
	}

	boolean hit(double x, double y, BlockPos p, int dy) {
		if (!cam.visible(p)) return false;
		if (dy==0 && cam.blockScale() && cam.side())
			return Math.hypot(x-cam.px(p),y-cam.py(p))<=Math.max(2,cam.scaleAt(p)*.5);
		if (dy==0 && cam.blockScale()) return cam.ground(x,y,p.getY()).equals(p);
		return Math.hypot(x - cam.px(p),y - cam.py(p) - dy) < 7;
	}

	double fraction(double x,double y,BlockPos a,BlockPos b) {
		double ax=cam.sx(a.getX(),a.getY(),a.getZ()),ay=cam.sy(a.getX(),a.getY(),a.getZ());
		double u=cam.sx(b.getX(),b.getY(),b.getZ())-ax, v=cam.sy(b.getX(),b.getY(),b.getZ())-ay;
		if (u*u+v*v<1e-10) return cam.depth(a)>=cam.depth(b)?0:1;
		double t=((x-ax)*u+(y-ay)*v)/(u*u+v*v);
		return cam.segmentFraction(a,b,Math.max(0,Math.min(1,t)));
	}

	boolean near(double x,double y,BlockPos a,BlockPos b) {
		if (!cam.visible(a) && !cam.visible(b)) return false;
		double ax=cam.px(a),ay=cam.py(a), dx=cam.px(b)-ax, dy=cam.py(b)-ay;
		if (dx==0 && dy==0) return false;
		double t = Math.min(1,Math.max(0,((x-ax)*dx+(y-ay)*dy)/(dx*dx+dy*dy)));
		if (cam.blockScale() && !cam.side() && a.getY()==b.getY()) {
			var p=cam.ground(x,y,a.getY());
			return p.getX()>=Math.min(a.getX(),b.getX()) && p.getX()<=Math.max(a.getX(),b.getX())
				&& p.getZ()>=Math.min(a.getZ(),b.getZ()) && p.getZ()<=Math.max(a.getZ(),b.getZ());
		}
		double tolerance=cam.blockScale()?Math.min(4,cam.zoom*.5):4;
		return Math.hypot(ax+dx*t-x,ay+dy*t-y)<tolerance;
	}

}
