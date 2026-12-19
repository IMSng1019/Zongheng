package zongheng.modid.server;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;

/** Bound both the number of projects per reply and the geometry sent by the overview. */
final class Catalog {
	record Page(List<Project> projects,boolean more) {}
	private Catalog() {}

	static List<String> dimensions(Collection<Project> projects,UUID user,boolean op,String current) {
		var visible=new LinkedHashSet<String>();
		visible.add(current);
		for (var p:projects) if (p.operating!=null || p.active() && p.canSee(user,op)) visible.add(p.dimension);
		return List.copyOf(visible);
	}

	static Page page(Collection<Project> projects,UUID user,boolean op,String dimension,int page,String selection) {
		boolean map=dimension!=null;
		int size=map?16:20;
		long skip=(long)page*size;
		boolean more=false;
		var result=new ArrayList<Project>();
		Project chosen=null;
		for (var project:projects) {
			if (map && !dimension.equals(project.dimension)) continue;
			var visible=project.canSee(user,op)?project:project.operating;
			if (visible==null || !visible.canSee(user,op)) continue;
			if (selection.equals(visible.id)) chosen=visible;
			for (var p=visible;p!=null;p=map?p.operating:null) {
				if (map && p.stage!=Stage.OPEN && p.stage!=Stage.LOADED && !p.active()) continue;
				if (skip-->0) continue;
				if (result.size()<size) result.add(p);
				else more=true;
			}
			if (more && (map || selection.isEmpty() || chosen!=null)) break;
		}
		if (!map && chosen!=null && !result.contains(chosen)) result.add(chosen);
		return new Page(result,more);
	}

	static Line line(Project p,UUID user) {
		var stations=new LinkedHashMap<Long,String>();
		int number=0;
		for (Point point:p.draft.points()) if (point.station()) {
			long key=point.pos().asLong();
			stations.put(key,p.crew.cities.getOrDefault(key,p.draft.title()+" · "+(++number)+" 站"));
		}
		if (p.mapPath==null) {
			var anchors=new HashSet<>(stations.keySet());
			for (BlockPos pos:p.plan.junctions()) anchors.add(pos.asLong());
			var path=new ArrayList<BlockPos>();
			var all=p.plan.centers();
			var breaks=p.draft.centerBreaks();
			var mapBreaks=new HashSet<Integer>();
			for (int i=0;i<all.size();i++) {
				var at=all.get(i);
				if (breaks.contains(i)) mapBreaks.add(path.size());
				if (i>0 && i+1<all.size() && !breaks.contains(i) && !breaks.contains(i+1) && !anchors.contains(at.asLong())) {
					var prev=all.get(i-1);
					var next=all.get(i+1);
					if (at.getY()==prev.getY() && at.getY()==next.getY() &&
						at.getX()-prev.getX()==next.getX()-at.getX() &&
						at.getZ()-prev.getZ()==next.getZ()-at.getZ()) continue;
				}
				path.add(at);
			}
			p.mapPath=List.copyOf(path);
			p.mapBreaks=Set.copyOf(mapBreaks);
		}
		return new Line(p.info(user),p.mapPath,stations,p.plan.junctions(),
			p.faults.stream().limit(128).map(BlockPos::fromLong).toList(),p.faults.size(),
			JunctionControl.jams(p),JunctionControl.status(p),p.mapBreaks);
	}
}
