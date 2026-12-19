package zongheng.modid.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static zongheng.modid.client.ToolScreen.*;

/** A single control in the map corner. The eye-facing axis flips when clicked again. */
final class ViewCompass {
	record Tip(int axis,int sign,int x,int y,double depth) {}
	private static final int[] COLORS={0xffff8375,0xff86e995,0xff7dbbff};
	private final List<Tip> tips=new ArrayList<>();
	private int x,y;
	private int radius;

	void layout(MapCamera cam,int top) {
		radius=cam.width()<215?20:26;
		x=cam.left()+cam.width()-radius-3;
		y=top+radius+1;
		tips.clear();
		double a=cam.orbit?cam.yaw():0, b=cam.orbit?cam.pitch():Math.PI/2;
		for (int sign:new int[]{1,-1}) {
			add(0,sign,Math.cos(a),Math.sin(a)*Math.sin(b),Math.sin(a)*Math.cos(b));
			add(1,sign,0,-Math.cos(b),Math.sin(b));
			add(2,sign,-Math.sin(a),Math.cos(a)*Math.sin(b),Math.cos(a)*Math.cos(b));
		}
		tips.sort(Comparator.comparingDouble(Tip::depth));
	}

	private void add(int axis,int sign,double u,double v,double depth) {
		tips.add(new Tip(axis,sign,x+(int)Math.round((radius-6)*sign*u),y+(int)Math.round((radius-6)*sign*v),depth*sign));
	}

	boolean contains(double mx,double my) { return Math.hypot(mx-x,my-y)<=radius+2; }

	Tip hit(double mx,double my) {
		Tip result=null;
		double best=8;
		for (var tip:tips) {
			double d=Math.hypot(mx-tip.x,my-tip.y);
			if (d<=best) { best=d; result=tip; }
		}
		return result;
	}

	static int direction(Tip t) { return t.depth>.9999?-t.sign:t.sign; }

	void draw(Editor e,MapCamera camera,boolean hover) {
		var hot=hover?hit(e.mx,e.my):null;
		var g=e.g;
		g.fill(x-radius,y-radius,x+radius+1,y+radius+1,0x8810191e);
		for (var t:tips) {
			camera.line(g,x,y,t.x,t.y,t.sign>0?1.7:1,t.sign>0?COLORS[t.axis]:MUTED);
		}
		for (var t:tips) {
			int r=t.sign>0 || t==hot || t.depth>.99?6:2;
			int color=COLORS[t.axis];
			g.fill(t.x-r,t.y-r,t.x+r+1,t.y+r+1,t==hot?WHITE:INK);
			g.drawBorder(t.x-r,t.y-r,2*r+1,2*r+1,color);
			if (r==6) e.text("XYZ".substring(t.axis,t.axis+1),t.x-3,t.y-4,t==hot?INK:color);
		}
		if (hot!=null) {
			int sign=direction(hot);
			String face=switch(hot.axis) {
				case 0 -> sign>0?"东":"西";
				case 1 -> sign>0?"上":"下";
				default -> sign>0?"南":"北";
			};
			e.hint="从"+face+"方观察 · 拖动旋转 · 再点同一轴反向";
		}
	}
}
