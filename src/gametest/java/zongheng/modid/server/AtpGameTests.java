package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exercises the real optional API and the same world audit used by live projects. */
public final class AtpGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=350)
	public void draftKeepsOperatingLine(TestContext test) {
		var world=test.getWorld();
		var a=test.getAbsolutePos(new BlockPos(1,1,1)).withY(180);
		var actor=SurvivalGameTests.player(world,"RoadOwner",false,a);
		var store=new Store(Path.of("atp-checks",java.util.UUID.randomUUID().toString()));
		var p=new Project();
		p.dimension=world.getRegistryKey().getValue().toString();
		p.draft=new Draft("既有线","default",5,List.of(new Point(a,false,true,""),new Point(a.south(10),false,true,"")),Map.of(),Map.of());
		p.plan=zongheng.modid.plan.RoutePlanner.plan(p.draft,zongheng.modid.template.Templates.defaults(),(x,z)->178,10000);
		p.owner=actor.getUuid();
		p.ownerName="RoadOwner";
		p.version=1;
		p.stage=Stage.OPEN;
		p.cursor=p.plan.cells().size();
		for(var c:p.plan.cells()) world.setBlockState(c.pos(),c.state(),2);
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		var service=new Works(world.getServer(),new Config(),store,id->actor);
		service.tick();
		boolean atp=FabricLoader.getInstance().isModLoaded("advanced_teleport");
		test.assertTrue(!atp || p.registered.size()==1,"原线路 ATP 登记失败 "+p.atp);
		var initial=Map.copyOf(p.registered);
		var draft=new Draft("草稿","default",5,List.of(new Point(a,false,true,""),new Point(a.south(13),false,true,"")),Map.of(),Map.of());
		service.receive(actor,new Request(Action.SAVE,p.id,p.version,draft,"",Map.of(),List.of()));
		test.runAtEveryTick(()->{
			service.tick();
			var q=store.data.projects.get(p.id);
			if(q==p || q.busy) return;
			test.assertTrue(q.operating==p && q.stage==Stage.DRAFT && !q.beforeCells.isEmpty(),"原线路丢失");
			service.close();
			var loaded=new Store(store.dir);
			var revised=loaded.data.projects.get(p.id);
			Atp.tick(world.getServer(),loaded,10000);
			test.assertTrue(revised.operating.stage==Stage.OPEN && initial.equals(revised.operating.registered),"重载后错误撤回运营线路");
			var next=new Works(world.getServer(),new Config(),loaded,id->actor);
			next.receive(actor,new Request(Action.CANCEL,q.id,q.version,null,"",Map.of(),List.of()));
			var restored=loaded.data.projects.get(p.id);
			test.assertTrue(restored.stage==Stage.OPEN && restored.version==1 && restored.nextVersion>=3,"取消改线未恢复原工程");
			restored.stage=Stage.RETIRED;
			restored.nextAudit=0;
			next.tick();
			test.assertTrue(restored.registered.isEmpty(),"停用后有残留登记");
			next.close();
			test.complete();
		});
	}

	@GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 100)
	public void reconnectAndRepair(TestContext context) {
		var world = context.getWorld();
		var server = world.getServer();
		Project p = new Project();
		p.dimension = world.getRegistryKey().getValue().toString();
		Store store = new Store(Path.of("atp-checks", p.id));
		List<Cell> cells = new ArrayList<>();
		List<BlockPos> centers = new ArrayList<>();
		BlockPos start = context.getAbsolutePos(new BlockPos(3, 1, 1));
		for (int z = 0; z <= 4; z++) {
			centers.add(start.south(z));
			for (int x = -2; x <= 2; x++) {
				BlockPos pos = start.add(x, 0, z);
				world.setBlockState(pos, Blocks.BLUE_ICE.getDefaultState());
				cells.add(new Cell(pos, Blocks.BLUE_ICE.getDefaultState(), "冰面", false, false));
			}
		}
		p.plan = new Plan(cells, List.of(), List.of(), centers, List.of());
		p.draft = new Draft("冰道", "default", 5, List.of(new Point(start, true, true, ""),
				new Point(start.south(4), false, true, "")), Map.of(), Map.of());
		p.stage = Stage.BUILT;
		store.write(p.file(), p.plan);
		store.data.projects.put(p.id, p);
		Atp.tick(server, store, 100);
		context.assertTrue(p.registered.isEmpty(), "结构建成不能提前登记");
		p.stage = Stage.OPEN;
		Atp.tick(server, store, 100);
		if (!FabricLoader.getInstance().isModLoaded("advanced_teleport")) {
			context.assertTrue(p.registered.isEmpty() && p.atp.contains("独立运行"), "无 ATP 独立运行");
			context.complete();
			return;
		}
		context.assertTrue(p.atp.startsWith("已同步") && p.registered.size() == 2, "应登记一路一站 " + p.atp);
		var initial = Map.copyOf(p.registered);
		long revision = p.atpRevision;
		store = new Store(store.dir);
		p = store.data.projects.get(p.id);
		Atp.tick(server, store, 100);
		context.assertTrue(p.atpRevision == revision && initial.equals(p.registered), "同一快照重复同步不得增版");
		p.pendingRegistration.putAll(initial);
		p.registered.clear();
		store.save();
		store = new Store(store.dir);
		p = store.data.projects.get(p.id);
		Atp.tick(server, store, 100);
		context.assertTrue(p.atpRevision == revision && initial.equals(p.registered) && p.pendingRegistration.isEmpty(),
				"登记后应答丢失时应从快照恢复");
		var foreign = new Project();
		foreign.id = p.id;
		foreign.dimension = p.dimension;
		foreign.draft = p.draft;
		foreign.plan = p.plan;
		foreign.stage = Stage.OPEN;
		store.data.projects.put(p.id, foreign);
		Atp.tick(server, store, 100);
		context.assertTrue(foreign.atp.contains("ATP-1003") && foreign.registered.isEmpty(), "拒绝抢占外部同名记录");
		store.data.projects.put(p.id, p);
		world.setBlockState(start.south(2), Blocks.AIR.getDefaultState());
		p.nextAudit = 0;
		Atp.tick(server, store, 100);
		context.assertTrue(p.registered.size() == 3 && p.atp.contains("待修复"), "断路须拆成两段 " + p.atp);
		world.setBlockState(start.south(2), Blocks.BLUE_ICE.getDefaultState());
		p.nextAudit = 0;
		Atp.tick(server, store, 100);
		context.assertTrue(initial.equals(p.registered), "修复后应恢复登记");
		p.stage = Stage.RETIRED;
		p.nextAudit = 0;
		Atp.tick(server, store, 100);
		context.assertTrue(p.registered.isEmpty() && p.atp.startsWith("已撤回"), "停用后必须撤回");
		context.complete();
	}
}
