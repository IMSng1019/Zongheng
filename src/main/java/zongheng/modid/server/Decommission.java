package zongheng.modid.server;

import net.minecraft.block.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.template.Material;

import java.util.*;

import static zongheng.modid.server.LibraryService.ensure;

/** A read-only, paged field checklist. There is deliberately no server operation for breaking blocks. */
final class Decommission {
	private Decommission() {}

	static int source(Project p) {
		p.require(Stage.OPEN,Stage.RETIRED);
		ensure(p.operating==null,"旧线仍在运营，禁止回收");
		if (p.stage==Stage.RETIRED) return p.version;
		int previous=p.supersededVersion>0?p.supersededVersion:p.beforePublic?p.beforeVersion:0;
		ensure(previous>0 && previous<p.version,"没有已被替代的运营版本");
		return previous;
	}

	// Compare the actual two operating plans. Intermediate drafts and cancelled versions are not evidence
	// that a block was ever built. Keep the new line's supports even when they have no cell entry.
	static Index index(String project,int version,Plan old,Plan retained) {
		var keep=new HashSet<BlockPos>();
		if (retained!=null) {
			keep.addAll(retained.supports());
			for (var cell:retained.cells()) keep.add(cell.pos());
		}
		var candidates=new ArrayList<Cell>();
		for (var cell:old.cells()) if (!cell.state().isAir() && !keep.contains(cell.pos())) candidates.add(cell);
		// Group by chunk, then top down. Empty positions stay in the same slot on a later inspection.
		candidates.sort(Comparator.comparingInt((Cell c)->c.pos().getX()>>4)
			.thenComparingInt(c->c.pos().getZ()>>4).thenComparingInt(c->-c.pos().getY()));
		return new Index(project,version,retained,List.copyOf(candidates));
	}

	record Index(String project,int source,Plan retained,List<Cell> candidates) {
		boolean matches(Project p,int version) {
			return source==version && project.equals(p.id) && retained==(p.stage==Stage.OPEN?p.plan:null);
		}

		RemovalPage inspect(ServerPlayerEntity actor,Project p,Config cfg,List<Project> neighbors,int offset) {
			ensure(p.owner.equals(actor.getUuid()) && matches(p,Decommission.source(p)),"工程版本已变化或无权限");
			int size=candidates.size();
			ensure(offset>=0 && (offset==0 || offset<size),"请从第一批重新检查");
			var rows=new ArrayList<Removal>();
			int batchSize=Math.min(128,cfg.surveyPerTick);
			int end=Math.min(size,offset+batchSize);
			for (var cell:candidates.subList(offset,end)) rows.add(check(actor,p,cfg,neighbors,cell));
			return new RemovalPage(source,offset,size,batchSize,List.copyOf(rows));
		}
	}

	static String reservation(Project current,List<Project> neighbors,BlockPos pos) {
		long key=pos.asLong();
		if (current.stage==Stage.OPEN && current.reserves(key)) return "新线仍需此处";
		for (Project other:neighbors)
			if (other.dimension.equals(current.dimension) && other.active() && other.reserves(key)) return "其他工程共用";
		return "";
	}

	static boolean equipment(Cell cell) {
		var state=cell.state();
		return cell.pier() || state.hasBlockEntity() || Material.machine(state) || state.isOf(Blocks.REDSTONE_BLOCK)
			|| state.getBlock() instanceof DoorBlock || state.getBlock() instanceof LeverBlock
			|| state.getBlock() instanceof FallingBlock || state.getBlock() instanceof ButtonBlock;
	}

	static Removal check(ServerPlayerEntity actor,Project p,Config cfg,List<Project> neighbors,Cell cell) {
		var world=actor.getServerWorld();
		var pos=cell.pos();
		if (pos.getSquaredDistance(actor.getBlockPos())>48*48 || !Site.loaded(world,pos)
				|| !actor.getChunkFilter().isWithinDistance(pos.getX()>>4,pos.getZ()>>4))
			return new Removal(cell,"请到现场复核",false);
		if (!Site.permit(cfg,world,actor,p.dimension,pos)) return new Removal(cell,"权限或边界限制",false);
		String reason=reservation(p,neighbors,pos);
		if (!reason.isEmpty()) return new Removal(cell,reason,false);
		BlockState state=world.getBlockState(pos);
		if (state.isAir()) return new Removal(cell,"",true);
		if (state!=cell.state()) return new Removal(cell,"现场与原设计不同",false);
		if (equipment(cell) || world.getBlockEntity(pos)!=null || !world.getFluidState(pos).isEmpty())
			return new Removal(cell,"设备、支撑或含水方块",false);
		return new Removal(cell,"",false);
	}
}
