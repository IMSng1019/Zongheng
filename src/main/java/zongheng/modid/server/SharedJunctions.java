package zongheng.modid.server;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.template.Material;

import java.util.*;
import java.util.function.Predicate;

/**
 * The project placing a junction owns the modified cells of the through road.
 * Derive ownership from approved plans so a restart, retirement or version swap
 * never needs to rewrite historic drawings or reconcile a second on-disk ledger.
 */
final class SharedJunctions {
	private SharedJunctions() {}

	private static int reach(int width) {
		return width==0?12:width/2+1;
	}

	static boolean compatible(Project host,Project guest) {
		return host.stage==Stage.OPEN && !host.id.equals(guest.id) && host.dimension.equals(guest.dimension)
			&& host.draft!=null && guest.draft!=null && host.draft.width()==guest.draft.width();
	}

	// A same-height straight on both sides is required. Protect bridge piers,
	// station approaches and the machinery of existing junctions.
	static Set<BlockPos> intersections(Draft host,Plan existing,Plan guest) {
		if (guest.junctions().isEmpty()) return Set.of();
		int range=reach(host.width());
		var along=new HashSet<>(existing.centers());
		var result=new HashSet<BlockPos>();
		for (var joint:guest.junctions()) {
			if (!along.contains(joint)) continue;
			if (existing.junctions().stream().anyMatch(a->a.getSquaredDistance(joint)<(range+13)*(range+13))) continue;
			if (host.points().stream().anyMatch(a->a.station() && a.pos().getSquaredDistance(joint)<32*32)) continue;
			for (var d:List.of(Direction.SOUTH,Direction.EAST)) {
				boolean straight=true;
				for (int i=-range;i<=range;i++) if (!along.contains(joint.offset(d,i))) {
					straight=false;
					break;
				}
				if (straight) { result.add(joint); break; }
			}
		}
		return result;
	}

	private static boolean replaceable(Cell old) {
		return !old.pier() && !Material.machine(old.state()) && !old.state().hasBlockEntity();
	}

	static boolean covers(Set<BlockPos> joints,int width,Cell old) {
		if (joints.isEmpty() || !replaceable(old)) return false;
		var pos=old.pos();
		int range=reach(width);
		for (var a:joints) {
			if (Math.abs(a.getX()-pos.getX())<=range && Math.abs(a.getZ()-pos.getZ())<=range &&
					pos.getY()>=a.getY()-2 && pos.getY()<=a.getY()+3) return true;
		}
		return false;
	}

	// The asynchronous search may read only these frozen inputs, never project state or the world.
	record Reservation(Map<Long,Cell> cells,Draft draft,Plan plan,boolean compatible) {
		private void extend(Map<BlockPos,Direction> exits,int i,int adjacent,Set<BlockPos> centers) {
			var end=plan.centers().get(i);
			if (!centers.contains(end)) return;
			var delta=end.subtract(plan.centers().get(adjacent));
			var outward=Direction.fromVector(delta.getX(),0,delta.getZ());
			if (outward!=null && centers.contains(end.offset(outward)) && !centers.contains(end.offset(outward.getOpposite())))
				exits.put(end,outward);
		}

		Predicate<Cell> blocked(Plan candidate) {
			if (!compatible) return cell->cells.containsKey(cell.pos().asLong());
			var joints=intersections(draft,plan,candidate);
			var ends=new HashMap<BlockPos,Direction>();
			var centers=new HashSet<>(candidate.centers());
			var breaks=draft.centerBreaks();
			int start=0;
			for (int i=1;i<plan.centers().size();i++) {
				if (!breaks.contains(i+1) && i+1<plan.centers().size()) continue;
				if (i>start) {
					extend(ends,start,start+1,centers);
					extend(ends,i,i-1,centers);
				}
				start=i+1;
			}
			return cell->{
				var old=cells.get(cell.pos().asLong());
				if (old==null || covers(joints,draft.width(),old)) return false;
				if (cell.state()!=old.state() || !replaceable(old)) return true;
				// Share an actual end cross-section. Never use an identical
				// surface as permission to retrace an entire occupied road.
				int radius=draft.width()==0?2:draft.width()/2+1;
				for (var exit:ends.entrySet()) {
					var end=exit.getKey();
					int dx=end.getX()-cell.pos().getX(),dz=end.getZ()-cell.pos().getZ();
					if ((exit.getValue().getAxis()==Direction.Axis.X?dx:dz)==0 && Math.abs(dx)+Math.abs(dz)<=radius
							&& Math.abs(end.getY()-cell.pos().getY())<=3) return false;
				}
				return true;
			};
		}
	}

	record Source(Project project,boolean operating) {}

	static void refresh(Collection<Project> projects) {
		var active=new ArrayList<Project>();
		for (var p:projects) {
			if (p.active()) active.add(p);
			if (p.operating!=null) active.add(p.operating);
		}
		var junctions=active.stream().filter(p->p.plan!=null && !p.plan.junctions().isEmpty()).toList();
		for (var host:active) {
			if (host.stage!=Stage.OPEN || host.plan==null || host.draft==null) continue;
			var sources=new HashSet<Source>();
			for (var owner:junctions) if (compatible(host,owner)) sources.add(new Source(owner,owner.stage==Stage.OPEN));
			if (sources.equals(host.audit.sources)) continue;
			var owners=new HashMap<Long,Project>();
			var held=new HashSet<Long>();
			int range=reach(host.draft.width());
			for (var source:sources) {
				var owner=source.project;
				for (var joint:intersections(host.draft,host.plan,owner.plan)) {
					for (int x=-range;x<=range;x++) for (int z=-range;z<=range;z++) for (int y=-2;y<=3;y++) {
						long key=joint.add(x,y,z).asLong();
						var old=host.index().get(key);
						if (old==null || !replaceable(old) || !owner.index().containsKey(key)) continue;
						held.add(key);
						if (source.operating) owners.put(key,owner);
					}
				}
			}
			host.audit.sources=Set.copyOf(sources);
			if (owners.equals(host.audit.owners) && held.equals(host.audit.held)) continue;
			host.audit.owners=Map.copyOf(owners);
			host.audit.held=Set.copyOf(held);
			host.audit.restart(host);
		}
	}
}
