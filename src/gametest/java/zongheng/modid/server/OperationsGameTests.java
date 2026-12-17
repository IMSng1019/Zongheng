package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.enums.RailShape;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.CartJourney;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.*;

import static zongheng.modid.server.JunctionGameTests.assemble;
import static zongheng.modid.server.JunctionGameTests.trial;

/** Real machines, persisted material checkpoints and two generations of the same project. */
public final class OperationsGameTests implements FabricGameTest {
	private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS;

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=1650,batchId="zongheng_cutover")
	public void operatingControl(TestContext test) {
		var w=test.getWorld();
		// The other junction suites occupy 106..238 even in an earlier batch.
		var at=test.getAbsolutePos(new BlockPos(4,0,4)).withY(40);
		var store=ProjectGameTests.storage();
		var chunks=new HashSet<ChunkPos>();
		for(int x=-2;x<=2;x++) for(int z=-2;z<=2;z++) {
			var c=new ChunkPos((at.getX()>>4)+x,(at.getZ()>>4)+z);
			if(w.setChunkForced(c.x,c.z,true)) chunks.add(c);
		}
		var current=new Store[]{store};
		test.runAtEveryTick(()->JunctionControl.tick(w.getServer(),current[0]));
		var all=List.of(new ArrayList<String>(),new ArrayList<String>());
		for(int i=0;i<2;i++) {
			var center=at.up((1-i)*32);
			var plan=assemble(test,center,BlockRotation.NONE);
			var original=new Project();
			original.version=1;
			original.stage=Stage.OPEN;
			original.dimension=w.getRegistryKey().getValue().toString();
			original.plan=plan;
			original.cursor=plan.cells().size();
			var changed=new Project();
			changed.id=original.id;
			changed.version=2;
			changed.dimension=original.dimension;
			changed.stage=Stage.BUILT;
			changed.operating=original;
			changed.draft=ProjectGameTests.straight(center.east(45),"default",5);
			changed.plan=RoutePlanner.plan(changed.draft,Templates.defaults(),(x,z)->center.getY()-2,5000);
			test.assertTrue(changed.plan.filters().isEmpty(),"Bypass contains junctions");
			store.data.projects.put(changed.id,changed);
			int delay=40;
			for(var f:plan.filters()) {
				original.filled.put(f.pos().asLong(),f.label());
				test.runAtTick(delay,()->{
					var hopper=(HopperBlockEntity)w.getBlockEntity(f.pos());
					Construction.kit(hopper,f.label());
					w.updateComparators(f.pos(),Blocks.HOPPER);
				});
				delay+=61;
			}
			var stage=i==0?Stage.BUILT:Stage.LOADED;
			test.runAtTick(855,()->{
				for(var f:plan.filters()) test.assertTrue(Construction.settled((HopperBlockEntity)w.getBlockEntity(f.pos()),f.label()),"not settled "+f);
				changed.stage=stage;
				var next=new Project();
				next.id=original.id;
				next.draft=original.draft=new Draft("replay","default",0,List.of(new Point(center.north(20),false,true,""),new Point(center,false,true,"南湖"),new Point(center.south(20),false,true,"")),Map.of(),Map.of());
				next.plan=plan;
				next.operating=original;
				next.dimension=original.dimension;
				next.filled.putAll(original.filled);
				next.version=2;
				for(var c:plan.cells()) next.surveyed.add(new ChunkPos(c.pos()).toLong());
				var actor=SurvivalGameTests.player(w,"Tester",true,center);
				var site=new Site(actor,next,new Config(),List.of());
				site.begin();
				test.assertTrue(site.check(50000) && next.unknown.isEmpty(),"not checked");
				for (var c:plan.cells()) if(next.blocked.contains(c.pos().asLong()))
					Zongheng.LOGGER.warn("复用异常 {} {} → {}",c.pos().subtract(center),c.state(),w.getBlockState(c.pos()));
				test.assertTrue(next.blocked.isEmpty() && next.need.isEmpty(),"运行中的同一台机器不可重复计料或误判清障 "+next.problems.stream().limit(4).toList());
				var rail=next.index().get(center.north(2).west().asLong());
				test.assertTrue(Construction.stable(plan,rail,rail.state().with(Properties.RAIL_SHAPE,RailShape.EAST_WEST))
					&& !Construction.stable(plan,rail,rail.state().with(Properties.RAIL_SHAPE,RailShape.SOUTH_EAST)),
					"仅认可道岔实际可能的方向");
				var cfg=new Config();
				cfg.blocksPerTick=256;
				next.owner=actor.getUuid();
				var construction=new Construction(cfg,store);
				while(next.cursor<plan.cells().size()) {
					int cursor=next.cursor;
					construction.tick(next,actor);
					test.assertTrue(next.cursor>cursor,"复用机器时未推进");
				}
				test.assertTrue(next.ledger.consumed().isEmpty(),"复用扣料");
			});
			trial(test,center,Direction.NORTH,"南湖左转",all.get(i),870,105);
			trial(test,center,Direction.NORTH,"南湖右转",all.get(i),1000,105);
			trial(test,center,Direction.NORTH,"",all.get(i),1130,105);
			if (i==0) continue;
			// Stop the head at the gate, then reconstruct both the saved cart
			// and dispatch table during a handover to an identical machine.
			var waiting=trial(test,center,Direction.EAST,"南湖右转",all.get(1),1250,275);
			var entry=center.north(7).west();
			var blocker=new ChestMinecartEntity(w,entry.getX()+.5,entry.getY()+.125,entry.getZ()+.5);
			blocker.setVelocity(0,0,.35);
			test.runAtTick(1250,()->test.assertTrue(w.spawnEntity(blocker),"堵塞车未生成"));
			for(int tick=1255;tick<1400;tick++) test.runAtTick(tick,()->blocker.setVelocity(0,0,0));
			test.runAtTick(1340,()->{
				test.assertTrue(JunctionControl.jams(changed).contains(center),"未发现旧线拥堵");
				changed.plan=plan;
			});
			test.runAtTick(1350,()->{
				changed.stage=Stage.OPEN;
				changed.operating=null;
			});
			test.runAtTick(1360,()->{
				test.assertTrue(JunctionControl.jams(changed).contains(center) &&
					JunctionControl.status(changed).contains("候车 1"),"交接期间遗失堵塞 "+JunctionControl.status(changed));
				test.assertTrue(waiting.getBlockPos().equals(center.east(6).north()),"候车位置不对");
				for(var cart:List.of(waiting,blocker)) {
					var tag=cart.writeNbt(new NbtCompound());
					test.assertTrue(tag.contains("zongheng:trip"),"候车状态未随车保存");
					((CartJourney)cart).zongheng$setTrip(null);
					cart.readNbt(tag);
					test.assertTrue(((CartJourney)cart).zongheng$getTrip()!=null,"载入矿车后遗失候车记录");
				}
				current[0]=ProjectGameTests.storage();
				current[0].data.projects.put(changed.id,changed);
			});
			test.runAtTick(1398,()->test.assertTrue(waiting.getBlockPos().equals(center.east(6).north()),"重载后抢行"));
			test.runAtTick(1400,blocker::discard);
			test.runAtTick(1530,()->test.assertTrue(JunctionControl.jams(changed).isEmpty(),"消堵后状态未恢复"));
		}
		test.runAtTick(1540,()->{
			for(var chunk:chunks) w.setChunkForced(chunk.x,chunk.z,false);
			Zongheng.LOGGER.info("CUTOVER built failures={} loaded failures={}",all.get(0).size(),all.get(1).size());
			test.assertTrue(all.get(0).isEmpty(),"setup failed "+all.get(0));
			test.assertTrue(all.get(1).isEmpty(),"old road in LOADED "+all.get(1));
			test.complete();
		});
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void doubleRestart(TestContext test) {
		var w=test.getWorld();
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.dimension=w.getRegistryKey().getValue().toString();
		p.stage=Stage.BUILDING;
		p.version=1;
		p.draft=ProjectGameTests.straight(new BlockPos(20,180,20),"default",5);
		p.plan=RoutePlanner.plan(p.draft,Templates.defaults(),(x,z)->178,5000);
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		store.save();
		for(int i=1;i<=2;i++) {
			try(var service=new Works(w.getServer(),new Config(),new Store(store.dir),id->null)) {
				service.tick();
				var loaded=service.store.data.projects.get(p.id);
				Zongheng.LOGGER.info("RESTART {} stage={} recover={} note={}",i,loaded.stage,loaded.recover,loaded.note);
				test.assertTrue(loaded.recover,"auto recovery lost after restart "+i);
			}
		}
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void ordinaryRail(TestContext test) {
		var w=test.getWorld();
		var pos=test.getAbsolutePos(new BlockPos(1,1,1)).withY(232);
		var expected=Blocks.RAIL.getDefaultState().with(Properties.RAIL_SHAPE,RailShape.NORTH_SOUTH);
		var actual=expected.rotate(BlockRotation.CLOCKWISE_90);
		w.setBlockState(pos.down(),Blocks.STONE.getDefaultState(),FLAGS);
		w.setBlockState(pos,actual,FLAGS);
		var faults=new ArrayList<Integer>();
		for(var source:List.of("引道","路口引道")) {
			var p=new Project();
			p.plan=new Plan(List.of(new Cell(pos,expected,source,false,false)),List.of(),List.of(),List.of(),List.of());
			test.assertTrue(p.audit.inspect(w,p,20),"insufficient budget");
			faults.add(p.faults.size());
			Zongheng.LOGGER.info("TRACK {} expected={} actual={} faults={}",source,expected,w.getBlockState(pos),p.faults.size());
		}
		test.assertTrue(faults.equals(List.of(1,1)),"same error with different names "+faults);
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=2200,batchId="zongheng_renaming")
	public void restoreName(TestContext test) {
		var w=test.getWorld();
		var center=test.getAbsolutePos(new BlockPos(4,0,4)).withY(92);
		var store=ProjectGameTests.storage();
		var chunks=new HashSet<ChunkPos>();
		for(int x=-2;x<=2;x++) for(int z=-2;z<=2;z++) {
			var c=new ChunkPos((center.getX()>>4)+x,(center.getZ()>>4)+z);
			if(w.setChunkForced(c.x,c.z,true)) chunks.add(c);
		}
		for(int z=-30;z<31;z++) if(Math.abs(z)>12) for(int x=-6;x<=6;x++)
			w.setBlockState(center.add(x,-2,z),Blocks.STONE.getDefaultState(),FLAGS);
		var actor=SurvivalGameTests.player(w,"Author",true,center);
		var plan=assemble(test,center,BlockRotation.NONE);
		var p=new Project();
		p.stage=Stage.OPEN;
		p.owner=actor.getUuid();
		p.ownerName="Author";
		p.version=1;
		p.dimension=w.getRegistryKey().getValue().toString();
		p.plan=plan;
		p.cursor=plan.cells().size();
		p.draft=rename(center,"南湖");
		p.submitted=true;
		for(var c:plan.cells()) p.surveyed.add(new ChunkPos(c.pos()).toLong());
		int delay=40;
		for(var f:plan.filters()) {
			p.filled.put(f.pos().asLong(),f.label());
			test.runAtTick(delay,()->{
				var hopper=(HopperBlockEntity)w.getBlockEntity(f.pos());
				Construction.kit(hopper,f.label());
				w.updateComparators(f.pos(),Blocks.HOPPER);
			});
			delay+=61;
		}
		var service=new Works(w.getServer(),new Config(),store,id->actor);
		test.runAtTick(860,()->{
			for(var f:plan.filters()) test.assertTrue(Construction.settled((HopperBlockEntity)w.getBlockEntity(f.pos()),f.label()),"not settled "+f);
			store.data.projects.put(p.id,p);
			store.write(p.file(),plan);
			store.save();
			service.receive(actor,new Request(Action.SAVE,p.id,1,rename(center,"西湖"),"",Map.of(),List.of()));
		});
		boolean[] sentStartAndVerify=new boolean[2];
		test.runAtEveryTick(()->{
			service.tick();
			var q=store.data.projects.get(p.id);
			if(q==null || q.busy || q.version==1) return;
			if(q.stage==Stage.BUILDING || q.stage==Stage.BUILT) return;
			int ok=0;
			for(var f:q.plan.filters()) if(f.label().equals(p.filled.get(f.pos().asLong())) && Construction.settled((HopperBlockEntity)w.getBlockEntity(f.pos()),f.label())) ok++;
			var live=q.plan.cells().stream().filter(c->q.blocked.contains(c.pos().asLong()) && p.index().containsKey(c.pos().asLong()) && p.index().get(c.pos().asLong()).state()==c.state() && Construction.intact(w,p,c,w.getBlockState(c.pos()))).toList();
			Zongheng.LOGGER.info("RENAME v{} stage={} oldRecords={} filters={} sameSettled={} filled={} tags={} blocked={} oldLiveBlocked={} issues={}",q.version,q.stage,p.filled.size(),q.plan.filters().size(),ok,q.filled.size(),q.need.getOrDefault("minecraft:name_tag",0),q.blocked.size(),live.size(),q.plan.issues().stream().limit(2).toList());
			if(q.version==2) {
				service.receive(actor,new Request(Action.SUBMIT,p.id,2,rename(center,"南湖"),"",Map.of(),List.of()));
				return;
			}
			test.assertTrue(ok==12 && q.filled.size()==12,"恢复原名后未复用已装填的 12 斗");
			test.assertTrue(q.blocked.isEmpty(),"完好旧机组被列为障碍 "+q.problems.stream().limit(3).toList());
			test.assertTrue(q.need.getOrDefault("minecraft:name_tag",0)==0,"重复要求命名牌");
			if(q.stage==Stage.READY && !sentStartAndVerify[0]) {
				int slot=0;
				for(var entry:q.need.entrySet()) {
					int missing=q.ledger.missing(entry.getKey(),entry.getValue());
					if(missing<=0) continue;
					var item=Registries.ITEM.get(new Identifier(entry.getKey()));
					actor.getInventory().setStack(slot++,new ItemStack(item,Math.min(missing,item.getMaxCount())));
				}
				sentStartAndVerify[0]=slot==0;
				service.receive(actor,new Request(slot==0?Action.START:Action.GIVE,p.id,3,null,"",Map.of(),List.of()));
				return;
			}
			if(q.stage==Stage.LOADED && !sentStartAndVerify[1]) {
				test.assertTrue(q.operating==p,"验收前切换了运营版");
				sentStartAndVerify[1]=true;
				service.receive(actor,new Request(Action.VERIFY,p.id,3,null,"",Map.of(),List.of()));
				return;
			}
			test.assertTrue(q.stage==Stage.OPEN && q.operating==null,"未能完成改线验收 "+q.stage+" "+q.note+" "+q.problems.stream().limit(3).toList());
			service.close();
			for(var c:chunks) w.setChunkForced(c.x,c.z,false);
			var read=new Store(store.dir).data.projects.get(p.id);
			test.assertTrue(read.version==3 && read.stage==Stage.OPEN && read.filled.equals(p.filled)
				&& read.ledger.consumed().getOrDefault("minecraft:name_tag",0)==0,"交接重载后装填记录或账目错误");
			test.complete();
		});
	}
	private static Draft rename(BlockPos at,String name) {
		return new Draft("试车","default",0,List.of(new Point(at.north(20),false,true,""),new Point(at,false,true,name),new Point(at.south(20),false,true,"")),Map.of(),Map.of());
	}


	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void interruptedFilter(TestContext test) {
		var w=test.getWorld();
		var pos=test.getAbsolutePos(new BlockPos(2,1,2)).withY(200);
		w.setBlockState(pos,Blocks.HOPPER.getDefaultState(),FLAGS);
		var hopper=(HopperBlockEntity)w.getBlockEntity(pos);
		var filter=new Filter(pos,"南湖左转");
		for(int amount:new int[]{0,1,2,3}) {
			hopper.clear();
			if (amount!=0) {
				Construction.kit(hopper,filter.label());
				hopper.getStack(0).setCount(amount);
			}
			var store=ProjectGameTests.storage();
			var p=new Project();
			p.version=1;
			p.owner=UUID.randomUUID();
			p.stage=Stage.BUILT;
			p.filling=filter;
			p.plan=new Plan(List.of(new Cell(pos,w.getBlockState(pos),"装填",false,false)),
				List.of(),List.of(filter),List.of(),List.of());
			p.ledger.give(p.owner,"minecraft:name_tag",23);
			store.data.projects.put(p.id,p);
			store.write(p.file(),p.plan);
			store.save();
			for(int attempt=0;attempt<2;attempt++) {
				var read=new Store(store.dir);
				var q=read.data.projects.get(p.id);
				boolean done=new Construction(new Config(),read).reconcile(q,w,1);
				boolean paid=amount==1 || amount==2;
				test.assertTrue(done==(amount!=3) && (q.filling==null)==done,"异常槽位应等待现场核对");
				test.assertTrue(q.filled.containsKey(pos.asLong())==paid,"错误标记装填完成");
				test.assertTrue(q.ledger.consumed().getOrDefault("minecraft:name_tag",0)==(paid?23:0),"装填扣料次数异常");
				test.assertTrue(hopper.getStack(0).getCount()==amount,"复核改变了现场物品");
			}
		}
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void changedSite(TestContext test) {
		var w=test.getWorld();
		var pos=test.getAbsolutePos(new BlockPos(2,1,2)).withY(222);
		var owner=SurvivalGameTests.player(w,"Builder",true,pos);
		var p=new Project();
		p.draft=new Draft("探测","default",5,List.of(new Point(pos,false,true,""),
			new Point(pos.south(96),false,true,"")),Map.of(),Map.of());
		p.dimension=w.getRegistryKey().getValue().toString();
		p.plan=new Plan(List.of(new Cell(pos,Blocks.STONE.getDefaultState(),"桥",false,false)),List.of(),List.of(),List.of(),List.of());
		var cfg=new Config();
		var probe=new Site(owner,p,cfg,List.of());
		probe.auto=true;
		probe.route();
		test.assertTrue(probe.columns.contains(pos.south(48).east(16)) && probe.columns.size()<=260000,"缺少绕障采样或超出上限");
		for(int i=0;i<4;i++) {
			w.setBlockState(pos,(i<2?Blocks.DIRT:Blocks.AIR).getDefaultState(),FLAGS);
			var site=new Site(owner,p,cfg,List.of());
			site.begin();
			test.assertTrue(site.check(5) && site.changed()==(i%2==0),"现场变化误判 "+i);
		}
		test.complete();
	}
}
