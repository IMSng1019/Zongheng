package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.test.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import zongheng.modid.Model.*;
import java.util.*;

public class TeamGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=120,batchId="team")
	public void repairAndPermissions(TestContext t) {
		var w=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(220);
		var owner=SurvivalGameTests.player(w,"Owner",true,at);
		var guest=SurvivalGameTests.player(w,"Member",false,at);
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.draft=ProjectGameTests.straight(at,"default",5);
		p.owner=owner.getUuid();
		p.ownerName="Owner";
		p.dimension=w.getRegistryKey().getValue().toString();
		p.version=1;
		p.stage=Stage.READY;
		p.invites.add(guest.getUuid());
		p.plan=new Plan(List.of(new Cell(at,Blocks.BLUE_ICE.getDefaultState(),"冰",false,false),
			new Cell(at.east(),Blocks.BLUE_ICE.getDefaultState(),"冰",false,false)),List.of(),List.of(),List.of(at,at.south()),List.of());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		var config=new Config();
		config.blocksPerTick=2;
		var works=new Works(w.getServer(),config,store,id->owner);
		class Scenario {
			void send(net.minecraft.server.network.ServerPlayerEntity player,Action action,String text) {
				works.receive(player,new Request(action,p.id,1,null,text,Map.of(),List.of()));
			}
			void run(int step) {
				switch(step) {
					case 0 -> send(guest,Action.TEAM,"assign 0 "+guest.getUuid());
					case 1 -> {
						t.assertTrue(p.crew.contracts.isEmpty(),"成员越权分包");
						send(owner,Action.TEAM,"assign 0 "+guest.getUuid());
					}
					case 2 -> {
						t.assertTrue(!p.crew.ready(),"未交付已确认");
						send(guest,Action.TEAM,"done 0");
					}
					case 3 -> {
						t.assertTrue(p.crew.ready(),"承包人无法提交");
						p.stage=Stage.OPEN;
						p.cursor=2;
						w.setBlockState(at,Blocks.AIR.getDefaultState());
						w.setBlockState(at.east(),Blocks.CHEST.getDefaultState());
						p.faults.add(at.asLong());
						p.faults.add(at.east().asLong());
						send(owner,Action.REPAIR,"scan");
					}
					case 4 -> {
						t.assertTrue(p.repair!=null && p.repair.cells().size()==1 && p.repair.manual().size()==1,"维修未区分容器 "+p.repair);
						guest.getInventory().setStack(0,new ItemStack(Items.BLUE_ICE,2));
						send(guest,Action.REPAIR,"give "+p.repair.token());
					}
					case 5 -> {
						t.assertTrue(guest.getInventory().count(Items.BLUE_ICE)==1,"维修重复交料");
						send(guest,Action.REPAIR,"fix "+p.repair.token());
					}
					case 6 -> {
						t.assertTrue(w.getBlockState(at).isAir(),"越权维修");
						send(owner,Action.REPAIR,"fix "+p.repair.token());
					}
					case 7 -> {
						t.assertTrue(w.getBlockState(at).isOf(Blocks.BLUE_ICE) && w.getBlockState(at.east()).isOf(Blocks.CHEST),"维修覆盖容器或未修复");
						works.close();
						var read=new Store(store.dir).data.projects.get(p.id);
						t.assertTrue(read.ledger.consumed().equals(Map.of("minecraft:blue_ice",1)) && read.crew.ready(),"重载后维修扣料不符");
						t.assertTrue(!read.view(guest.getUuid()).team().log().isEmpty(),"成员缺少日志");
						t.assertTrue(read.view(UUID.randomUUID()).team()==null,"路人读到协作记录");
						t.complete();
					}
				}
			}
		}
		var scenario=new Scenario();
		for(int i=0;i<8;i++) {
			int step=i;
			t.runAtTick(i+3,()->scenario.run(step));
		}
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=260,batchId="team")
	public void revisionRefundsAndAutoResume(TestContext t) {
		var w=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(217);
		var owner=SurvivalGameTests.player(w,"Owner",true,at);
		var guest=SurvivalGameTests.player(w,"Guest",false,at);
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.draft=ProjectGameTests.straight(at,"default",5);
		p.owner=owner.getUuid();
		p.ownerName="Owner";
		p.dimension=w.getRegistryKey().getValue().toString();
		p.version=1;
		p.stage=Stage.BUILDING;
		p.invites.add(guest.getUuid());
		p.plan=new Plan(List.of(),List.of(),List.of(),List.of(),List.of());
		p.ledger.give(guest.getUuid(),"minecraft:blue_ice",4);
		p.ledger.spend(Map.of("minecraft:blue_ice",1));
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		var works=new Works(w.getServer(),new Config(),store,id->owner);
		p.crew.contracts.put(0,guest.getUuid());
		works.tick();
		t.assertTrue(!p.recover && p.stage==Stage.PAUSED,"未交付不可持续自动重试");
		p.crew.contracts.clear();
		p.stage=Stage.OPEN;
		t.runAtTick(2,()->works.receive(owner,new Request(Action.SAVE,p.id,1,p.draft,"",Map.of(),List.of())));
		t.runAtEveryTick(()->{
			works.tick();
			var q=store.data.projects.get(p.id);
			if(q==p) return;
			works.close();
			t.assertTrue(q.operating==p && p.ledger.stock().isEmpty(),"旧版锁住维修库存");
			t.assertTrue(new Store(store.dir).data.refunds.get(guest.getUuid()).get("minecraft:blue_ice")==3,"旧版余料未退");
			t.complete();
		});
	}
}
