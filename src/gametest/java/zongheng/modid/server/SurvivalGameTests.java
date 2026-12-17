package zongheng.modid.server;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.item.*;
import net.minecraft.network.packet.c2s.common.SyncedClientOptions;
import net.minecraft.server.network.*;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import zongheng.modid.Model.*;
import zongheng.modid.Receipt;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.*;

public class SurvivalGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void refuseFloatingOrUnpoweredTrack(TestContext test) {
		var w=test.getWorld();
		var at=test.getAbsolutePos(new BlockPos(1,1,1)).withY(220);
		var actor=player(w,"TrackCheck",true,at);
		var p=new Project();
		p.draft=new Draft("供电复核","default",0,List.of(new Point(at,false,true,""),
			new Point(at.south(7),false,true,"")),Map.of(),Map.of());
		p.dimension=w.getRegistryKey().getValue().toString();
		p.owner=actor.getUuid();
		p.stage=Stage.LOADED;
		p.version=1;
		var rail=Blocks.POWERED_RAIL.getDefaultState().with(net.minecraft.state.property.Properties.POWERED,true);
		p.plan=new Plan(List.of(new Cell(at,rail,"直道",false,false)),List.of(),List.of(),List.of(),List.of());
		p.surveyed.add(new ChunkPos(at).toLong());
		p.cursor=1;
		for (var base:List.of(Blocks.STONE_SLAB,Blocks.STONE,Blocks.REDSTONE_BLOCK)) {
			w.setBlockState(at.down(),base.getDefaultState(),2);
			w.setBlockState(at,rail,2|net.minecraft.block.Block.FORCE_STATE);
			var site=new Site(actor,p,new Config(),List.of());
			site.begin();
			test.assertTrue(site.check(16),"测试区块未加载");
			if (base==Blocks.REDSTONE_BLOCK) test.assertTrue(!site.unsafe && p.blocked.isEmpty(),"正常轨道错误拒绝");
			else {
				String reason=base==Blocks.STONE_SLAB?"支撑":"未通电";
				test.assertTrue(site.unsafe && p.blocked.contains(at.asLong()) && p.problems.stream().anyMatch(i->i.reason().contains(reason)),
					"未正确阻止 "+reason+" "+p.problems);
			}
		}
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void interruptedBatchAndClaims(TestContext test) throws Exception {
		var world=test.getWorld();
		var a=test.getAbsolutePos(new BlockPos(1,1,1)).withY(206);
		var actor=player(world,"Partner",false,a);
		var config=new Config();
		var store=new Store(Path.of("batch-checks",UUID.randomUUID().toString()));
		var p=new Project();
		p.owner=actor.getUuid();
		p.stage=Stage.BUILDING;
		p.dimension=world.getRegistryKey().getValue().toString();
		p.version=1;
		p.plan=new Plan(List.of(new Cell(a,Blocks.STONE.getDefaultState(),"基础",false,false),
			new Cell(a.south(),Blocks.STONE.getDefaultState(),"基础",false,false)),List.of(),List.of(),List.of(),List.of());
		try (var rule=Claims.register(zongheng.modid.Zongheng.id("test_claim"),(w,user,pos)->!pos.equals(a))) {
			test.assertTrue(!Site.permit(config,world,actor,p.dimension,a),"未遵守领地规则");
		}
		test.assertTrue(Site.permit(config,world,actor,p.dimension,a),"撤销领地规则后未恢复权限");
		p.ledger.give(p.owner,"minecraft:stone",2);
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		store.save();
		for (var c:p.plan.cells()) p.prepared.add(c.pos().asLong());
		store.progress(p);
		world.setBlockState(a,Blocks.STONE.getDefaultState(),2);
		var recovered=new Store(store.dir);
		var q=recovered.data.projects.get(p.id);
		var construction=new Construction(config,recovered);
		test.assertTrue(construction.reconcile(q,world,2) && construction.reconcile(q,world,2),"复核未结束");
		q.ledger.settle(recovered.data.refunds);
		test.assertTrue(q.ledger.consumed().get("minecraft:stone")==1 &&
			recovered.data.refunds.get(q.owner).get("minecraft:stone")==1,"应只扣已落地的一格");
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void privacyConflictsAndPendingRefund(TestContext test) throws Exception {
		var world=test.getWorld();
		var pos=test.getAbsolutePos(new BlockPos(2,2,2));
		var author=player(world,"Owner",false,pos);
		var guest=player(world,"Guest",false,pos);
		var op=player(world,"Officer",true,pos);
		Store store=new Store(Path.of("claims",UUID.randomUUID().toString()));
		Config config=new Config();
		LibraryService library=new LibraryService(store,config);
		Map<String,byte[]> files;
		try (var input=getClass().getResourceAsStream("/data/zongheng/templates/直线.litematic")) {
			files=Map.of("直线.litematic",input.readAllBytes());
		}
		var upload=new Request(Action.UPLOAD,"",0,null,"测试铁路",files,List.of());
		library.validate(upload);
		for (int i=0;i<2;i++) library.upload(author,upload,Templates.read(files,List.of()));
		var id=store.data.presets.keySet().iterator().next();
		test.assertTrue(library.visible(author.getUuid(),false).get(2).version()==2,"同名上传版本没有增加");
		test.assertTrue(library.visible(guest.getUuid(),false).size()==1,"私有预设泄漏");
		library.publish(new Request(Action.PUBLISH,id,0,null,"",null,null),author.getUuid(),false);
		var allow=new Request(Action.ALLOW,id,0,null,"",null,null);
		try {
			library.publish(allow,guest.getUuid(),false);
			throw new AssertionError("非 OP 允许发布");
		} catch (IllegalArgumentException expected) {
			test.assertTrue(!store.data.presets.get(id).published,"越权发布");
		}
		library.publish(allow,op.getUuid(),true);
		test.assertTrue(library.visible(guest.getUuid(),false).size()==2,"未按版本独立发布");

		Project one=new Project(),two=new Project();
		one.stage=Stage.READY;
		two.dimension=one.dimension=world.getRegistryKey().getValue().toString();
		two.plan=one.plan=new Plan(List.of(new Cell(pos,Blocks.STONE.getDefaultState(),"底座",false,false)),List.of(),List.of(),List.of(),List.of());
		Site site=new Site(guest,two,config,List.of(one,two));
		site.begin();
		test.assertTrue(site.check(10) && site.conflict && two.blocked.contains(pos.asLong()),"未阻止竞争占地");
		UUID user=guest.getUuid();
		store.data.refunds.put(user,new HashMap<>(Map.of("minecraft:stone",19)));
		var transfer=new Store.Transfer("paid","",0,Map.of("minecraft:stone",13));
		store.data.transfers.put(user,transfer);
		store.save();
		((Receipt)guest).zongheng$setReceipt("paid");
		Store reloaded=new Store(store.dir);
		var ops=new InventoryOps(guest,reloaded);
		ops.recover();
		ops.recover();
		test.assertTrue(ops.claim()==6 && ops.claim()==0,"回执重放产生重复退款");
		test.complete();
	}

	static ServerPlayerEntity player(ServerWorld world,String name,boolean op,BlockPos pos) {
		var p=new ServerPlayerEntity(world.getServer(),world,new GameProfile(UUID.randomUUID(),name),SyncedClientOptions.createDefault()) {
			@Override protected int getPermissionLevel() { return op?2:0; }
		};
		p.setChunkFilter(ChunkFilter.cylindrical(new ChunkPos(pos),10));
		return p;
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=450)
	public void approvalAndRefund(TestContext test) {
		var world=test.getWorld();
		var start=test.getAbsolutePos(new BlockPos(2,1,1)).withY(210);
		var owner=player(world,"Builder",false,start);
		var op=player(world,"Reviewer",true,start);
		var guest=player(world,"Partner",false,start);
		var store=new Store(Path.of("survival-checks",UUID.randomUUID().toString()));
		var service=new Works(world.getServer(),new Config(),store);
		for (int z=0;z<16;z++) world.setBlockState(start.south(z).down(2),Blocks.STONE.getDefaultState());

		class Scenario {
			int step;
			Project project;
			Draft draft(int length) {
				return new Draft("港区","default",5,List.of(new Point(start,false,true,""),
					new Point(start.south(length),false,true,"")),Map.of(),Map.of());
			}
			void send(ServerPlayerEntity player,Action action,Draft draft) {
				service.receive(player,new Request(action,project==null?"":project.id,project==null?0:project.version,draft,"",Map.of(),List.of()));
			}

			void run() {
				service.tick();
				if (!store.data.projects.isEmpty()) project=store.data.projects.values().iterator().next();
				if (project!=null && project.busy) return;
				switch (step) {
					case 0 -> send(owner,Action.SUBMIT,draft(8));
					case 1 -> {
						if (project==null) return;
						test.assertTrue(project.stage==Stage.REVIEW,"未进入审核");
						send(guest,Action.APPROVE,null);
					}
					case 2 -> {
						test.assertTrue(project.stage==Stage.REVIEW,"越权批准");
						send(op,Action.AMEND,draft(13));
					}
					case 3 -> {
						test.assertTrue(project.stage==Stage.WAITING && project.version==2 && project.before.equals(draft(8)),"改线未冻结");
						owner.getInventory().setStack(0,new ItemStack(Items.BLUE_ICE,30));
						send(owner,Action.GIVE,null);
					}
					case 4 -> {
						test.assertTrue(owner.getInventory().count(Items.BLUE_ICE)==30,"未接受即扣料");
						send(owner,Action.ACCEPT,null);
					}
					case 5 -> {
						test.assertTrue(project.stage==Stage.READY,"接受失败");
						send(owner,Action.GIVE,null);
					}
					case 6 -> {
						test.assertTrue(owner.getInventory().count(Items.BLUE_ICE)==0,"首次交料未扣库存");
						project.invites.add(guest.getUuid());
						guest.getInventory().setStack(0,new ItemStack(Items.BLUE_ICE,64));
						send(guest,Action.GIVE,null);
					}
					case 7 -> {
						int total=project.need.get("minecraft:blue_ice");
						test.assertTrue(guest.getInventory().count(Items.BLUE_ICE)==94-total,"收取超过所缺");
						send(owner,Action.CANCEL,null);
					}
					case 8 -> {
						Store recovered=new Store(store.dir);
						test.assertTrue(recovered.archived(recovered.find(project.id,project.version)).stage==Stage.CANCELLED,"取消状态未恢复");
						var inventory=new InventoryOps(owner,recovered);
						test.assertTrue(inventory.claim()==30 && inventory.claim()==0,"退款不守恒");
						test.assertTrue(new InventoryOps(guest,recovered).claim()==project.need.get("minecraft:blue_ice")-30,"伙伴余料未退回");
						service.close();
						test.complete();
					}
				}
				step++;
			}
		}
		var scenario=new Scenario();
		test.runAtEveryTick(scenario::run);
	}
}
