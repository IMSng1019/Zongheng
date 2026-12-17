package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.*;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.*;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;

import java.nio.file.Path;
import java.util.*;

public class RailGameTests implements FabricGameTest {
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
