package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;

import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static zongheng.modid.client.ToolScreen.*;

/** Read-only observations until an explicitly previewed correction is applied to the draft. */
final class DesignChecks {
	private static final Pattern GRADE=Pattern.compile("高差 (\\d+) 格须 (\\d+) 格坡道，还差 (\\d+) 格，请移动控制点");
	record Finding(BlockPos pos,String reason,boolean blocking,int leg,int need,int shortage) {}
	record Repair(String label,RouteDraft result) {}
	private record Quote(Draft draft,long run,long count,Map<String,Integer> items,boolean uncertain) {}
	private record Preview(Draft before,Repair repair) {}

	private final RouteDraft edit;
	private final RouteLayers layers;
	private final Clip clip;
	private Quote last,prior;
	private Draft checked;
	private View checkedView;
	private List<Finding> findings=List.of();
	private int errors;
	private long length;
	private boolean pins=true,all;
	private Preview preview;

	DesignChecks(RouteDraft edit,RouteLayers layers,Clip clip) {
		this.edit=edit;
		this.layers=layers;
		this.clip=clip;
	}

	private static long run(Draft draft) {
		long result=0;
		for (int i=1;i<draft.points().size();i++)
			if (!draft.points().get(i).branchStart()) result+=RouteDraft.length(draft.points().get(i-1),draft.points().get(i));
		return result;
	}

	private static Quote quote(View view) {
		return new Quote(view.info().draft(),run(view.info().draft()),view.need().values().stream().mapToLong(Integer::longValue).sum(),
			view.need(),view.unknown()==null || !view.unknown().isEmpty() || view.plan().issues().stream().anyMatch(Issue::blocking));
	}

	void observe(View view) {
		if (view==null || view.plan()==null) return;
		var next=quote(view);
		if (last!=null && !last.draft.equals(next.draft)) prior=last;
		last=next;
		checked=null;
		cancel();
	}

	void clear() {
		last=prior=null;
		checked=null;
		checkedView=null;
		findings=List.of();
		errors=0;
		cancel();
	}

	boolean cancel() {
		boolean active=preview!=null;
		preview=null;
		return active;
	}

	void refresh(View view) {
		if (checked!=null && checkedView==view && checked.points().equals(edit.points) && checked.width()==edit.gauge &&
			checked.preset().equals(edit.preset) && checked.choices().equals(edit.choices) &&
			checked.names().equals(edit.names) && checked.title().equals(edit.route)) return;
		var draft=edit.snapshot();
		if (preview!=null && !draft.equals(preview.before)) cancel();
		if (view!=null && view.plan()!=null && view.info().draft().equals(draft) && (last==null || !last.draft.equals(draft)))
			observe(view);
		checked=draft;
		checkedView=view;
		length=run(draft);
		findings=inspect(draft,view);
		errors=(int)findings.stream().filter(Finding::blocking).count();
	}

	static List<Finding> inspect(Draft draft,View view) {
		var result=new ArrayList<Finding>();
		var points=draft.points();
		if (view!=null && view.plan()!=null && view.info().draft().equals(draft)) {
			for (var issue:view.plan().issues()) {
				int index=-1,need=0,missing=0;
				var match=GRADE.matcher(issue.reason());
				if (issue.blocking() && issue.pos()!=null && match.matches()) {
					int rise=Integer.parseInt(match.group(1));
					for (int i=0;i+1<points.size();i++) {
						Point a=points.get(i),b=points.get(i+1);
						if (b.branchStart() || !RouteDraft.along(issue.pos(),a,b) ||
							Math.abs(b.pos().getY()-a.pos().getY())!=rise) continue;
						if (index!=-1) { index=-1; break; }
						index=i;
					}
					need=Integer.parseInt(match.group(2));
					missing=Integer.parseInt(match.group(3));
				}
				result.add(new Finding(issue.pos(),issue.reason(),issue.blocking(),index,need,missing));
			}
			result.sort(Comparator.comparing(Finding::blocking).reversed());
			return result;
		}

		// No survey yet. Check the geometric minimum before station and bend reservations.
		// Custom ice lifts and custom templates are left to the server.
		for (int i=0;i+1<points.size();i++) {
			Point a=points.get(i),b=points.get(i+1);
			if (b.branchStart()) continue;
			if (a.station() && i>0 && !a.branchStart()) {
				var previous=RouteCanvas.bend(points.get(i-1),a,false);
				var next=RouteCanvas.bend(a,b,false);
				if (next.equals(a.pos())) next=b.pos();
				if (previous.getX()!=next.getX() && previous.getZ()!=next.getZ())
					result.add(new Finding(a.pos(),"站区必须在直道，请移动站点或路口",true,-1,0,0));
			}
			int dx=Math.abs(a.pos().getX()-b.pos().getX()),dz=Math.abs(a.pos().getZ()-b.pos().getZ());
			int run=Math.max(dx,dz),rise=Math.abs(a.pos().getY()-b.pos().getY());
			if (run==0) {
				result.add(new Finding(a.pos(),"控制点同列，请横向移开一端以预留坡长",true,i,0,0));
				continue;
			}
			if (draft.width()!=0 || rise==0) continue;
			int rate="default".equals(draft.segment(i))?switch (draft.choices().getOrDefault("SLOPE","")) {
				case "k=0.25斜坡" -> 4;
				case "k=0.33斜坡" -> 3;
				case "k=0.5斜坡" -> 2;
				default -> 1;
			}:1;
			int need=rise*rate;
			if (run<need) result.add(new Finding(a.pos(),"坡道约需 "+need+" 格 · 现有 "+run+" 格 · 差 "+(need-run)+" 格",true,i,need,need-run));
		}
		return result;
	}

	// Restrict automatic changes to one unambiguous straight span. No terrain, bridge,
	// ownership or equipment issue can produce a world mutation from this panel.
	static List<Repair> repairs(Draft base,Finding issue,Set<BlockPos> locks,Predicate<BlockPos> valid) {
		if (issue.blocking && issue.pos!=null && issue.reason.equals("站区必须在直道，请移动站点或路口"))
			return stationRepairs(base,issue.pos,locks);
		int i=issue.leg;
		if (i<0 || issue.shortage<=0 || issue.need<=0 || i+1>=base.points().size()) return List.of();
		var a=base.points().get(i).pos();
		var b=base.points().get(i+1).pos();
		int dx=Integer.signum(b.getX()-a.getX()),dz=Integer.signum(b.getZ()-a.getZ());
		if ((dx==0)==(dz==0)) return List.of();
		var options=new ArrayList<Repair>();
		int rise=b.getY()-a.getY();
		for (int end:new int[]{i+1,i}) {
			int sign=end==i?-1:1;
			for (int action=0;action<2;action++) {
				BlockPos delta;
				String label="点 "+(end+1);
				if (action==0) {
					delta=new BlockPos(dx*sign*issue.shortage,0,dz*sign*issue.shortage);
					label+=" · 延长 "+issue.shortage+" 格";
				} else {
					int less=(int)Math.min(Math.abs(rise),Math.ceil((double)issue.shortage*Math.abs(rise)/issue.need));
					if (less==0) continue;
					delta=new BlockPos(0,-Integer.signum(rise)*sign*less,0);
					label+=(delta.getY()<0?" · 降低 ":" · 抬高 ")+less+" 格";
				}
				try {
					var moved=Orthogonal.transform(base.points(),Set.of(end),delta);
					RouteDraft.protectJunctions(base.points(),moved,locks);
					var work=new RouteDraft();
					work.load(base);
					int count=0;
					for (int j=0;j<moved.size();j++) if (!moved.get(j).equals(base.points().get(j))) {
						if (!valid.test(moved.get(j).pos()) || locks.contains(base.points().get(j).pos()))
							throw new IllegalArgumentException("锁定或越界");
						work.points.set(j,moved.get(j));
						count++;
					}
					work.checkGeometry(base.points());
					work.snapshot().validateBranches();
					work.select(end,false);
					if (count>1) label+=" · 联动 "+(count-1)+" 点";
					options.add(new Repair(label,work));
				} catch (IllegalArgumentException unavailable) {
					// The opposite end or the other operation can still be valid.
				}
			}
		}
		if (base.choices().containsKey("SLOPE")) {
			var work=new RouteDraft();
			work.load(base);
			work.choices.remove("SLOPE");
			work.choices.remove("@prefer.SLOPE");
			work.select(i,true);
			options.add(new Repair("全线坡道改为自动选型",work));
		}
		return options;
	}

	private static List<Repair> stationRepairs(Draft base,BlockPos pos,Set<BlockPos> locks) {
		var original=new RouteDraft();
		original.load(base);
		var choices=new ArrayList<Repair>();
		for (int i=0;i<original.points.size();i++) {
			Point old=original.points.get(i);
			if (!old.pos().equals(pos) || !old.station() || original.shared(i)) continue;
			for (int step:new int[]{-1,1}) {
				for (int j=i+step;j>=0 && j<original.points.size();j+=step) {
					if (original.end(Math.min(j,j-step))) break;
					Point target=original.points.get(j);
					if (target.station() || original.shared(j) || !target.junction().isBlank() || locks.contains(target.pos())) break;
					var work=new RouteDraft();
					work.load(base);
					work.points.set(i,new Point(pos,false,old.xFirst(),old.junction(),old.branchStart()));
					work.points.set(j,new Point(target.pos(),true,target.xFirst(),""));
					try { work.checkGeometry(base.points()); }
					catch (IllegalArgumentException conflict) { continue; }
					work.select(j,false);
					choices.add(new Repair("车站移到点 "+(j+1),work));
					break;
				}
			}
			break;
		}
		return choices;
	}

	private static String signed(long number) { return number>0?"+"+number:Long.toString(number); }

	String status() {
		if (checked==null || checked.points().size()<2) return "";
		String risk=errors==0?"":"阻断 "+errors+" · ";
		if (last==null) return risk+"待核料";
		if (!last.draft.equals(checked)) {
			if (last.uncertain || last.run==0 || last.draft.width()!=checked.width() ||
					!last.draft.preset().equals(checked.preset()) || !last.draft.choices().equals(checked.choices()) ||
					length==last.run) return risk+"待重算";
			long delta=Math.round((length-last.run)*(double)last.count/last.run);
			return risk+"按长度估 "+signed(delta)+" 件";
		}
		return risk+(last.uncertain?"暂计 ":"用料 ")+last.count+" 件"+(prior==null?"":" · "+signed(last.count-prior.count));
	}

	void draw(Editor e,MapCamera cam,View view,boolean current) {
		if (!current) return;
		refresh(view);
		if (preview!=null) ghost(e,cam);
		if (!pins || findings.isEmpty()) return;
		var occupied=new ArrayList<BlockPos>();
		String tooltip=null;
		int tipX=0,tipY=0,tipColor=GOLD;
		for (var f:findings) {
			var p=f.pos;
			if (p==null || !f.blocking && !all || !clip.contains(p) || !cam.visible(p)) continue;
			if (layers.filtered() && (view==null?f.leg<0 || !layers.leg(f.leg):!layers.modelClip().contains(p))) continue;
			int px=cam.px(p),py=cam.py(p);
			if (!cam.inside(px,py) || cam.height()<60) continue;
			int x=px+17<cam.left()+cam.width()?px+11:px-11;
			int y=py-18>cam.top()?py-12:py+12;
			boolean nearby=false;
			for (var existing:occupied) if (Math.abs(x-existing.getX())<40 && Math.abs(y-existing.getY())<32) {
				nearby=true;
				break;
			}
			if (nearby) continue;
			occupied.add(new BlockPos(x,y,0));
			int color=f.blocking?RED:GOLD;
			e.g.fill(x-5,y-6,x+6,y+6,0xef101719);
			e.g.drawBorder(x-5,y-6,11,12,color);
			e.text("!",x-1,y-4,color);
			if (Math.abs(e.mx-x)<=6 && Math.abs(e.my-y)<=7) {
				tooltip=e.shorten(f.reason,cam.width()-16);
				tipX=x;
				tipY=y;
				tipColor=color;
			}
			if (occupied.size()>=Math.max(2,Math.min(10,cam.width()*cam.height()/6000))) break;
		}
		if (tooltip!=null) {
			int w=e.textWidth(tooltip);
			int left=Math.max(cam.left()+4,Math.min(cam.left()+cam.width()-w-5,tipX-w/2));
			int top=tipY-25<cam.top()?tipY+11:tipY-20;
			e.g.fill(left-3,top-2,left+w+3,top+11,0xf5101719);
			e.text(tooltip,left,top,tipColor);
		}
	}

	private void ghost(Editor e,MapCamera cam) {
		var next=preview.repair.result;
		for (int i=0;i<next.points.size();i++) {
			var b=next.points.get(i);
			boolean changed=!b.equals(edit.points.get(i));
			if (i>0 && !b.branchStart() && (changed || !next.points.get(i-1).equals(edit.points.get(i-1)))) {
				var a=next.points.get(i-1);
				var c=RouteCanvas.bend(a,b,false);
				if (clip.contains(a.pos()) || clip.contains(b.pos())) {
					cam.line(e.g,a.pos(),c,2.5,TEAL);
					cam.line(e.g,c,b.pos(),2.5,TEAL);
				}
			}
			if (changed && clip.contains(b.pos()) && cam.visible(b.pos()))
				e.g.drawBorder(cam.px(b.pos())-5,cam.py(b.pos())-5,11,11,TEAL);
		}
	}

	private void propose(Editor e,Repair option) {
		try {
			layers.validate(checked,option.result.snapshot());
			layers.modeling.cancel();
			preview=new Preview(checked,option);
			e.scroll=0;
		} catch (IllegalArgumentException denied) { e.toast(denied.getMessage()); }
	}

	private void apply(Editor e) {
		if (preview==null || !preview.before.equals(edit.snapshot())) {
			cancel();
			e.toast("草稿已变化，请重新选择修复方案");
			return;
		}
		var next=preview.repair.result;
		cancel();
		e.change(()->{
			if (next.points.stream().anyMatch(p->!e.valid(p.pos()))) throw new IllegalArgumentException("当前世界边界已变");
			RouteDraft.protectJunctions(edit.points,next.points,e.locks());
			edit.applyPreview(next);
		});
	}

	void rows(Editor e,View view,View saved) {
		refresh(view);
		if (preview!=null) {
			e.label("预览 · "+preview.repair.label,TEAL);
			e.paragraph("青色为建议改线。只修改草稿，应用后仍需服务端重新勘察。",MUTED);
			e.pair("应用并重算",()->apply(e),"取消",this::cancel);
		}
		e.label("设计复核 · "+length+" 格",TEAL);
		e.label(status(),errors>0?RED:WHITE);
		e.pair(pins?"隐藏标记":"显示标记",()->pins=!pins,all?"只看阻断":"含提醒",()->all=!all);
		if (view==null) e.paragraph("本机仅检查最低坡长和重合点。拖动时按上次每格平均用料粗估，待服务端重新核料。",MUTED);
		else if (view.unknown()!=null && !view.unknown().isEmpty())
			e.paragraph(view.unknown().size()+" 格未勘察，材料仍可能变化。",GOLD);
		int count=all?findings.size():errors;
		if (count==0) e.label(view==null?"暂未发现几何问题":"本次无"+(all?"检查项":"阻断项"),TEAL);
		int start=e.pageOf("设计问题",count,4);
		for (var f:findings.subList(start,Math.min(start+4,count))) {
			e.paragraph(f.reason,f.blocking?RED:GOLD);
			if (f.pos!=null) e.row("定位 "+f.pos.toShortString(),()->e.locate(f.pos));
			if (e.editing()) for (var option:repairs(checked,f,e.locks(),e::valid))
				e.row("预览 "+option.label,()->propose(e,option));
		}
		e.row("现场问题与勘察",()->e.tab(Editor.Tab.CHECKS));
		if (view==null || last==null || !last.draft.equals(checked)) return;
		boolean vsSaved=saved!=null && saved.plan()!=null && !saved.info().draft().equals(checked);
		var base=vsSaved?quote(saved):prior;
		if (base==null) return;
		e.label((vsSaved?"与已存版":"与上次试算")+" · "+signed(last.count-base.count)+" 件",TEAL);
		if (last.uncertain || base.uncertain) e.label("含待勘察或未通过方案",GOLD);
		var changes=new TreeMap<>(last.items);
		base.items.forEach((key,n)->changes.merge(key,-n,Integer::sum));
		changes.values().removeIf(n->n==0);
		int page=e.pageOf("物料差额",changes.size(),8);
		for (var item:changes.entrySet().stream().skip(page).limit(8).toList()) {
			var label=Registries.ITEM.get(new Identifier(item.getKey())).getName().getString();
			e.label(label+" "+signed(item.getValue()),item.getValue()>0?GOLD:TEAL);
		}
	}
}
