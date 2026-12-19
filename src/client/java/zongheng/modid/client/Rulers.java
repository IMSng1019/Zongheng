package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static zongheng.modid.client.ToolScreen.*;

/** Measurements are a viewport overlay, independent of the draft and its undo stack. */
final class Rulers {
	record Span(BlockPos a,BlockPos b) {
		double run() { return Math.hypot(b.getX()-a.getX(),b.getZ()-a.getZ()); }
		int rise() { return b.getY()-a.getY(); }
		String slope() {
			if (rise()==0) return "水平";
			if (run()==0) return "垂直";
			return "1∶"+number(run()/Math.abs(rise()));
		}
		String summary() { return "水平 "+number(run())+" · 高差 "+rise()+(rise()==0?"":" · "+slope()); }
		String detail() { return "ΔXYZ "+b.subtract(a).toShortString()+" · 直距 "+number(Math.hypot(run(),rise())); }
	}

	private static String number(double n) {
		return n==Math.rint(n)?Long.toString(Math.round(n)):String.format(Locale.ROOT,"%.2f",n);
	}

	private final List<Span> spans=new ArrayList<>();
	private BlockPos first;
	boolean active;
	void cancel() { active=false; first=null; }
	void clear() { first=null; spans.clear(); }
	int size() { return spans.size(); }
	Span latest() {
		if (spans.isEmpty()) throw new IllegalArgumentException("请先按 M 测量两点");
		return spans.get(spans.size()-1);
	}
	void back() {
		if (first!=null) first=null;
		else if (!spans.isEmpty()) spans.remove(spans.size()-1);
	}

	void click(BlockPos p) {
		if (first==null) first=p;
		else if (!first.equals(p)) {
			if (spans.size()>=32) spans.remove(0);
			spans.add(new Span(first,p));
			first=null;
		}
	}

	String caption(BlockPos cursor) {
		if (cursor==null) return "请指向可见轨道或模型";
		if (first!=null) return new Span(first,cursor).summary()+" · Δ "+cursor.subtract(first).toShortString();
		return "测量 · "+cursor.toShortString()+" · 单击起点";
	}

	void draw(Editor e,MapCamera cam,BlockPos cursor) {
		for (int i=0;i<spans.size();i++) draw(e,cam,spans.get(i),i+1,TEAL);
		if (active && cursor!=null) {
			if (first!=null) draw(e,cam,new Span(first,cursor),0,GOLD);
			e.g.drawBorder(cam.px(cursor)-5,cam.py(cursor)-5,11,11,GOLD);
		}
		if (first!=null) e.g.drawBorder(cam.px(first)-3,cam.py(first)-3,7,7,GOLD);
	}

	private void draw(Editor e,MapCamera cam,Span span,int index,int color) {
		var a=span.a; var b=span.b;
		if (!cam.visible(a) || !cam.visible(b)) return;
		if (span.rise()!=0 && span.run()>0) {
			var corner=b.withY(a.getY());
			cam.line(e.g,a,corner,1,0xbba6bec1);
			cam.line(e.g,corner,b,1,0xbba6bec1);
		}
		cam.line(e.g,a,b,3,INK);
		cam.line(e.g,a,b,1.45,color);
		e.g.drawBorder(cam.px(a)-2,cam.py(a)-2,5,5,color);
		e.g.drawBorder(cam.px(b)-2,cam.py(b)-2,5,5,color);
		int dx=cam.px(b)-cam.px(a),dy=cam.py(b)-cam.py(a);
		int x=cam.px(a)+dx/2,y=cam.py(a)+dy/2-16;
		if (!cam.inside(x,y)) return;
		String caption=cam.width()<210 || span.rise()==0?number(Math.hypot(span.run(),span.rise()))+" 格":span.summary();
		String text=e.shorten((index>0 && spans.size()>1?index+" · ":"")+caption,cam.width()-12);
		int w=e.textWidth(text);
		if (Math.abs(dy)>Math.abs(dx)*.45) {
			y+=12;
			int right=Math.max(cam.px(a),cam.px(b))+12;
			int left=Math.min(cam.px(a),cam.px(b))-w-12;
			x=(left>=cam.left()+3?left:right)+w/2;
		}
		x=Math.max(cam.left()+4,Math.min(cam.left()+cam.width()-w-4,x-w/2));
		e.g.fill(x-3,y-2,x+w+3,y+11,0xe2101719);
		e.text(text,x,y,color);
	}

	void rows(Editor e) {
		e.pair("撤回测量",this::back,"清空标尺",this::clear);
		for (int i=spans.size()-1;i>=0;i--) {
			Span span=spans.get(i);
			e.label((i+1)+" · "+span.summary(),TEAL);
			e.paragraph(span.detail(),MUTED);
			e.pair("定位",()->e.focusRuler(span),"移除",()->spans.remove(span));
			e.row("转为辅助线或辅助点",()->e.layers.modeling.ruler(e,span));
		}
	}
}
