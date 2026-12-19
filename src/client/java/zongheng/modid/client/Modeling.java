package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.View;
import zongheng.modid.client.Inference.Guide;
import zongheng.modid.client.Inference.Snap;
import zongheng.modid.client.RoutePattern.Turn;
import zongheng.modid.client.RouteTools.Axis;

import java.util.*;
import java.util.function.Supplier;

import static zongheng.modid.client.ToolScreen.*;

/** Shared by the viewports, including the staged preview and the temporary construction geometry. */
final class Modeling {
	enum Page { PATTERN, SELECT, SNAP, GUIDE }
	private final RouteDraft edit;
	private final RouteLayers layers;
	private final Clip clip;
	private final RouteSelection selection;
	final Inference inference;
	boolean through=true;
	private Page page=Page.PATTERN;
	private Draft original;
	private RouteDraft preview;
	private String title;
	private int spacing=12, copies=1;
	private LastEdit staged;

	Modeling(RouteDraft edit,RouteLayers layers,Clip clip) {
		this.edit=edit;
		this.layers=layers;
		this.clip=clip;
		selection=new RouteSelection(edit,layers,clip);
		inference=new Inference(edit,layers,clip);
	}

	void reset() {
		inference.reset();
		cancel();
	}

	boolean cancel() {
		staged=null;
		if (preview==null) return false;
		original=null;
		preview=null;
		return true;
	}

	void choose(Editor e,Page page) {
		cancel();
		e.scroll=0;
		this.page=page;
	}

	private void select(Editor e,Runnable action) {
		cancel();
		try {
			action.run();
			e.toast("已选 "+edit.size()+" 个控制点");
		} catch (IllegalArgumentException bad) { e.toast(bad.getMessage()); }
	}

	void connected(Editor e) { select(e,()->selection.linked(false)); }
	void straight(Editor e,int leg) { select(e,()->selection.straight(leg)); }

	private void validate(Editor e) {
		if (!e.editing() || !edit.snapshot().equals(original))
			throw new IllegalArgumentException("当前不可编辑或草稿有变化，请重新选择");
		if (preview.points.stream().anyMatch(p->!e.valid(p.pos()))) throw new IllegalArgumentException("超出边界");
		layers.validate(original,preview.snapshot());
		RouteDraft.protectJunctions(original.points(),preview.points,e.locks());
	}

	private void apply(Editor e) {
		if (preview==null) return;
		try {
			validate(e);
			var operation=staged;
			if (e.change(()->edit.applyPreview(preview))) {
				if (operation!=null) e.remember(operation,operation.delta);
				e.toast(title+" · F9 调整 · Ctrl+Z 撤销");
			}
		} catch (IllegalArgumentException bad) { e.toast(bad.getMessage()); }
		cancel();
	}

	private void stage(Editor e,String name,Supplier<RouteDraft> build) {
		cancel();
		try {
			if (!e.editing()) throw new IllegalArgumentException("请先打开可编辑的工程");
			if (edit.selected<0) throw new IllegalArgumentException("请先选择路段或一组点");
			for (int i=0;i<edit.points.size();i++)
				if ((edit.includes(i) || edit.segment && i==edit.selected+1) && layers.locked(i))
					throw new IllegalArgumentException("请先显示和解锁选区");
			var result=build.get();
			title=name;
			original=edit.snapshot();
			preview=result;
			validate(e);
			e.scroll=0;
		} catch (IllegalArgumentException bad) {
			cancel();
			e.toast(bad.getMessage());
		}
	}

	private void turn(Editor e,MapCamera cam,Turn turn) {
		stage(e,turn.label,()->RoutePattern.turn(edit,turn,cam.pivot(),e.locks(),e::valid));
		if (preview!=null) staged=LastEdit.pattern(edit,turn,cam.pivot(),e.locks());
	}

	void rotate(Editor e,MapCamera cam) {
		turn(e,cam,Turn.RIGHT);
		apply(e);
	}

	private void array(Editor e) {
		e.input("平行线 · 有符号间距 新增条数（1–32）",spacing+" "+copies,value->{
			String[] fields=value.split("[ ,，]+");
			if (fields.length!=2) throw new IllegalArgumentException("例如 12 3 或 -12 2");
			int gap=Integer.parseInt(fields[0]),number=Integer.parseInt(fields[1]);
			stage(e,"新增 "+number+" 条 · 间距 "+gap+" 格",()->RoutePattern.array(edit,gap,number,e.locks(),e::valid));
			if (preview!=null) {
				spacing=gap;
				copies=number;
				staged=LastEdit.pattern(edit,null,null,e.locks());
				staged.delta=new BlockPos(gap,number,0);
			}
		});
	}

	void draw(Editor e,MapCamera cam) {
		inference.draw(e,cam);
		if (preview==null) return;
		if (!edit.snapshot().equals(original)) { cancel(); return; }
		for (int i=0;i<preview.points.size();i++) {
			var b=preview.points.get(i);
			boolean added=i>=original.points().size();
			if (!added && b.equals(original.points().get(i)) &&
					(i==0 || preview.points.get(i-1).equals(original.points().get(i-1)))) continue;
			if (!clip.contains(b.pos())) continue;
			if (i!=0 && !b.branchStart()) {
				var a=preview.points.get(i-1);
				var mid=RouteCanvas.bend(a,b,false);
				int color=a.branchStart()?TEAL:GOLD;
				cam.line(e.g,a.pos(),mid,2.5,color);
				cam.line(e.g,mid,b.pos(),2.5,color);
			}
			if (cam.visible(b.pos())) e.g.drawBorder(cam.px(b.pos())-4,cam.py(b.pos())-4,9,9,GOLD);
		}
	}

	void rows(Editor e,MapCamera cam,Rulers rulers,View view) {
		e.pair("变换",()->choose(e,Page.PATTERN),"选择",()->choose(e,Page.SELECT));
		e.pair("吸附设置",()->choose(e,Page.SNAP),"辅助线",()->choose(e,Page.GUIDE));
		switch (page) {
			case PATTERN -> patterns(e,cam);
			case SELECT -> selections(e,view);
			case SNAP -> snapRows(e);
			case GUIDE -> guideRows(e,cam,rulers);
		}
	}

	private void patterns(Editor e,MapCamera cam) {
		if (preview!=null) {
			e.label("预览 · "+title,GOLD);
			e.pair("应用",()->apply(e),"取消",this::cancel);
		}
		e.label("变换 · "+(cam.pivot()==null?"以选区首点为中心":cam.pivot().toShortString()),TEAL);
		e.pair("顺转 90°",()->turn(e,cam,Turn.RIGHT),"逆转 90°",()->turn(e,cam,Turn.LEFT));
		e.pair("沿 X 镜像",()->turn(e,cam,Turn.MIRROR_X),"沿 Z 镜像",()->turn(e,cam,Turn.MIRROR_Z));
		e.row("平行线与阵列…",()->array(e));
		e.paragraph("Shift + 中键设置中心。镜像轴穿过中心，旋转和镜像只变更所选部分。",MUTED);
		e.paragraph("阵列沿行进方向右侧偏移，负数向左。金色为副本，青色为接入段。应用后请在检查页复核道岔与净空。",MUTED);
	}

	private void selections(Editor e,View view) {
		e.label("选择 · "+edit.size()+" 点",TEAL);
		e.pair("连续直道",()->straight(e,edit.leg()),"相连线路",()->connected(e));
		e.row("两点之间的最短路",()->select(e,()->selection.linked(true)));
		e.pair("站间",()->select(e,()->selection.between(true,Set.of())),
			"路口间",()->select(e,()->selection.between(false,e.locks())));
		e.pair("同高度",()->select(e,selection::level),"所有车站",()->select(e,selection::stations));
		e.pair("桥梁路段",()->select(e,()->selection.structures(view,true)),
			"隧道路段",()->select(e,()->selection.structures(view,false)));
		e.pair("扩大",()->select(e,()->selection.grow(true)),"缩小",()->select(e,()->selection.grow(false)));
		e.pair("反选",()->select(e,selection::invert),"取消选择",()->select(e,()->edit.select(-1,false)));
		e.row(through?"框选 · 穿透":"框选 · 仅可见控制点",through,()->through=!through);
		e.paragraph("按 Ctrl 选择两个点后可选最短路。相连线路沿控制点查找，站间与路口间沿当前线路扩展至边界。",MUTED);
	}

	private void snapRows(Editor e) {
		e.label("吸附 · 钢笔",TEAL);
		e.row("半径 "+inference.radius+" 像素",()->e.input("吸附半径 · 2 至 24 像素",""+inference.radius,s->{
			int r=Integer.parseInt(s);
			if (r<2 || r>24) throw new IllegalArgumentException("请输入 2 至 24");
			inference.radius=r;
		}));
		e.pair("全部开启",()->inference.enabled.addAll(EnumSet.allOf(Snap.class)),"仅端点",()->{
			inference.enabled.clear();
			inference.enabled.add(Snap.END);
			inference.clearTracking();
		});
		for (Snap snap:Snap.values()) {
			boolean active=inference.enabled.contains(snap);
			e.row((active?"✓ ":"    ")+snap.label,active,()->{
				if (active) inference.enabled.remove(snap);
				else inference.enabled.add(snap);
				inference.clearTracking();
			});
		}
		e.paragraph("悬停拐点约 0.35 秒显示参考线。同高度用于 Y 轴移动。空白处仍按单轴落笔。",MUTED);
	}

	void ruler(Editor e,Rulers.Span span) {
		try {
			if (span==null) throw new IllegalArgumentException("请先按 M 测量两点");
			inference.ruler(span);
			e.toast("已添加辅助对象 · 建模 → 辅助线");
		} catch (IllegalArgumentException bad) { e.toast(bad.getMessage()); }
	}

	private void addGuide(Editor e,MapCamera cam,Axis axis) {
		var origin=cam.pivot();
		if (origin==null && edit.selected>=0) origin=edit.points.get(edit.selected).pos();
		if (origin==null) { e.toast("请先选点或按 Shift + 中键设置中心"); return; }
		try {
			inference.add(new Guide(origin,axis));
			e.toast("已添加 · "+origin.toShortString());
		} catch (IllegalArgumentException bad) { e.toast(bad.getMessage()); }
	}

	void guideRows(Editor e,MapCamera cam,Rulers rulers) {
		e.label("辅助对象 · "+inference.guides.size()+" / 64",TEAL);
		e.pair(inference.visible?"隐藏":"显示",()->inference.visible=!inference.visible,
			inference.locked?"解锁":"锁定",()->inference.locked=!inference.locked);
		if (!inference.locked) {
			e.pair("沿 X",()->addGuide(e,cam,Axis.X),"沿 Z",()->addGuide(e,cam,Axis.Z));
			e.pair("参考点",()->addGuide(e,cam,Axis.PLANE),"平行偏移",()->e.input("直线法向坐标偏移 · 负数反向","16",
				value->inference.parallel(Integer.parseInt(value))));
			e.pair("标尺转换",()->ruler(e,rulers.size()==0?null:rulers.latest()),
				"清空",()->e.confirm("移除全部辅助点与辅助线？",inference.guides::clear));
			e.paragraph("以固定中心或所选点作图。按 M 测量后可把标尺转为辅助线，斜向标尺转为两个参考点。",MUTED);
		}
		for (int i=inference.guides.size()-1;i>=0;i--) {
			var g=inference.guides.get(i);
			e.label(g.title(),WHITE);
			e.pair("设为中心",()->{cam.focus(g.origin());cam.pin(g.origin());},"定位",()->e.locate(g.origin()));
			if (inference.locked) continue;
			e.pair("相对落点",()->e.input("从该点偏移 X Y Z · 追加到线尾","0 0 0",value->{
				String[] parts=value.split("[ ,，]+");
				if (parts.length!=3) throw new IllegalArgumentException("请输入三个偏移量");
				var p=g.origin().add(Integer.parseInt(parts[0]),Integer.parseInt(parts[1]),Integer.parseInt(parts[2]));
				e.change(()->{
					if (!e.valid(p) || edit.points.size()>=256) throw new IllegalArgumentException("坐标越界或已达上限");
					var before=edit.snapshot();
					edit.insert(p,edit.points.size());
					edit.checkGeometry(before.points());
				});
			}),"移除",()->inference.guides.remove(g));
		}
	}
}
