package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import zongheng.modid.Model.*;
import zongheng.modid.template.Templates;
import java.util.*;
import java.nio.file.Path;

public class ProjectGameTests implements FabricGameTest {
	static Store storage() {
		return new Store(Path.of("cases",UUID.randomUUID().toString()));
	}
	static Draft straight(BlockPos at,String preset,int width) {
		return new Draft("复核",preset,width,List.of(new Point(at,false,true,""),new Point(at.south(8),false,true,"")),Map.of(),Map.of());
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=300)
	public void branchSurveyAndContracts(TestContext t) {
		var world=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(201);
		var owner=SurvivalGameTests.player(world,"BranchOwner",true,at);
		var store=storage();
		var config=new Config();
		config.maxLength=24;
		var draft=new Draft("三向冰道","default",5,List.of(
			new Point(at.west(8),false,true,""),new Point(at,false,true,""),
			new Point(at.east(8),false,true,""),new Point(at,false,true,"",true),
			new Point(at.south(8),false,true,"")),Map.of(),Map.of());
		var service=new Works(world.getServer(),config,store,id->owner);
		service.receive(owner,new Request(Action.SAVE,"",0,draft,"",Map.of(),List.of()));
		t.runAtEveryTick(()->{
			service.tick();
			if (store.data.projects.isEmpty()) return;
			service.close();
			var p=new Store(store.dir).data.projects.values().iterator().next();
			t.assertTrue(p.draft.equals(draft) && p.plan.centers().size()==26 && p.plan.centers().get(17).equals(at),
				"支线接点保存或里程不符");
			var site=new Site(owner,p,config,List.of());
			site.route();
			t.assertTrue(site.probes.size()==27,"支线起点产生了额外勘察区间");
			p.stage=Stage.READY;
			try {
				p.crew.manage(p,owner,"assign 2 "+p.owner,store);
				throw new AssertionError("分包跨越主线终点和支线起点");
			} catch (IllegalArgumentException expected) {
				t.assertTrue(p.crew.contracts.isEmpty(),"分包校验失败后仍有记录");
			}
			p.crew.manage(p,owner,"assign 3 "+p.owner,store);
			t.assertTrue(p.owner.equals(p.crew.contracts.get(3)),"有效支线无法分包");
			t.complete();
		});
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=450)
	public void overlappingApplications(TestContext t) {
		var world=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(280);
		var a=SurvivalGameTests.player(world,"Alpha",true,at);
		var b=SurvivalGameTests.player(world,"Beta",true,at);
		var c=SurvivalGameTests.player(world,"Later",true,at);
		for(int z=0;z<=8;z++) world.setBlockState(at.south(z).down(2),Blocks.STONE.getDefaultState());
		var store=storage();
		var service=new Works(world.getServer(),new Config(),store);
		var draft=straight(at,"default",5);
		class Steps {
			void submit(ServerPlayerEntity actor) {
				service.receive(actor,new Request(Action.SUBMIT,"",0,draft,"",Map.of(),List.of()));
			}
			void check() {
				var rows=new ArrayList<>(store.data.projects.values());
				int common=0;
				if(rows.size()>1) for(var key:rows.get(0).index().keySet()) if(rows.get(1).index().containsKey(key)) common++;
				service.close();
				t.assertTrue(rows.size()==1 && rows.get(0).stage==Stage.READY,"expected one reservation, got "+rows.size()+" with "+common+" common cells");
				t.complete();
			}
		}
		var steps=new Steps();
		steps.submit(a);
		steps.submit(b);
		t.runAtEveryTick(service::tick);
		t.runAtTick(160,()->steps.submit(c));
		t.runAtTick(330,steps::check);
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=350)
	public void privateDraftCancelled(TestContext t) throws Exception {
		var w=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(1,1,1)).withY(270);
		var author=SurvivalGameTests.player(w,"Author",false,at);
		var op=SurvivalGameTests.player(w,"Officer",true,at);
		var store=storage();
		var cfg=new Config();
		var library=new LibraryService(store,cfg);
		Map<String,byte[]> files;
		try (var stream=getClass().getResourceAsStream("/data/zongheng/templates/直线.litematic")) {
			files=Map.of("直线.litematic",stream.readAllBytes());
		}
		var upload=new Request(Action.UPLOAD,"",0,null,"Private",files,List.of());
		library.validate(upload);
		library.upload(author,upload,Templates.read(files,List.of()));
		var preset=store.data.presets.keySet().iterator().next();
		var service=new Works(w.getServer(),cfg,store);
		service.receive(author,new Request(Action.SAVE,"",0,straight(at,preset,0),"",Map.of(),List.of()));
		t.runAtEveryTick(()->{
			service.tick();
			if(store.data.projects.isEmpty()) return;
			var p=store.data.projects.values().iterator().next();
			t.assertTrue(p.stage==Stage.DRAFT,"draft expected");
			int before=library.visible(op.getUuid(),true).size();
			service.receive(author,new Request(Action.CANCEL,p.id,p.version,null,"",Map.of(),List.of()));
			int after=library.visible(op.getUuid(),true).size();
			int size=0;
			if(after>before) size=library.get(preset,op.getUuid(),true).files().get("直线.litematic").length;
			service.close();
			t.assertTrue(p.stage==Stage.CANCELLED && before==after && !p.canSee(op.getUuid(),true),"unsubmitted private draft became readable: "+size+" bytes");
			t.complete();
		});
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void stopBeforeRecheck(TestContext t) {
		var w=t.getWorld();
		var pos=t.getAbsolutePos(new BlockPos(1,1,1)).withY(296);
		var actor=SurvivalGameTests.player(w,"Owner",true,pos);
		var store=storage();
		var config=new Config();
		var service=new Works(w.getServer(),config,store,id->actor);
		service.receive(actor,new Request(Action.SUBMIT,"",0,straight(pos,"default",5),"",Map.of(),List.of()));
		t.runAtEveryTick(()->{
			service.tick();
			if(store.data.projects.isEmpty()) return;
			var p=store.data.projects.values().iterator().next();
			var before=Map.copyOf(p.need);
			t.assertTrue(p.stage==Stage.READY && !before.isEmpty(),"invalid baseline");
			config.surveyPerTick=7;
			service.receive(actor,new Request(Action.CHECK,p.id,p.version,null,"",Map.of(),List.of()));
			t.assertTrue(p.busy,"check not started");
			service.tick();
			t.assertTrue(p.busy && p.need.equals(before),"partial survey changed live materials");
			store.save();
			t.assertTrue(new Store(store.dir).data.projects.get(p.id).need.equals(before),"partial survey leaked to another save");
			service.close();
			var recovered=new Store(store.dir).data.projects.get(p.id);
			t.assertTrue(before.equals(recovered.need),"last committed item list lost on close");
			t.complete();
		});
	}
}
