package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.Terrain;
import zongheng.modid.template.Templates;
import java.util.*;
import java.nio.file.Path;

public class ProjectGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=720,batchId="phases")
	public void twoCommissionedRevisions(TestContext t) {
		var world=t.getWorld();
		var origin=t.getAbsolutePos(new BlockPos(2,1,2)).withY(302);
		var owner=SurvivalGameTests.player(world,"Stages",true,origin);
		for (int z=-2;z<19;z++) for (int x=-5;x<=5;x++)
			world.setBlockState(origin.add(x,-2,z),Blocks.STONE.getDefaultState());
		var full=new Draft("两期冰道","default",5,List.of(0,8,16).stream()
			.map(z->new Point(origin.south(z),false,true,"")).toList(),Map.of(),Map.of());
		var store=storage();
		var works=new Works(world.getServer(),new Config(),store,id->owner);
		class Steps {
			int step;
			Project previous;
			void send(Project p,Action a,Draft d,String text) {
				works.receive(owner,new Request(a,p==null?"":p.id,p==null?0:p.version,d,text,Map.of(),List.of()));
			}
			void run() {
				works.tick();
				var p=store.data.projects.values().stream().findFirst().orElse(null);
				if (p==null || p.busy || p.stage==Stage.BUILDING || p.stage==Stage.BUILT) return;
				switch (step++) {
					case 0 -> send(p,Action.TEAM,null,"phases 2");
					case 1 -> {
						t.assertTrue(p.phases!=null,"未创建分期");
						send(p,Action.SUBMIT,p.phases.stage(0),"");
					}
					case 2,5 -> {
						t.assertTrue(p.stage==Stage.READY && p.blocked.isEmpty(),"本期未能就绪 "+p.stage+" "+p.problems);
						if (step==3) t.assertTrue(p.plan.centers().size()==9 && !p.index().containsKey(origin.south(16).asLong()),
							"第一期提前占用了远端");
						else t.assertTrue(p.operating==previous && !p.keep.isEmpty() && p.plan.centers().size()==17,
							"续期没有沿用原路或丢失原运营版");
						p.need.forEach((id,n)->p.ledger.give(p.owner,id,n));
						send(p,Action.START,null,"");
					}
					case 3,6 -> {
						t.assertTrue(p.stage==Stage.LOADED,"未完成本期建设 "+p.stage+" "+p.note);
						send(p,Action.VERIFY,null,"");
					}
					case 4 -> {
						t.assertTrue(p.stage==Stage.OPEN && p.phases!=null,"一期未通车");
						previous=p;
						send(p,Action.SUBMIT,full,"");
					}
					case 7 -> {
						works.close();
						var reloaded=new Store(store.dir).data.projects.get(p.id);
						t.assertTrue(reloaded.stage==Stage.OPEN && reloaded.version==3 && reloaded.operating==null &&
							reloaded.phases.index(reloaded.draft)==1 && reloaded.draft.equals(full),"分期交接或重载失败");
						t.complete();
					}
				}
			}
		}
		var steps=new Steps();
		steps.send(null,Action.SAVE,full,"");
		t.runAtEveryTick(steps::run);
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=120)
	public void staticPassageBeforeConstruction(TestContext t) {
		var world=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(2,1,2)).withY(284);
		var player=SurvivalGameTests.player(world,"InspectTrack",true,at);
		var p=new Project();
		p.dimension=world.getRegistryKey().getValue().toString();
		p.owner=player.getUuid();
		p.draft=straight(at,"default",5);
		var plan=RoutePlanner.plan(p.draft,Templates.defaults(),(x,z)->283,8000);
		var gap=at.south(4);
		p.plan=new Plan(plan.cells().stream().filter(c->!c.pos().equals(gap)).toList(),
			List.of(),List.of(),plan.centers(),List.of());
		for (var c:plan.cells()) p.surveyed.add(new ChunkPos(c.pos()).toLong());
		for (var stage:List.of(Stage.DRAFT,Stage.READY)) {
			p.stage=stage;
			var site=new Site(player,p,new Config(),List.of());
			if (stage==Stage.DRAFT) site.route();
			site.begin();
			t.assertTrue(site.check(20000) && site.unsafe && p.problems.stream().anyMatch(i->i.blocking() &&
				i.reason().contains("静态通行检查")),"预览或开工前没有显示缺口 "+p.problems);
		}
		t.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=120)
	public void sharedJunctionHandover(TestContext t) {
		var world=t.getWorld();
		var at=t.getAbsolutePos(new BlockPos(3,1,3)).withY(296);
		var owner=SurvivalGameTests.player(world,"JunctionOwner",true,at);
		var visitor=SurvivalGameTests.player(world,"SideBuilder",false,at);
		var store=storage();
		var main=new Project();
		var side=new Project();
		var cfg=new Config();
		main.owner=owner.getUuid();
		side.owner=visitor.getUuid();
		side.dimension=main.dimension=world.getRegistryKey().getValue().toString();
		main.draft=new Draft("干线","default",5,List.of(new Point(at.west(14),false,true,""),
			new Point(at.east(14),false,true,"")),Map.of(),Map.of());
		side.draft=new Draft("侧线","default",5,List.of(new Point(at.north(14),false,true,""),
			new Point(at,false,true,"")),Map.of(),Map.of());
		main.stage=Stage.OPEN;
		side.stage=Stage.READY;
		main.plan=RoutePlanner.plan(main.draft,Templates.defaults(),(x,z)->295,8000);
		side.plan=RoutePlanner.plan(side.draft,Templates.defaults(),new Terrain() {
			public int ground(int x,int z) { return 295; }
			public Set<Direction> connections(BlockPos pos,int width) {
				return at.equals(pos)?Set.of(Direction.WEST,Direction.EAST):Set.of();
			}
		},8000);
		var opening=side.plan.cells().stream().filter(c->c.state().isAir()).map(c->c.pos())
			.filter(pos->main.index().containsKey(pos.asLong()) && main.index().get(pos.asLong()).state().isOf(Blocks.SMOOTH_STONE))
			.findFirst().orElseThrow();
		long key=opening.asLong();
		var flags=Block.NOTIFY_LISTENERS|Block.FORCE_STATE|Block.SKIP_DROPS;
		for (var p:List.of(main,side)) {
			p.version=1;
			store.data.projects.put(p.id,p);
			store.write(p.file(),p.plan);
			for (var c:p.plan.cells()) {
				p.surveyed.add(new ChunkPos(c.pos()).toLong());
				world.setBlockState(c.pos(),c.state(),flags);
			}
			p.cursor=p.plan.cells().size();
		}
		var site=new Site(owner,side,cfg,List.of(main));
		site.begin();
		t.assertTrue(site.check(20000) && !site.unsafe && !site.conflict && side.blocked.isEmpty(),"接入不兼容 "+side.problems);
		cfg.protectedAreas=List.of(new Config.Box(side.dimension,opening.getX(),opening.getY(),opening.getZ(),
			opening.getX(),opening.getY(),opening.getZ()));
		var protectedSite=new Site(owner,side,cfg,List.of(main));
		protectedSite.route();
		t.assertTrue(protectedSite.blockedCells(side.plan).test(side.index().get(key)),"智能选线接入绕过禁建区");
		cfg.protectedAreas=List.of();
		SharedJunctions.refresh(store.data.projects.values());
		main.faults.add(key);
		Maintenance.handle(main,owner,cfg,store,"scan");
		t.assertTrue(main.repair.cells().isEmpty(),"待验收接入口被列为可补建");
		side.stage=Stage.OPEN;
		SharedJunctions.refresh(store.data.projects.values());
		t.assertTrue(main.repair==null && main.audit.inspect(world,main,20000) && main.faults.isEmpty(),"旧线误报开口损坏 "+main.faults);
		store.save();
		var loaded=new Store(store.dir);
		var old=loaded.data.projects.get(main.id);
		var replacement=loaded.data.projects.get(side.id);
		try (var works=new Works(world.getServer(),cfg,loaded)) {
			t.assertTrue(old.audit.owners.get(key)==replacement,"重启丢失路口归属");
			world.setBlockState(opening,Blocks.STONE.getDefaultState(),flags);
			t.assertTrue(Audit.check(world,old,old.index().get(key),opening)==Audit.Result.CLEARANCE,"共用接入口真实阻挡未报告");
			world.setBlockState(opening,Blocks.AIR.getDefaultState(),flags);
			works.receive(visitor,new Request(Action.RETIRE,main.id,1,null,"",Map.of(),List.of()));
			t.assertTrue(old.stage==Stage.OPEN,"接入方获得了停用原线路权限");
			works.receive(owner,new Request(Action.RETIRE,side.id,1,null,"",Map.of(),List.of()));
			t.assertTrue(replacement.stage==Stage.RETIRED && !old.audit.held.contains(key),"停用后未释放接管");
			t.assertTrue(Audit.check(world,old,old.index().get(key),opening)==Audit.Result.STRUCTURE,"未恢复主线原始方案");
		}
		t.complete();
	}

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
