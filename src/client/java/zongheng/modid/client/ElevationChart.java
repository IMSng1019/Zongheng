package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;
import zongheng.modid.Model.*;

import java.util.*;
import static zongheng.modid.client.ToolScreen.*;

/** Distance is measured along the actual axis-aligned path, independent of the orbit camera. */
final class ElevationChart {
	boolean open;
	private int left,right,top,bottom,low,high;
	private int[] xs=new int[0];
	private int pickedLow,pickedHigh;
	private final MapCamera pen=new MapCamera();
	private Plan last;
	private final Set<Long> tunnel=new HashSet<>(),bridges=new HashSet<>(),station=new HashSet<>(),errors=new HashSet<>();

	boolean contains(double x,double y) {
		return open && xs.length>0 && x>=left-6 && x<=right+6 && y>=top-6 && y<=bottom+6;
	}

	int pick(double x) {
		int best=-1;
		double distance=8;
		for (int i=0;i<xs.length;i++) if (Math.abs(x-xs[i])<distance) {
			distance=Math.abs(x-xs[i]);
			best=i;
		}
		pickedLow=low;
		pickedHigh=high;
		return best;
	}

	int heightAt(double y) {
		return pickedLow+(int)Math.round((bottom-y)*(pickedHigh-pickedLow)/(bottom-top));
	}

	private int lineY(int y) {
		return Math.max(top,Math.min(bottom,bottom-(int)Math.round((double)(y-low)*(bottom-top)/(high-low))));
	}

	private static long column(BlockPos p) { return BlockPos.asLong(p.getX(),0,p.getZ()); }

	private void index(Plan plan) {
		if (plan==last) return;
		last=plan;
		tunnel.clear();
		bridges.clear();
		station.clear();
		errors.clear();
		if (plan==null) return;
		for (var c:plan.cells()) {
			if (c.source().contains("隧道")) tunnel.add(column(c.pos()));
			if (c.source().contains("桥") || c.pier()) bridges.add(column(c.pos()));
			if (c.source().contains("车站")) station.add(column(c.pos()));
		}
		for (Issue issue:plan.issues()) if (issue.blocking() && issue.pos()!=null) errors.add(column(issue.pos()));
	}

	void draw(ToolScreen s,List<Point> points,View view,int selected) {
		int count=points.size();
		if (xs.length!=count) xs=new int[count];
		left=34;
		right=s.mapW-10;
		bottom=HEADER+s.mapH-29;
		top=bottom-Math.max(37,Math.min(102,s.mapH/3-15));
		var g=s.g;
		g.fill(3,top-17,s.mapW-3,bottom+14,0xf00c191e);
		g.drawBorder(3,top-17,s.mapW-6,bottom-top+31,0xff427377);
		if (count==0) {
			s.text("纵断面 · 请先添加控制点",10,top,TEAL);
			return;
		}
		Plan plan=view==null ? null : view.plan();
		index(plan);
		List<BlockPos> route=plan==null ? List.of() : plan.centers();
		long distance=0;
		long[] offsets=new long[count];
		low=high=points.get(0).pos().getY();
		for (int i=0;i<count;i++) {
			var p=points.get(i).pos();
			low=Math.min(low,p.getY());
			high=Math.max(high,p.getY());
			if (i>0) {
				var prev=points.get(i-1).pos();
				distance+=Math.abs(p.getX()-prev.getX())+Math.abs(p.getZ()-prev.getZ());
			}
			offsets[i]=distance;
		}
		int margin=Math.max(6,(high-low)/4);
		low-=margin;
		high+=margin;
		for (int i=0;i<count;i++) xs[i]=left+(int)((right-left)*offsets[i]/Math.max(1,distance));
		for (int y:new int[]{low,(low+high)/2,high}) {
			int py=lineY(y);
			s.text(Integer.toString(y),6,py-4,MUTED);
			g.fill(left,py,right,py+1,0x554d777c);
		}
		s.text(s.shorten("纵断面 · "+distance+" 格  "+(route.isEmpty()?"试算":"青路线  金桥  紫隧  绿站"),s.mapW-16),9,top-13,WHITE);
		var world=MinecraftClient.getInstance().world;
		if (!route.isEmpty()) {
			int lastY=-1;
			for (int x=left;x<=right;x++) {
				int n=(int)Math.round((double)(x-left)*(route.size()-1)/(right-left));
				BlockPos p=route.get(n);
				int y=lineY(p.getY());
				long key=column(p);
				boolean unknown=view.unknown().contains(p.asLong());
				if (world!=null && !unknown && world.getChunkManager().isChunkLoaded(p.getX()>>4,p.getZ()>>4)) {
					int ground=world.getTopY(Heightmap.Type.WORLD_SURFACE,p.getX(),p.getZ())-1;
					g.fill(x,lineY(ground),x+1,bottom,0xa54c6852);
				}
				int color=unknown ? Blueprint.UNKNOWN : station.contains(key) ? Blueprint.KEEP :
						bridges.contains(key) ? GOLD : tunnel.contains(key) ? Blueprint.AUTO : TEAL;
				g.fill(x,lastY<0 ? y : Math.min(y,lastY),x+1,Math.max(y,lastY)+2,color);
				if (errors.contains(key)) g.fill(x,top,x+1,bottom,RED);
				if (x==s.mx && contains(x,s.my)) s.hint="里程 "+n+" 格 · "+p.toShortString()+" · 拖动控制点调整高度";
				lastY=y;
			}
		} else for (int i=1;i<count;i++)
			pen.line(g,xs[i-1],lineY(points.get(i-1).pos().getY()),xs[i],lineY(points.get(i).pos().getY()),2,TEAL);
		for (int i=0;i<count;i++) {
			var p=points.get(i);
			int x=xs[i],y=lineY(p.pos().getY());
			g.fill(x-3,y-3,x+4,y+4,INK);
			g.fill(x-2,y-2,x+3,y+3,i==selected ? GOLD : p.station() ? Blueprint.KEEP : WHITE);
		}
		if (selected>=0 && selected<count)
			s.text("点 "+(selected+1)+" · "+offsets[selected]+" 格 · Y "+points.get(selected).pos().getY(),left,bottom+3,GOLD);
	}
}
