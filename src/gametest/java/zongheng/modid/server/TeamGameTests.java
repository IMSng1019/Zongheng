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
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=200,batchId="team")
	public void removalReviewIsLocalProtectedAndReadOnly(TestContext t) {
		var w=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(212);
		var owner=SurvivalGameTests.player(w,"Recovery",true,at);
		var guest=SurvivalGameTests.player(w,"Visitor",true,at);
		owner.refreshPositionAndAngles(at.getX(),at.getY(),at.getZ(),0,0);
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.owner=owner.getUuid();
		p.ownerName="Recovery";
		p.dimension=w.getRegistryKey().getValue().toString();
		p.draft=ProjectGameTests.straight(at,"default",5);
		p.stage=Stage.RETIRED;
		p.version=8;
		var cells=new ArrayList<Cell>();
		for (int i=0;i<5;i++) {
			var pos=at.south(i);
			var block=i==1?Blocks.CHEST:Blocks.BLUE_ICE;
			cells.add(new Cell(pos,block.getDefaultState(),"原工程",false,false));
			w.setBlockState(pos,i==2?Blocks.STONE.getDefaultState():i==3?Blocks.AIR.getDefaultState():block.getDefaultState());
		}
		p.plan=new Plan(cells,List.of(),List.of(),List.of(),List.of());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		var cfg=new Config();
		var hold=at.south(4);
		cfg.protectedAreas=List.of(new Config.Box(p.dimension,hold.getX(),hold.getY(),hold.getZ(),hold.getX(),hold.getY(),hold.getZ()));
		var index=Decommission.index(p.id,p.version,p.plan,null);
		var page=index.inspect(owner,p,cfg,List.of(),0);
		t.assertTrue(page.entries().stream().filter(Removal::matching).map(row->row.old().pos()).toList().equals(List.of(at)),
			"容器、改造方块、空格或保护区进入红框 "+page);
		t.assertTrue(page.entries().stream().filter(Removal::absent).count()==1,"空格数不符");
		var works=new Works(w.getServer(),cfg,store);
		var request=new Request(Action.SALVAGE,p.id,p.version,null,"0",Map.of(),List.of());
		works.receive(guest,request);
		t.assertTrue(!p.busy,"非发起人可以检查退役项目");
		works.receive(owner,request);
		t.assertTrue(p.busy,"发起人未进入检查队列");
		t.runAtEveryTick(()->{
			works.tick();
			if (p.busy) return;
			works.close();
			t.assertTrue(w.getBlockState(at).isOf(Blocks.BLUE_ICE) && w.getBlockState(at.south()).isOf(Blocks.CHEST)
				&& w.getBlockState(at.south(2)).isOf(Blocks.STONE) && p.ledger.stock().isEmpty(),"复核不应修改世界或账本");
			t.complete();
		});
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=450,batchId="team")
	public void designLockAndVersionedHandoff(TestContext t) {
		var w=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(215);
		var owner=SurvivalGameTests.player(w,"DesignOwner",true,at);
		var guest=SurvivalGameTests.player(w,"Designer",false,at);
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.owner=owner.getUuid();
		p.ownerName="DesignOwner";
		p.dimension=w.getRegistryKey().getValue().toString();
		p.draft=ProjectGameTests.straight(at,"default",5);
		p.version=1;
		p.plan=new Plan(List.of(),List.of(),List.of(),List.of(),List.of());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		p.design.grant(p,p.owner,guest.getUuid(),"Designer");
		var works=new Works(w.getServer(),new Config(),store,id->id.equals(p.owner)?owner:guest);
		var proposal=ProjectGameTests.straight(at.east(2),"default",5);
		class Steps {
			int step;
			String token;
			void send(boolean mine,Action action,String command,Draft draft) {
				works.receive(mine?owner:guest,new Request(action,p.id,1,draft,command,Map.of(),List.of()));
			}
			void run() {
				works.tick();
				var current=store.data.projects.get(p.id);
				if (current.busy) return;
				switch(step++) {
					case 0 -> send(false,Action.DESIGN,"take",null);
					case 1 -> {
						token=p.design.snapshot(p,guest.getUuid()).lease();
						t.assertTrue(!token.isBlank(),"设计者未取得锁");
						send(true,Action.SAVE,"",proposal);
						t.assertTrue(!p.busy,"发起人覆盖了他人持锁的版本");
					}
					case 2 -> {
						send(false,Action.SUBMIT,token,proposal);
						t.assertTrue(!p.busy,"设计者越权送审");
					}
					case 3 -> send(false,Action.DESIGN,"branch "+token+" 东线",proposal);
					case 4 -> {
						var designs=current.view(p.owner).team().design().schemes();
						t.assertTrue(current==p && current.version==1 && !p.draft.equals(proposal),"分支覆盖了主稿");
						t.assertTrue(designs.size()==1 && designs.get(0).draft().equals(proposal),"方案未保存");
						send(false,Action.SAVE,token,proposal);
					}
					case 5 -> {
						t.assertTrue(current.version==2 && current.owner.equals(p.owner) && current.stage==Stage.DRAFT
							&& current.draft.equals(proposal),"协作保存未保留主稿归属");
						t.assertTrue(current.canSee(guest.getUuid(),false) && current.design.snapshot(current,p.owner).holder().isEmpty(),
							"保存后未释放锁或丢失邀请");
						send(true,Action.SAVE,"",p.draft);
						t.assertTrue(!current.busy,"版本冲突未拦截");
						works.close();
						var reloaded=new Store(store.dir).data.projects.get(p.id);
						t.assertTrue(reloaded.version==2 && reloaded.view(p.owner).team().design().schemes().size()==1,
							"重启后版本或方案丢失");
						t.complete();
					}
				}
			}
		}
		var sequence=new Steps();
		t.runAtEveryTick(sequence::run);
	}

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
