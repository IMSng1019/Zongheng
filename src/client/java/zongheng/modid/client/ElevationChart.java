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
	private double start,span=1;
	private long[] offsets=new long[0];

	void reset() { start=0; span=1; }

	void zoom(double x,double amount) {
		double fraction=Math.max(0,Math.min(1,(x-left)/(right-left)));
		double center=start+fraction*span;
		span=Math.max(1.0/128,Math.min(1,span/Math.pow(1.5,amount)));
		start=Math.max(0,Math.min(1-span,center-fraction*span));
	}

	int distanceAt(double x,int count) {
		double fraction=start+span*(x-left)/(right-left);
		return Math.max(0,Math.min(count-1,(int)Math.round(fraction*(count-1))));
	}

	int legAt(int distance) {
		for (int i=1;i<offsets.length;i++) if (distance>offsets[i-1] && distance<offsets[i]) return i-1;
		return -1;
	}

	// Each branch adds a sample at its anchor, but no travel from the preceding
	// terminal. Keep sample indices intact for hit testing and profile zoom.
	private static long mileage(long index,NavigableSet<Long> starts) {
		return index-starts.headSet(index,true).size();
	}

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

	void draw(ToolScreen s,RouteDraft draft,View view) {
		var points=draft.points;
		int selected=draft.selected;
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
		var starts=new TreeSet<Long>();
		offsets=new long[count];
		low=high=points.get(0).pos().getY();
		for (int i=0;i<count;i++) {
			var p=points.get(i).pos();
			low=Math.min(low,p.getY());
			high=Math.max(high,p.getY());
			if (i>0) {
				if (points.get(i).branchStart()) starts.add(++distance);
				else distance+=RouteDraft.length(points.get(i-1),points.get(i));
			}
			offsets[i]=distance;
		}
		int margin=Math.max(6,(high-low)/4);
		low-=margin;
		high+=margin;
		for (int i=0;i<count;i++) xs[i]=left+(int)((right-left)*(offsets[i]/(double)Math.max(1,distance)-start)/span);
		for (int y:new int[]{low,(low+high)/2,high}) {
			int py=lineY(y);
			s.text(Integer.toString(y),6,py-4,MUTED);
			g.fill(left,py,right,py+1,0x554d777c);
		}
		long from=mileage(Math.round(start*distance),starts),to=mileage(Math.round((start+span)*distance),starts);
		s.text(s.shorten("纵断面 · "+from+"–"+to+" 格  "+
			(route.isEmpty()?"试算":"青线路  金桥  紫隧  绿站"),s.mapW-16),9,top-13,WHITE);
		g.enableScissor(left-3,top-4,right+4,bottom+4);
		var world=MinecraftClient.getInstance().world;
		if (!route.isEmpty()) {
			int lastY=-1,prior=0;
			for (int x=left;x<=right;x++) {
				int n=distanceAt(x,route.size());
				Long split=starts.floor((long)n);
				if (split!=null && split>prior) lastY=-1;
				prior=n;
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
				if (x==s.mx && contains(x,s.my)) {
					g.fill(x,top,x+1,bottom,WHITE);
					int begin=Math.max(0,n-4),end=Math.min(route.size()-1,n+4);
					if (split!=null) begin=Math.max(begin,split.intValue());
					Long next=starts.higher((long)n);
					if (next!=null && next<=end) end=next.intValue()-1;
					int rise=route.get(end).getY()-route.get(begin).getY();
					s.hint=mileage(n,starts)+" 格 · "+p.toShortString()+" · 坡度 "+Math.round(100.0*rise/Math.max(1,end-begin))+
						"% · 滚轮缩放，右键复位，Shift 插点";
				}
				lastY=y;
			}
		} else for (int i=1;i<count;i++) if (!points.get(i).branchStart())
			pen.line(g,xs[i-1],lineY(points.get(i-1).pos().getY()),xs[i],lineY(points.get(i).pos().getY()),2,TEAL);
		for (int i=0;i<count;i++) {
			var p=points.get(i);
			int x=xs[i],y=lineY(p.pos().getY());
			if (p.branchStart()) g.fill(x,top,x+1,bottom,GOLD);
			g.fill(x-3,y-3,x+4,y+4,INK);
			g.fill(x-2,y-2,x+3,y+3,draft.includes(i) ? GOLD : p.station() ? Blueprint.KEEP : WHITE);
		}
		g.disableScissor();
		if (selected>=0 && selected<count)
			s.text("点 "+(selected+1)+" · "+mileage(offsets[selected],starts)+" 格 · Y "+points.get(selected).pos().getY(),left,bottom+3,GOLD);
	}
}
