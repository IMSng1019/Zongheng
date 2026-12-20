package zongheng.modid.server;

import net.minecraft.block.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.plan.TrackSafety;
import zongheng.modid.template.Material;
import java.util.*;

import static zongheng.modid.server.LibraryService.ensure;

/** A repair quote is scoped to one approved version and never authorizes clearing. */
final class Maintenance {
	private Maintenance() {}

	private static String manual(Project p,Cell c,BlockPos pos,ServerWorld w) {
		if (p.audit.held.contains(pos.asLong())) return "共用路口，请由接入工程复核维修";
		if (!Site.loaded(w,pos)) return "区块未加载，需到场复核";
		if (c==null) return "请人工修复基础";
		var state=c.state();
		if (state.isAir()) return "净空受阻，请人工清障";
		if (state.hasBlockEntity() || Material.machine(state) || state.isOf(Blocks.REDSTONE_BLOCK) ||
				state.getBlock() instanceof DoorBlock || state.getBlock() instanceof LeverBlock ||
				state.getBlock() instanceof FallingBlock || p.plan.controlledRails().contains(pos.asLong()) ||
				p.plan.junctions().stream().anyMatch(a->Math.abs(a.getX()-pos.getX())<=12 &&
					Math.abs(a.getZ()-pos.getZ())<=12 && Math.abs(a.getY()-pos.getY())<=7))
			return "设备或联动结构，请人工检查";
		if (!w.getBlockState(pos).isAir() || w.getBlockEntity(pos)!=null) return "现场有方块或供电异常，请人工核对";
		if (!state.canPlaceAt(w,pos)) return "请先修复支撑";
		if (state.getBlock() instanceof AbstractRailBlock) {
			var high=TrackSafety.uphill(state);
			if (high!=null && !Block.hasTopRim(w,pos.offset(high))) return "请先修复高侧轨基";
		}
		return null;
	}

	private static Repair quote(Project p,ServerPlayerEntity actor,Config config) {
		var cells=new ArrayList<Cell>();
		var manual=new ArrayList<Issue>();
		var cost=new TreeMap<String,Integer>();
		var world=actor.getServerWorld();
		int checked=0;
		// Rotate past manual positions so large lists cannot hide repairable damage.
		var keys=new ArrayList<>(p.faults);
		int begin=keys.isEmpty()?0:Math.floorMod(p.repairOffset,keys.size());
		for (;checked<keys.size() && checked<config.surveyPerTick && cells.size()<config.blocksPerTick && manual.size()<128;checked++) {
			long key=keys.get((begin+checked)%keys.size());
			BlockPos pos=BlockPos.fromLong(key);
			var cell=p.index().get(key);
			if (Audit.check(world,p,cell,pos)==Audit.Result.OK) continue;
			String reason=manual(p,cell,pos,world);
			if (reason==null && !Site.permit(config,world,actor,p.dimension,pos)) reason="该位置无施工权限";
			if (reason!=null) {
				manual.add(new Issue(pos,reason,true));
				continue;
			}
			cells.add(cell);
			Site.cost(cost,cell.state());
		}
		p.repairOffset=begin+checked;
		return new Repair(UUID.randomUUID().toString(),List.copyOf(cells),Map.copyOf(cost),List.copyOf(manual),keys.size()-checked);
	}

	static String handle(Project p,ServerPlayerEntity actor,Config cfg,Store store,String command) {
		UUID user=actor.getUuid();
		boolean owner=user.equals(p.owner);
		ensure(owner || p.invites.contains(user),"仅工程成员可参与维修");
		var world=actor.getServerWorld();
		if (command.equals("scan")) {
			ensure(p.crew.supervisor(p,user),"需要监工权限");
			if (p.faults.isEmpty()) {
				p.repair=null;
				Atp.request(p);
				return "暂无确认故障，已安排巡检，稍后刷新";
			}
			p.repair=quote(p,actor,cfg);
			return "本批可补建 "+p.repair.cells().size()+" 格 · 需人工处理 "+p.repair.manual().size()+" 处";
		}
		var repair=p.repair;
		ensure(repair!=null && !repair.cells().isEmpty(),"请先检查维修缺口");
		if (command.equals("give "+repair.token())) {
			p.crew.remember(actor);
			return "维修入库 "+new InventoryOps(actor,store).give(p,"",repair.cost())+" 件";
		}
		ensure(owner && command.equals("fix "+repair.token()),"仅发起人可确认当前维修单，请先刷新");
		boolean free=InventoryOps.freeMaterials(actor);
		if (!free) p.ledger.require(repair.cost());
		for (Cell c:repair.cells()) {
			ensure(p.faults.contains(c.pos().asLong()) && p.index().get(c.pos().asLong())==c &&
				manual(p,c,c.pos(),world)==null && Site.permit(cfg,world,actor,p.dimension,c.pos()),
				"维修位置或权限已变化，请重查 "+c.pos().toShortString());
		}
		p.repair=null;
		p.freeBatch=free;
		for (var c:repair.cells()) p.prepared.add(c.pos().asLong());
		store.progress(p);
		try {
			for (Cell c:repair.cells()) {
				ensure(manual(p,c,c.pos(),world)==null && Site.permit(cfg,world,actor,p.dimension,c.pos()) &&
					world.setBlockState(c.pos(),c.state(),Block.NOTIFY_LISTENERS|Block.FORCE_STATE|Block.SKIP_DROPS),
					"现场有变，已停止维修 "+c.pos().toShortString());
				Construction.charge(p,c);
				p.prepared.remove(c.pos().asLong());
				if (c.state().isOf(Blocks.POWERED_RAIL))
					world.updateNeighbor(c.pos(),world.getBlockState(c.pos().down()).getBlock(),c.pos().down());
			}
		} finally {
			// The write-ahead checkpoint handles process loss. A live failure
			// must never charge a later cell that a neighbor update occupied.
			p.prepared.clear();
			store.progress(p);
			Atp.request(p);
		}
		return "已补建 "+repair.cells().size()+" 格，等待巡检确认";
	}
}
