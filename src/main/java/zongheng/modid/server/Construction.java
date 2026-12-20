package zongheng.modid.server;

import net.minecraft.block.*;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.enums.RailShape;
import net.minecraft.item.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.template.Material;
import zongheng.modid.plan.TrackSafety;

import java.util.*;

public final class Construction {
	private final Config config;
	private final Store store;
	Construction(Config config, Store store) {
		this.config=config;
		this.store=store;
	}

	static Plan ordered(Plan plan) {
		List<Cell> cells=new ArrayList<>(plan.cells());
		cells.sort(Comparator.comparingInt((Cell c)->priority(c.state())).thenComparingInt(c->c.pos().getY()));
		return new Plan(cells,plan.issues(),plan.filters(),plan.centers(),plan.supports(),plan.junctions(),plan.extensionCost(),plan.stationStops(),plan.controlledRails());
	}

	private static int priority(BlockState s) {
		if (s.isAir()) return 0;
		if (s.getBlock() instanceof AbstractRailBlock) return 4;
		if (s.getBlock() instanceof WallTorchBlock || s.getBlock() instanceof TorchBlock ||
				s.getBlock() instanceof AbstractRedstoneGateBlock || s.getBlock() instanceof RedstoneWireBlock ||
				s.getBlock() instanceof ButtonBlock || s.getBlock() instanceof LeverBlock) return 3;
		if (Material.machine(s) || s.hasBlockEntity()) return 2;
		return 1;
	}

	public static boolean stable(Cell c,BlockState actual) {
		if (Site.matches(c,actual)) return true;
		if (c.state().getBlock()!=actual.getBlock()) return false;
		for (var prop:actual.getProperties()) {
			if (prop==Properties.POWERED || prop==Properties.POWER || prop==Properties.LIT || prop==Properties.ENABLED ||
					prop==Properties.OPEN || prop==Properties.TRIGGERED || prop==Properties.LOCKED || prop==Properties.EXTENDED) continue;
			if (!actual.get(prop).equals(c.state().get(prop))) return false;
		}
		return true;
	}

	// The eight tees on a known machine can connect the ring laterally or
	// curve out to the approach. Its four corners can rest on either flat
	// axis after a pulse. The controller seats their curves before entry.
	public static boolean stable(Plan plan,Cell c,BlockState actual) {
		if (stable(c,actual)) return true;
		if (!actual.isOf(Blocks.RAIL) || !c.state().isOf(Blocks.RAIL)
				|| !actual.get(Properties.WATERLOGGED).equals(c.state().get(Properties.WATERLOGGED))) return false;
		var shape=actual.get(Properties.RAIL_SHAPE);
		for (BlockPos center:plan.junctions()) {
			var d=c.pos().subtract(center);
			int x=d.getX(),z=d.getZ();
			if (d.getY()!=0 || Math.min(Math.abs(x),Math.abs(z))<1 ||
					Math.max(Math.abs(x),Math.abs(z))!=2 || !JunctionControl.standard(plan,center)) continue;
			if (Math.abs(x)==2 && Math.abs(z)==2)
				return shape==RailShape.NORTH_SOUTH || shape==RailShape.EAST_WEST;
			if (Math.abs(x)==2) return shape==RailShape.NORTH_SOUTH || (x<0
				? shape==RailShape.NORTH_WEST || shape==RailShape.SOUTH_WEST
				: shape==RailShape.NORTH_EAST || shape==RailShape.SOUTH_EAST);
			return shape==RailShape.EAST_WEST || (z<0
				? shape==RailShape.NORTH_EAST || shape==RailShape.NORTH_WEST
				: shape==RailShape.SOUTH_EAST || shape==RailShape.SOUTH_WEST);
		}
		return false;
	}

	static void inherit(Project p,Project prior) {
		for (Filter f:p.plan.filters()) {
			long key=f.pos().asLong();
			if (f.label().equals(prior.filled.get(key)) || p.operating!=null &&
					f.label().equals(p.operating.filled.get(key))) p.filled.put(key,f.label());
		}
	}

	// Only the same project may reuse a device in a valid dynamic state.
	// Both versions must agree on the exact intended block, including facing.
	static boolean reusable(ServerWorld world,Project p,Cell c,BlockState actual) {
		if (Site.matches(c,actual)) return true;
		var live=p.operating;
		if (live==null || live.stage!=Stage.OPEN || !live.id.equals(p.id) || !live.dimension.equals(p.dimension)) return false;
		var old=live.index().get(c.pos().asLong());
		return old!=null && old.state()==c.state() && !live.removed.contains(c.pos().asLong()) &&
			intact(world,live,old,actual) && intact(world,p,c,actual);
	}

	// A running machine can move its reference block one cell forward.
	// Accept the displaced block only with the matching approved piston behind it.
	static boolean intact(ServerWorld world,Project p,Cell c,BlockState actual) {
		if (stable(p.plan,c,actual)) return true;
		// A one-tick pulse can leave the cargo ahead of a retracted sticky
		// piston. Restrict these allowances to a verified machine's interior.
		if (p.plan.filters().size()>=12 && p.plan.junctions().stream().anyMatch(a->
				Math.abs(a.getX()-c.pos().getX())<=12 && Math.abs(a.getZ()-c.pos().getZ())<=12 &&
				a.getY()>c.pos().getY() && a.getY()-c.pos().getY()<=6 && JunctionControl.standard(p.plan,a))) {
			if (actual.isOf(Blocks.REDSTONE_WIRE) && c.state().isOf(Blocks.REDSTONE_WIRE)) return true;
			// Parallel powered and activator rails in the enclosed logic below
			// the deck transmit pulses. Neighbour updates can change their flat
			// axis. No service track or ordinary rail receives this allowance.
			if (actual.isOf(c.state().getBlock()) && (actual.isOf(Blocks.POWERED_RAIL) || actual.isOf(Blocks.ACTIVATOR_RAIL))
					&& TrackSafety.uphill(actual)==null && TrackSafety.uphill(c.state())==null
					&& actual.get(Properties.WATERLOGGED).equals(c.state().get(Properties.WATERLOGGED))) return true;
			if (actual.isAir() && !c.state().isAir()) {
				for (var dir:net.minecraft.util.math.Direction.Type.HORIZONTAL) {
					var base=c.pos().offset(dir.getOpposite());
					var target=c.pos().offset(dir);
					var piston=p.index().get(base.asLong());
					if (piston!=null && piston.state().isOf(Blocks.STICKY_PISTON) && piston.state().get(Properties.FACING)==dir &&
							Site.loaded(world,base) && Site.loaded(world,target) && stable(piston,world.getBlockState(base)) &&
							stable(c,world.getBlockState(target)) && !p.index().containsKey(target.asLong())) return true;
				}
			}
		}
		if (!actual.isOf(Blocks.PISTON_HEAD) && !actual.isOf(Blocks.MOVING_PISTON)) return false;
		var dir=actual.get(Properties.FACING);
		var base=c.pos().offset(dir.getOpposite());
		var target=c.pos().offset(dir);
		var piston=p.index().get(base.asLong());
		if (piston==null || !piston.state().isOf(Blocks.STICKY_PISTON) || piston.state().get(Properties.FACING)!=dir
				|| !Site.loaded(world,base) || !Site.loaded(world,target)) return false;
		var state=world.getBlockState(base);
		if (!stable(piston,state) || !state.get(Properties.EXTENDED)) return false;
		var moved=world.getBlockState(target);
		if (moved.isOf(Blocks.MOVING_PISTON) && world.getBlockEntity(target) instanceof net.minecraft.block.entity.PistonBlockEntity be)
			moved=be.getPushedBlock();
		return stable(c,moved);
	}

	static ItemStack tag(String label,int n) {
		return new ItemStack(Items.NAME_TAG,n).setCustomName(Text.literal(label));
	}

	static void kit(HopperBlockEntity hopper,String label) {
		hopper.setStack(0,tag(label,2));
		for (int i=1;i<5;i++) hopper.setStack(i,tag("占位符",i==1?6:5));
		hopper.markDirty();
	}

	static boolean settled(HopperBlockEntity hopper,String label) {
		if (!ItemStack.areEqual(hopper.getStack(0),tag(label,1))) return false;
		for (int i=1;i<5;i++) if (!ItemStack.areEqual(hopper.getStack(i),tag("占位符",i==1?6:5))) return false;
		return true;
	}

	// A matching card can be in transit. Old installations keep their existing physical filler.
	static boolean working(HopperBlockEntity hopper,String label) {
		int count=hopper.getStack(0).getCount();
		if ((count!=1 && count!=2) || !ItemStack.areEqual(hopper.getStack(0),tag(label,count))) return false;
		boolean legacy=hopper.getStack(1).isOf(Items.STONE_BUTTON);
		for (int i=1;i<5;i++) {
			int n=i==1?6:5;
			var expected=legacy?new ItemStack(Items.STONE_BUTTON,n):tag("占位符",n);
			if (!ItemStack.areEqual(hopper.getStack(i),expected)) return false;
		}
		return true;
	}

	private void access(ServerWorld world,ServerPlayerEntity player, Project p,BlockPos pos) {
		if (!Site.permit(config,world,player,p.dimension,pos)) throw new IllegalStateException("施工权限失效 "+pos.toShortString());
		if (!Site.loaded(world,pos)) {
			Site.request(world,pos);
			if (++p.waitingTicks>120) throw new IllegalStateException("区块暂不可用 "+pos.toShortString());
			throw new Waiting();
		}
	}

	private static final class Waiting extends RuntimeException {
		Waiting() { super(null,null,false,false); }
	}

	/** Reconcile an interrupted batch against the loaded world, before accepting any cancellation. */
	boolean reconcile(Project p,ServerWorld world,int budget) {
		if (p.filling!=null) {
			Filter f=p.filling;
			if (!Site.loaded(world,f.pos())) {
				Site.request(world,f.pos());
				return false;
			}
			if (!(world.getBlockEntity(f.pos()) instanceof HopperBlockEntity hopper) ||
					!hopper.isEmpty() && (!working(hopper,f.label()) || !hopper.getStack(1).isOf(Items.NAME_TAG))) {
				p.note="待确认装填与槽位不符，保留物品，请核对识别漏斗 "+f.pos().toShortString();
				p.recover=false;
				return false;
			}
			// Empty means the prepared operation did not reach this world
			// save. Release the reservation, letting START retry or CANCEL refund.
			if (!hopper.isEmpty()) confirmKit(p,f);
			p.filling=null;
			store.save();
		}
		for (var it=p.prepared.iterator();it.hasNext();) {
			if (budget--<=0) return false;
			var c=p.index().get(it.next());
			if (!Site.loaded(world,c.pos())) {
				Site.request(world,c.pos());
				return false;
			}
			var state=world.getBlockState(c.pos());
			if (intact(world,p,c,state)) charge(p,c);
			it.remove();
		}
		return true;
	}

	static void charge(Project p,Cell c) {
		if (p.freeBatch) return;
		var paid=new HashMap<String,Integer>();
		Site.cost(paid,c.state());
		p.ledger.spend(paid);
	}

	private static void confirmKit(Project p,Filter f) {
		if (f.label().equals(p.filled.get(f.pos().asLong()))) return;
		if (!p.freeBatch) p.ledger.spend(Site.KIT);
		p.filled.put(f.pos().asLong(),f.label());
	}

	void tick(Project p,ServerPlayerEntity player) {
		try {
			advance(p,player);
			p.waitingTicks=0;
		} catch (Waiting waiting) {
			p.note="等待已勘察区块重新加载";
		}
	}

	private void advance(Project p,ServerPlayerEntity player) {
		if (player==null || !player.getServerWorld().getRegistryKey().getValue().toString().equals(p.dimension))
			throw new IllegalStateException("等待发起人返回本维度后复核续建");
		boolean free=player.getUuid().equals(p.owner) && InventoryOps.freeMaterials(player);
		if (p.freeBatch && !free) throw new IllegalStateException("创造 OP 免耗材已失效，请复核用料后续建");
		p.freeBatch=free;
		ServerWorld w=player.getServerWorld();
		List<Cell> cells=p.plan.cells();
		int n=cells.size();
		if (!p.plan.supports().isEmpty()) {
			var at=p.plan.supports().get(Math.floorMod(p.foundation,p.plan.supports().size()));
			access(w,player,p,at);
			if (!w.getBlockState(at).isSolidBlock(w,at)) throw new IllegalStateException("桥基失去支撑，请重新审核 "+at.toShortString());
			p.foundation++;
		}
		if (p.cursor<n) {
			List<Cell> batch=new ArrayList<>();
			Map<String,Integer> cost=new HashMap<>();
			int end=Math.min(n,p.cursor+config.blocksPerTick);
			for (int i=p.cursor;i<end;i++) {
				var c=cells.get(i);
				access(w,player,p,c.pos());
				var old=w.getBlockState(c.pos());
				if (reusable(w,p,c,old)) continue;
				if (p.pending.contains(c.pos().asLong()) || !Site.replaceable(c,old)) throw new IllegalStateException("现场变化，手动复核 "+c.pos().toShortString());
				if (!c.state().isAir()) {
					batch.add(c);
					if (!free) Site.cost(cost,c.state());
				}
			}
			// Prepare on disk before touching the world. Commit only the successful prefix.
			if (batch.isEmpty()) {
				p.cursor=end;
				p.pending.clear();
				return;
			}
			if (!free) p.ledger.require(cost);
			for (var c:batch) p.prepared.add(c.pos().asLong());
			store.progress(p);
			try {
				for (var c:batch) {
					if (c.state().getBlock() instanceof AbstractRailBlock) {
						var high=TrackSafety.uphill(c.state());
						if (!c.state().canPlaceAt(w,c.pos()) || high!=null && !Block.hasTopRim(w,c.pos().offset(high)))
							throw new IllegalStateException("铁轨缺少支撑，请先复核轨基 "+c.pos().toShortString());
					}
					if (!Site.replaceable(c,w.getBlockState(c.pos())) ||
							!w.setBlockState(c.pos(),c.state(),Block.NOTIFY_LISTENERS|Block.FORCE_STATE|Block.SKIP_DROPS))
						throw new IllegalStateException("放置失败，复核坐标 "+c.pos().toShortString());
					charge(p,c);
					p.prepared.remove(c.pos().asLong());
				}
				p.cursor=end;
				p.pending.clear();
			} finally {
				// Interrupted writes may already have mutated the current cell.
				if (!p.prepared.isEmpty()) reconcile(p,w,config.blocksPerTick);
				store.progress(p);
			}
			return;
		}
		if (p.wake<n) {
			for (int left=config.blocksPerTick;left>0 && p.wake<n;left--,p.wake++) {
				Cell c=cells.get(p.wake);
				access(w,player,p,c.pos());
				if (!intact(w,p,c,w.getBlockState(c.pos()))) throw new IllegalStateException("结构已改变 "+c.pos().toShortString()+
					" · "+c.state()+" → "+w.getBlockState(c.pos()));
				// Do not pulse a reused live machine during commissioning.
				if (p.operating!=null && (Material.machine(c.state()) || c.state().isOf(Blocks.REDSTONE_BLOCK))
						&& p.keep.contains(c.pos().asLong())) {
					var prior=p.operating.index().get(c.pos().asLong());
					if (prior!=null && prior.state()==c.state()) continue;
				}
				if (Material.machine(c.state()) || c.state().isOf(Blocks.REDSTONE_BLOCK)) w.updateNeighbors(c.pos(),c.state().getBlock());
				// FORCE_STATE preserves rail shapes while supports and switches are incomplete.
				// Re-evaluate traction after the last component is in place. Do not pulse a machine.
				if (c.state().isOf(Blocks.POWERED_RAIL) && !p.plan.controlledRails().contains(c.pos().asLong()))
					w.updateNeighbor(c.pos(),w.getBlockState(c.pos().down()).getBlock(),c.pos().down());
			}
			if (p.wake==n) {
				p.stage=Stage.BUILT;
				p.note="结构建成，等待红石稳定";
				p.delay=40;
				store.save();
			}
			return;
		}
		if (p.delay-->0) return;
		for (int budget=config.blocksPerTick;p.inspection<p.plan.filters().size();p.inspection++) {
			if (budget--<=0) return;
			Filter f=p.plan.filters().get(p.inspection);
			access(w,player,p,f.pos());
			if (!(w.getBlockEntity(f.pos()) instanceof HopperBlockEntity hopper)) throw new IllegalStateException("缺少识别漏斗 "+f.pos().toShortString());
			if (p.filled.containsKey(f.pos().asLong())) {
				if (!settled(hopper,f.label())) throw new IllegalStateException("识别漏斗尚未稳定或装填异常，保留现场 "+f.pos().toShortString()+
					" · 第一槽 "+hopper.getStack(0).getCount());
				continue;
			}
			if (!hopper.isEmpty()) throw new IllegalStateException("漏斗内有物品，未覆盖 "+f.pos().toShortString());
			if (!free) p.ledger.require(Site.KIT);
			p.filling=f;
			store.save();
			kit(hopper,f.label());
			w.updateComparators(f.pos(),Blocks.HOPPER);
			confirmKit(p,f);
			p.filling=null;
			store.save();
			p.delay=60;
			return;
		}
		p.stage=Stage.LOADED;
		p.note="装填完成。调试站内设备，试车确认各方向通行和回牌后验收";
		p.ledger.settle(store.data.refunds);
		p.need=p.ledger.consumed();
		store.save();
	}
}
