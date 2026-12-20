package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.*;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.*;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.*;

public class RailGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void surveyCoversOuterBridgeCorners(TestContext test) {
		var world=test.getWorld();
		var bend=test.getAbsolutePos(BlockPos.ORIGIN).withY(280);
		var owner=SurvivalGameTests.player(world,"Surveyor",true,bend);
		for (int dx:new int[]{-1,1}) for (int dz:new int[]{-1,1}) {
			var from=new Point(bend.east(40*dx),false,true,"");
			var to=new Point(bend.south(40*dz),false,true,"");
			var via=new Point(bend,false,true,"");
			for (var points:List.of(List.of(from,to),List.of(from,via,to))) {
				var project=new Project();
				project.dimension=world.getRegistryKey().getValue().toString();
				project.draft=new Draft("弯桥","default",0,points,Map.of(),Map.of());
				var site=new Site(owner,project,new Config(),List.of());
				site.route();
				// Model a flat bed only where the server actually requests a column.
				for (var p:site.columns) site.surface.put(p.withY(0).asLong(),bend.getY()-24);
				var plan=RoutePlanner.plan(project.draft,Templates.defaults(),site::ground,20000);
				test.assertTrue(plan.issues().stream().noneMatch(Issue::blocking),plan.issues().toString());
				test.assertTrue(plan.cells().stream().anyMatch(c->c.source().contains("直角弯") && c.state().isOf(Blocks.RAIL)),
						"弯桥轨道缺失 "+points);
			}
		}
		test.complete();
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=300)
	public void rideMixedGradesOverUnevenGround(TestContext test) {
		var world = test.getWorld();
		var start = test.getAbsolutePos(BlockPos.ORIGIN).west(80).withY(285);
		var end = start.south(49).up(5);
		var chunks = new HashSet<ChunkPos>();
		var project = new Project();
		project.dimension = world.getRegistryKey().getValue().toString();
		var controls = List.of(start.north(5), start, start.south(32).up(10), end, end.south(5));
		project.draft = new Draft("坡桥试车", "default", 0,
				controls.stream().map(p -> new Point(p,false,true,"")).toList(), Map.of(), Map.of());
		for (int i = -5; i <= 54; i++) {
			int bed = i <= 0 ? 283 : i <= 13 ? 274 : i <= 26 ? 261 : i < 49 ? 270 : 288;
			for (int x = -5; x <= 5; x++) {
				var at = start.add(x,0,i).withY(bed);
				var chunk = new ChunkPos(at);
				if (project.surveyed.add(chunk.toLong()) && world.setChunkForced(chunk.x,chunk.z,true)) chunks.add(chunk);
				world.setBlockState(at, Blocks.STONE.getDefaultState(), Block.NOTIFY_LISTENERS);
				if (i >= 14 && i <= 26) world.setBlockState(at.withY(304), Blocks.STONE.getDefaultState(), Block.NOTIFY_LISTENERS);
			}
		}
		var owner = SurvivalGameTests.player(world, "Surveyor", true, start);
		var site = new Site(owner, project, new Config(), List.of());
		site.route();
		test.assertTrue(site.capture(200000), "沿线地形采样未完成");
		project.plan = Construction.ordered(RoutePlanner.plan(project.draft, Templates.defaults(), site, 20000));
		var plan = project.plan;
		test.assertTrue(plan.issues().stream().noneMatch(Issue::blocking), plan.issues().toString());
		RoadGeometry.requirePassage(project);
		for (int y : new int[]{274,261,270}) {
			test.assertTrue(plan.supports().stream().anyMatch(p -> p.getY() == y), "桥墩未落到 " + y);
		}
		for (Cell c : plan.cells()) {
			test.assertTrue(world.getBlockState(c.pos()).isAir(), "侵入地面 " + c.pos());
			world.setBlockState(c.pos(), c.state(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
		}
		for (BlockPos p : plan.supports()) {
			test.assertTrue(world.getBlockState(p).isOf(Blocks.STONE) && !world.getBlockState(p.up()).isAir(), "支撑脱空 " + p);
		}
		for (Cell c : plan.cells()) if (c.state().isOf(Blocks.POWERED_RAIL))
			world.updateNeighbor(c.pos(), world.getBlockState(c.pos().down()).getBlock(), c.pos().down());
		test.runAtTick(8, () -> {
			for (Cell c : plan.cells()) if (c.state().isOf(Blocks.POWERED_RAIL)) {
				var state = world.getBlockState(c.pos());
				test.assertTrue(Construction.stable(c,state) && Traction.check(world,c.pos(),state) == Traction.ON,
						"坡桥接缝轨向或供电异常 " + c.pos());
			}
		});
		for (int sign : new int[]{1,-1}) {
			var from = sign == 1 ? start.north(3).west() : end.south(3).east();
			var to = sign == 1 ? end.south(3).west() : start.north(3).east();
			var cart = new ChestMinecartEntity(world, from.getX()+.5, from.getY()+.125, from.getZ()+.5);
			cart.setVelocity(0,0,.35 * sign);
			test.runAtTick(10, () -> test.assertTrue(world.spawnEntity(cart), "无法生成坡桥试车"));
			for (int tick = 11; tick <= 250; tick++) test.runAtTick(tick, () -> {
				if (cart.isAlive() && cart.getBlockPos().equals(to)) cart.discard();
			});
			test.runAtTick(251, () -> test.assertTrue(cart.isRemoved() && cart.getBlockPos().equals(to),
					"矿车未沿右轨到达 " + to + "，实际位置 " + cart.getBlockPos()));
		}
		test.runAtTick(252, () -> {
			for (var c : chunks) world.setChunkForced(c.x,c.z,false);
			test.complete();
		});
	}

	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=2000)
	public void rebuildThroughHillAndStation(TestContext test) throws Exception {
		var world=test.getWorld();
		var server=world.getServer();
		BlockPos base=test.getAbsolutePos(new BlockPos(0,0,0)).withY(245).north(60).west(128);
		var owner=SurvivalGameTests.player(world,"Builder",false,base.south(60));
		var guest=SurvivalGameTests.player(world,"Helper",false,base.south(60));
		var op=SurvivalGameTests.player(world,"Officer",true,base.south(60));
		Set<ChunkPos> chunks=new HashSet<>();
		for (int x=-1;x<=1;x++) for (int z=-1;z<=10;z++) {
			var c=new ChunkPos(base.add(x*16,0,z*16));
			if (world.setChunkForced(c.x,c.z,true)) chunks.add(c);
		}
		for (int z=-4;z<150;z++) for (int x=-7;x<=7;x++) {
			var a=base.add(x,0,z);
			boolean ocean=z>=45 && z<71;
			world.setBlockState(a.down(ocean?16:2).up(z==44 || z==71?5:0),Blocks.STONE.getDefaultState(),2);
			if (ocean && z!=56) world.setBlockState(a.down(15),Blocks.WATER.getDefaultState(),2);
			if (z>=3 && z<10) for (int i=-1;i<=6;i++) world.setBlockState(a.up(i),Blocks.STONE.getDefaultState(),2);
			if (z==56 && (x<-1 || x>1)) world.setBlockState(a.down(13),Blocks.STONE_BRICKS.getDefaultState(),2);
		}
		var dir=Path.of("rail-checks",UUID.randomUUID().toString());
		var cfg=new Config();
		cfg.blocksPerTick=96;
		Map<String,byte[]> files=new HashMap<>();
		String folder="/data/zongheng/templates/";
		for (String file:List.of("直线","车站","直线 桥1","k=0.25斜坡","红石路口（默认直行）")) {
			try (var in=getClass().getResourceAsStream(folder+file+".litematic")) { files.put(file+".litematic",in.readAllBytes()); }
		}

		class Journey {
			Works service;
			Store store;
			Project project;
			String preset;
			int phase, deposits, before;
			BlockPos wall;
			Journey() { load(); }
			void load() {
				store=new Store(dir);
				service=new Works(server,cfg,store,id->owner);
			}
			Point at(int z,int dy) { return new Point(base.south(z).up(dy),z==110,true,""); }
			Draft line(int end) {
				return new Draft("验收",preset,0,List.of(at(0,0),at(15,0),at(44,5),at(71,5),at(98,0),at(110,0),
					at(end,0)),Map.of(),Map.of());
			}
			void send(ServerPlayerEntity player,Action a,Draft draft) {
				service.receive(player,new Request(a,project==null?"":project.id,project==null?0:project.version,draft,"",Map.of(),List.of()));
			}
			void tick() {
				service.tick();
				if (!store.data.projects.isEmpty()) project=store.data.projects.values().iterator().next();
				if (project!=null && project.busy) return;
				switch (phase) {
					case 0 -> service.receive(owner,new Request(Action.UPLOAD,"",0,null,"样板",files,List.of()));
					case 1 -> {
						if (store.data.presets.isEmpty()) return;
						preset=store.data.presets.keySet().iterator().next();
						send(owner,Action.SUBMIT,line(132));
					}
					case 2 -> {
						if (project==null) return;
						test.assertTrue(project.stage==Stage.REVIEW,"普通玩家跳过审核");
						test.assertTrue(!store.data.presets.get(preset).published,"误公开");
						send(op,Action.AMEND,line(137));
					}
					case 3 -> {
						test.assertTrue(project.stage==Stage.WAITING && !project.need.equals(project.previous),"无改线差价");
						send(owner,Action.ACCEPT,null);
					}
					case 4 -> {
						test.assertTrue(project.stage==Stage.READY && !project.blocked.isEmpty(),"未识别清障");
						test.assertTrue(project.plan.cells().stream().anyMatch(c->c.source().contains("隧道")),"缺少隧道");
						test.assertTrue(project.plan.cells().stream().anyMatch(Cell::pier),"缺少桥墩");
						for (long pos:project.blocked) world.setBlockState(BlockPos.fromLong(pos),Blocks.AIR.getDefaultState(),2);
						project.invites.add(guest.getUuid());
						send(owner,Action.CHECK,null);
					}
					case 5 -> {
						test.assertTrue(project.blocked.isEmpty(),"复核未通过 "+project.problems.stream().limit(2).toList());
						var donor=deposits%2==0?owner:guest;
						int i=0;
						for (var e:project.need.entrySet()) {
							int due=project.ledger.missing(e.getKey(),e.getValue());
							if (due<=0) continue;
							var item=Registries.ITEM.get(new Identifier(e.getKey()));
							donor.getInventory().setStack(i++,new ItemStack(item,Math.min(due,item.getMaxCount())));
						}
						if (i>0) {
							send(donor,Action.GIVE,null);
							deposits++;
							return;
						}
						send(owner,Action.START,null);
					}
					case 6 -> {
						test.assertTrue(project.stage==Stage.BUILDING,"开工失败 "+project.note);
						wall=project.plan.cells().get(project.cursor+120).pos();
						world.setBlockState(wall,Blocks.COBBLESTONE.getDefaultState(),2);
					}
					case 7 -> {
						if (project.stage!=Stage.PAUSED) return;
						world.setBlockState(wall,Blocks.AIR.getDefaultState(),2);
						send(owner,Action.START,null);
					}
					case 8 -> {
						test.assertTrue(project.stage==Stage.BUILDING,"未恢复 "+project.note);
						if (project.ledger.consumed().isEmpty()) return;
						before=project.cursor;
						service.close();
						load();
						project=store.data.projects.values().iterator().next();
						test.assertTrue(project.cursor==before && project.recover,"重启丢失进度");
					}
					case 9 -> {
						test.assertTrue(project.stage!=Stage.PAUSED,"续建中断 "+project.note);
						if (project.stage!=Stage.LOADED) return;
						test.assertTrue(project.need.equals(project.ledger.consumed()),"消耗不等于需求");
						test.assertTrue(!project.ledger.totals(guest.getUuid()).isEmpty(),"缺少伙伴出资");
						Zongheng.LOGGER.info("跨海铁路与车站完工，共 {} 格，重载续建自 {}，共交料 {} 批",project.cursor,before,deposits);
						service.close();
						for (var c:chunks) world.setChunkForced(c.x,c.z,false);
						test.complete();
					}
				}
				phase++;
			}
		}
		test.runAtEveryTick(new Journey()::tick);
	}
}
