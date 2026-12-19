package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static zongheng.modid.client.ToolScreen.*;
import static zongheng.modid.client.Inference.Snap.*;

/** Picking, preview and drag projections all use the current world camera, in GUI pixels. */
final class RouteTools {
	enum Axis { X, Y, Z, PLANE }

	// base may contain a temporary implicit bend. original is the selection before splitting.
	record Move(Draft base,int index,int original,Axis axis,boolean segment,int detourEnd,Set<BlockPos> locks) {
		boolean detour() { return detourEnd>=0; }
		int indexAfter(Draft result) {
			return detour() && result.points().size()>base.points().size()?index+1:index;
		}
		Draft apply(BlockPos delta,Predicate<BlockPos> valid) {
			Draft result;
			if (detour()) {
				var work=new RouteDraft();
				work.load(base);
				work.detour(index,detourEnd,delta,valid);
				result=work.snapshot();
			} else {
				var points=Orthogonal.move(base.points(),index,delta,segment);
				for (int j=0;j<points.size();j++) {
					var old=base.points().get(j).pos();
					var to=points.get(j).pos();
					if (!old.equals(to) && !valid.test(to)) throw new IllegalArgumentException("超出世界边界或高度限制");
					if (!old.equals(to) && locks.contains(old)) throw new IllegalArgumentException("路口已锁定");
				}
				result=new Draft(base.title(),base.preset(),base.width(),points,base.choices(),base.names());
			}
			RouteDraft.protectJunctions(base.points(),result.points(),locks);
			RouteDraft.checkEdited(base.points(),result.points(),result.names());
			return result;
		}
	}
	record Node(int index,BlockPos pos,boolean bend) {}
	record Hit(int leg,BlockPos pos,BlockPos from,BlockPos to,boolean second,boolean surveyed) {
		Axis normal() { return from.getX()==to.getX()?Axis.X:Axis.Z; }
		boolean insertable() { return surveyed || from.getY()==to.getY(); }
	}
	record Stroke(BlockPos source,BlockPos corner,BlockPos to,int targetLeg,BlockPos guide,String match) {
		String caption() {
			int length=source==null?0:Math.abs(to.getX()-source.getX())+Math.abs(to.getZ()-source.getZ());
			return (source==null?"起点":length+" 格")+" · "+to.toShortString()+match+(corner!=null?" · Tab 换向":"");
		}
	}
	private final RouteDraft edit;
	private final MapCamera cam;
	private final RouteCanvas canvas;
	private final RouteLayers layers;
	private final Inference inference;
	private final Clip clip;
	private Node hover;

	RouteTools(RouteDraft edit,MapCamera cam,RouteCanvas canvas,Clip clip) {
		this.edit=edit;
		this.cam=cam;
		this.canvas=canvas;
		this.layers=canvas.layers;
		this.inference=layers.modeling.inference;
		this.clip=clip;
	}

	static BlockPos elbow(List<Point> points,int i) {
		if (i<0 || i+1>=points.size() || points.get(i+1).branchStart()) return null;
		var p=points.get(i);
		var bend=RouteCanvas.bend(p,points.get(i+1),false);
		return bend.equals(p.pos())?null:bend;
	}

	private double distance(BlockPos p,double x,double y) {
		return Math.hypot(cam.sx(p.getX(),p.getY(),p.getZ())-x,cam.sy(p.getX(),p.getY(),p.getZ())-y);
	}

	Node nearest(double x,double y,Integer level) {
		return nearest(x,y,level,false);
	}

	private Node nearest(double x,double y,Integer level,boolean pen) {
		Node best=null;
		double min=pen?inference.radius:7;
		for (int i=0;i<edit.points.size();i++) {
			for (int k=0;k<2;k++) {
				if (!layers.handle(i) || k==1 && !layers.leg(i)) continue;
				boolean end=k==0 && (i==0 || edit.points.get(i).branchStart() || edit.end(i));
				if (pen && !inference.enabled.contains(end?END:BEND)) continue;
				var p=k==0?edit.points.get(i).pos():elbow(edit.points,i);
				if (p==null || !clip.contains(p) || !cam.visible(p) || level!=null && p.getY()!=level) continue;
				double d=distance(p,x,y);
				if (d>min || !pen && cam.blockScale() && !canvas.hit(x,y,p,0) && d>3) continue;
				if (best!=null && d==min && cam.depth(p)<=cam.depth(best.pos)) continue;
				best=new Node(i,p,k==1);
				min=d;
			}
		}
		return best;
	}

	boolean betweenCuts(Hit hit) {
		int i=hit.leg;
		return i>0 && i+2<edit.points.size() && !edit.points.get(i).branchStart() && !edit.end(i+1)
			&& elbow(edit.points,i)==null && hit.from.getY()==hit.to.getY()
			&& component(edit.points.get(i-1).pos(),hit.normal())==component(hit.from,hit.normal())
			&& component(edit.points.get(i+2).pos(),hit.normal())==component(hit.to,hit.normal());
	}

	// Prefer the surveyed center of a grade. Flat draft segments are editable even during a round trip.
	Hit pick(View view,double x,double y,int level,boolean onlyLevel) {
		if (view!=null) for (var snap:canvas.snappable(view,x,y)) {
			if (onlyLevel && snap.pos().getY()!=level) continue;
			int i=snap.leg();
			var a=edit.points.get(i).pos();
			var b=edit.points.get(i+1).pos();
			var c=elbow(edit.points,i);
			boolean second=c!=null && (a.getX()==c.getX()?snap.pos().getX()!=a.getX():snap.pos().getZ()!=a.getZ());
			return new Hit(i,snap.pos(),second?c:a,c!=null&&!second?c:b,second,true);
		}
		Hit best=null;
		double min=Double.POSITIVE_INFINITY;
		for (int i=0;i+1<edit.points.size();i++) {
			if (!layers.leg(i)) continue;
			var c=elbow(edit.points,i);
			var a=edit.points.get(i).pos();
			for (int k=0;k<=(c==null?0:1);k++) {
				var b=c!=null && k==0?c:edit.points.get(i+1).pos();
				if (canvas.near(x,y,a,b) && (a.getY()==b.getY() || view==null)) {
					int run=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
					double t=canvas.fraction(x,y,a,b);
					int n=(int)Math.round(Math.min(1,Math.max(0,t))*run);
					if (cam.blockScale() && !cam.side() && a.getY()==b.getY()) n=cam.ground(x,y,a.getY()).getManhattanDistance(a);
					if (run>0 && n<=run) {
						BlockPos p=RouteCanvas.estimate(a,b,run,run,n);
						double d=distance(p,x,y);
						if (d<min && clip.contains(p) && cam.visible(p) && (!onlyLevel || p.getY()==level)) {
							best=new Hit(i,p,a,b,k==1,false);
							min=d;
						}
					}
				}
				a=b;
			}
		}
		return best;
	}

	Stroke stroke(double x,double y,int source,int layer,boolean snap,boolean xFirst,Line reference,View view) {
		BlockPos from=source<0?null:edit.points.get(source).pos();
		if (from!=null) layer=from.getY();
		BlockPos raw=cam.ground(x,y,layer);
		if (snap) {
			Node node=nearest(x,y,from==null?null:layer,true);
			inference.hover(node==null?null:node.pos,System.currentTimeMillis());
			if (node!=null && !node.pos.equals(from)) {
				boolean end=!node.bend && (node.index==0 || edit.points.get(node.index).branchStart() || edit.end(node.index));
				return target(from,node.pos,node.bend?node.index:-1,xFirst," · "+(end?"端点":"拐点")+" "+layers.label(node.index));
			}
			if (reference!=null && inference.enabled.contains(REFERENCE)) {
				var ref=canvas.snapReference(reference.path(),reference.pathBreaks(),x,y);
				if (ref!=null && (from==null || ref.getY()==layer) && !ref.equals(from))
					return target(from,ref,-1,xFirst," · 参考线");
			}
			var match=inference.resolve(cam,from,raw,x,y);
			if (match!=null) {
				var path=target(from,match.pos(),match.leg(),xFirst," · "+match.type().label+
					(match.leg()>=0?" "+layers.label(match.leg()):""));
				return new Stroke(path.source,path.corner,path.to,path.targetLeg,match.guide(),path.match);
			}
			Hit hit=inference.enabled.contains(CENTER)?pick(view,x,y,layer,true):null;
			if (hit!=null && hit.insertable() && !hit.pos.equals(from))
				return target(from,hit.pos,hit.leg,xFirst," · 中心线");
		} else inference.clearTracking();
		if (from==null) return new Stroke(null,null,raw,-1,null,"");
		int dx=raw.getX()-from.getX(),dz=raw.getZ()-from.getZ();
		Axis a=Math.abs(dx)>=Math.abs(dz)?Axis.X:Axis.Z;
		var next=from.add(a==Axis.X?dx:0,0,a==Axis.Z?dz:0);
		var guide=snap?align(edit.points,from,next,a):null;
		if (snap && guide==null) {
			var step=inference.equalStep(cam,source,next,a);
			if (step!=null) return new Stroke(from,null,step,-1,null," · 等距");
		}
		if (guide!=null) next=aligned(next,guide,a);
		return new Stroke(from,null,next,-1,guide,guide!=null?" · "+a+" 对齐":"");
	}

	private static Stroke target(BlockPos from,BlockPos p,int leg,boolean xFirst,String match) {
		BlockPos c=null;
		if (from!=null && p.getX()!=from.getX() && p.getZ()!=from.getZ())
			c=new BlockPos(xFirst?p.getX():from.getX(),from.getY(),xFirst?from.getZ():p.getZ());
		return new Stroke(from,c,p,leg,null,match);
	}

	static int component(BlockPos p,Axis axis) {
		return switch (axis) {
			case X -> p.getX();
			case Y -> p.getY();
			case Z -> p.getZ();
			case PLANE -> throw new IllegalArgumentException("请选择单个轴");
		};
	}

	static BlockPos aligned(BlockPos p,BlockPos guide,Axis axis) {
		return p.add(vector(axis,component(guide,axis)-component(p,axis)));
	}

	BlockPos align(List<Point> points,BlockPos origin,BlockPos next,Axis axis) {
		return inference.alignment(cam,points,origin,next,axis);
	}

	static BlockPos vector(Axis axis,int n) {
		return new BlockPos(axis==Axis.X?n:0,axis==Axis.Y?n:0,axis==Axis.Z?n:0);
	}

	// Project mouse displacement onto a single world axis, even when the camera is looking across it.
	BlockPos displacement(Axis axis,double dx,double dy) {
		if (axis==Axis.PLANE) return cam.planarOffset(dx,dy);
		if (axis==Axis.Y) return vector(axis,(int)Math.round(-dy/cam.pixelsPerHeight()));
		double u=cam.axisX(axis==Axis.X),v=cam.axisY(axis==Axis.X);
		if (u*u+v*v<.0025) return BlockPos.ORIGIN;
		int amount=(int)Math.round((dx*u+dy*v)/(cam.zoom*(u*u+v*v)));
		return vector(axis,amount);
	}

	private record Basis(double u,double v,double perspective) {
		double size() { return Math.hypot(u,v); }
	}

	private Basis projected(Axis axis,BlockPos origin) {
		var p=origin.add(vector(axis,1));
		double u=cam.sx(p.getX(),p.getY(),p.getZ())-cam.sx(origin.getX(),origin.getY(),origin.getZ());
		double v=cam.sy(p.getX(),p.getY(),p.getZ())-cam.sy(origin.getX(),origin.getY(),origin.getZ());
		return new Basis(u,v,1-cam.scaleAt(origin)/cam.scaleAt(p));
	}

	BlockPos displacement(Axis axis,double dx,double dy,BlockPos origin) {
		if (axis==Axis.PLANE) return cam.planarOffset(origin,dx,dy);
		if (!cam.perspective()) return displacement(axis,dx,dy);
		var b=projected(axis,origin);
		if (b.size()<.05*cam.scaleAt(origin)) return BlockPos.ORIGIN;
		double pixels=(dx*b.u+dy*b.v)/(b.u*b.u+b.v*b.v);
		// The projected length per block changes along a receding axis. Invert its homogeneous W.
		double denominator=1+b.perspective*(pixels-1);
		if (denominator<=.001) return BlockPos.ORIGIN;
		return vector(axis,(int)Math.round(Math.max(-32000,Math.min(32000,pixels/denominator))));
	}

	private record Arrow(Axis axis,double u,double v,int color,boolean reverse) {
		double distance(double x,double y) {
			double t=Math.max(10,Math.min(36,x*u+y*v));
			return Math.hypot(x-t*u,y-t*v);
		}
	}
	private boolean occupied(Node node,Axis axis,int side) {
		int i=node.index;
		int first=node.bend?i:i-1;
		for (int j=first;j<=first+1;j++) {
			if (j<0 || j>=edit.points.size()) continue;
			BlockPos neighbor;
			if (node.bend) neighbor=edit.points.get(j).pos();
			else {
				if (edit.end(j)) continue;
				neighbor=elbow(edit.points,j);
				if (neighbor==null) neighbor=edit.points.get(j==i?i+1:i-1).pos();
			}
			if (Integer.signum(component(neighbor,axis)-component(node.pos,axis))==side) return true;
		}
		return false;
	}

	// Point the handles into free space. The sign affects drawing, never the drag projection.
	private Arrow arrow(Axis axis,Node node) {
		var b=projected(axis,node.pos);
		double size=b.size();
		if (size<.05*cam.scaleAt(node.pos)) return null;
		if (axis!=Axis.Y && (Math.abs(b.u)<size*.35 ? b.v<0 : occupied(node,axis,1) && !occupied(node,axis,-1))) size=-size;
		return new Arrow(axis,b.u/size,b.v/size,axis==Axis.Y?0xff8cec81:axis==Axis.X?RED:0xff78adff,size<0);
	}

	Node active(double x,double y) {
		if (hover!=null && (distance(hover.pos,x,y)>44 || !clip.contains(hover.pos) || !cam.visible(hover.pos)
				|| !layers.handle(hover.index) || layers.locked(hover.index) || hover.bend && !layers.leg(hover.index) ||
				hover.index>=edit.points.size() || !hover.pos.equals(hover.bend?elbow(edit.points,hover.index):edit.points.get(hover.index).pos())))
			hover=null;
		Node near=nearest(x,y,null);
		if (near!=null && layers.locked(near.index)) near=null;
		// Moving across the hit margin of a nearby point must not make an arrow disappear.
		if (near!=null && (hover==null || distance(near.pos,x,y)<3 || pickAxis(hover,x,y)==null)) hover=near;
		if (hover!=null) return hover;
		if (edit.selected<0 || edit.segment || edit.size()>1 || !layers.handle(edit.selected) || layers.locked(edit.selected)) return null;
		BlockPos p=edit.points.get(edit.selected).pos();
		return clip.contains(p) && cam.visible(p)?new Node(edit.selected,p,false):null;
	}

	Axis pickAxis(Node node,double x,double y) {
		double dx=x-cam.px(node.pos),dy=y-cam.py(node.pos);
		if (Math.hypot(dx,dy)<7 && (Math.hypot(dx,dy)<4 || canvas.hit(x,y,node.pos,0))) return Axis.PLANE;
		Axis best=null;
		double limit=5;
		for (Axis a:List.of(Axis.X,Axis.Y,Axis.Z)) {
			Arrow handle=arrow(a,node);
			if (handle==null) continue;
			double d=handle.distance(dx,dy);
			if (d<limit) { limit=d; best=a; }
		}
		return best;
	}

	void gizmo(Editor e,Node node,Axis selected) {
		int x=cam.px(node.pos),y=cam.py(node.pos);
		for (var a:List.of(Axis.X,Axis.Y,Axis.Z)) {
			var arm=arrow(a,node);
			if (arm==null) continue;
			double u=arm.u,v=arm.v;
			double tx=x+u*28,ty=y+v*28;
			int c=selected==a?WHITE:arm.color;
			cam.line(e.g,x,y,tx,ty,4,INK);
			cam.line(e.g,x,y,tx,ty,selected==a?3:2,c);
			for (int i=-1;i<=1;i+=2)
				cam.line(e.g,tx,ty,tx-u*6+i*v*3,ty-v*6-i*u*3,2,c);
			boolean reverse=arm.reverse;
			e.text((reverse?"-":"")+a.name(),(int)Math.round(x+u*35)-(reverse?6:3),(int)Math.round(y+v*35)-4,c);
		}
		e.g.fill(x-5,y-5,x+6,y+6,INK);
		e.g.fill(x-3,y-3,x+4,y+4,selected==Axis.PLANE?WHITE:GOLD);
	}

	void highlight(Editor e,Hit hit) {
		if (hit.from.getY()==hit.to.getY() && clip.contains(hit.from) && clip.contains(hit.to))
			cam.line(e.g,hit.from,hit.to,2.3,GOLD);
		int x=cam.px(hit.pos),y=cam.py(hit.pos);
		var normal=hit.normal();
		var projection=projected(normal,hit.pos);
		double u=projection.u,v=projection.v;
		double length=Math.hypot(u,v);
		if (length<.05*cam.scaleAt(hit.pos) || layers.locked(hit.leg)) return;
		u/=length;
		v/=length;
		for (int side=-1;side<=1;side+=2) {
			double tx=x+u*side*11,ty=y+v*side*11;
			cam.line(e.g,x,y,tx,ty,1.5,GOLD);
			for (int sign=-1;sign<=1;sign+=2)
				cam.line(e.g,tx,ty,tx-side*u*4+sign*v*3,ty-side*v*4-sign*u*3,1.5,GOLD);
		}
	}

	void preview(Editor e,Stroke stroke,boolean valid) {
		var to=stroke.to;
		int color=valid?GOLD:RED;
		if (stroke.source!=null) {
			var corner=stroke.corner==null?stroke.source:stroke.corner;
			cam.line(e.g,stroke.source,corner,2,color);
			cam.line(e.g,corner,to,2,color);
			if (stroke.corner!=null) e.g.drawBorder(cam.px(corner)-3,cam.py(corner)-3,7,7,color);
		}
		if (stroke.guide!=null) cam.line(e.g,stroke.guide,to,1,Blueprint.EMPTY);
		if (cam.blockScale()) cam.cursor(e.g,to,color);
		e.g.drawBorder(cam.px(to)-5,cam.py(to)-5,11,11,color);
		if (valid && !stroke.match.isEmpty() && cam.inside(cam.px(to),cam.py(to))) {
			var label=e.shorten(stroke.match.replaceFirst("^ · ","").strip(),cam.width()-12);
			int w=e.textWidth(label);
			int x=Math.max(cam.left()+4,Math.min(cam.left()+cam.width()-w-4,cam.px(to)+10));
			int y=Math.max(cam.top()+5,cam.py(to)-18);
			e.g.fill(x-3,y-2,x+w+3,y+11,0xe2101719);
			e.text(label,x,y,TEAL);
		}
	}
}
