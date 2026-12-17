package zongheng.modid.server;

import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.*;

/** A separate JVM per checkpoint. Only runs on the named disposable test level. */
final class RestartCheck {
	private Works service;
	private Project p;
	private int previous;
	private final BlockPos center=new BlockPos(128,300,128);

	void tick(MinecraftServer server) {
		var dir=server.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
		if (!dir.getFileName().toString().startsWith("Zongheng-restart-check-")) {
			Zongheng.LOGGER.error("拒绝在非测试世界运行");
			server.stop(false);
			return;
		}
		var w=server.getOverworld();
		if (service==null) {
			for (int i=6;i<=10;i++) for (int j=6;j<=10;j++) w.setChunkForced(i,j,true);
			var actor=SurvivalGameTests.player(w,"Restart",true,center);
			var store=new Store(dir.resolve("check"));
			var cfg=new Config();
			cfg.blocksPerTick=128;
			service=new Works(server,cfg,store,id->actor);
			if (store.data.projects.isEmpty()) {
				p=new Project();
				p.owner=actor.getUuid();
				p.dimension=w.getRegistryKey().getValue().toString();
				p.draft=new Draft("重启实测","default",0,List.of(new Point(center.north(20),false,true,""),
					new Point(center,false,true,"南湖"),new Point(center.south(20),false,true,"")),Map.of(),Map.of());
				p.plan=Construction.ordered(RoutePlanner.plan(p.draft,Templates.defaults(),(x,z)->298,5000));
				for (Cell c:p.plan.cells()) {
					if (!w.getBlockState(c.pos()).isAir()) throw new IllegalStateException("测试区域非空");
					Site.cost(p.need,c.state());
				}
				for (Filter f:p.plan.filters()) Site.KIT.forEach((k,n)->p.need.merge(k,n,Integer::sum));
				p.need.forEach((k,n)->p.ledger.give(p.owner,k,n));
				p.stage=Stage.BUILDING;
				store.data.projects.put(p.id,p);
				store.write(p.file(),p.plan);
				store.save();
				previous=-1;
			} else {
				p=store.data.projects.values().iterator().next();
				actor.setUuid(p.owner);
				previous=p.filled.size();
			}
			Zongheng.LOGGER.info("重启测试读取 · 阶段 {} 进度 {} 已装 {}",p.stage,p.cursor,p.filled.size());
		}
		service.tick();
		if (p.stage==Stage.PAUSED && !p.busy || server.getTicks()>1600) {
			p.plan.cells().stream().filter(c->!Construction.intact(w,p,c,w.getBlockState(c.pos()))).limit(20).forEach(c->
				Zongheng.LOGGER.error("差异 {} {} => {} 东西南北 {} {} {} {}",c.pos(),c.state(),w.getBlockState(c.pos()),
				w.getBlockState(c.pos().east()),w.getBlockState(c.pos().west()),w.getBlockState(c.pos().south()),w.getBlockState(c.pos().north())));
			throw new IllegalStateException("重启测试中断 "+p.note+" "+p.problems.stream().limit(2).toList());
		}
		boolean stop=previous==-1 && p.cursor>=512 || previous==0 && p.filled.size()==1
			|| previous==1 && p.stage==Stage.LOADED || previous==12 && server.getTicks()>35;
		if (stop) {
			if (previous>=1) {
				if (p.filled.size()!=12 || !p.ledger.consumed().equals(p.need)) throw new IllegalStateException("账本不符");
				for (Filter f:p.plan.filters()) if (!(w.getBlockEntity(f.pos()) instanceof HopperBlockEntity h) ||
					!Construction.settled(h,f.label())) throw new IllegalStateException("漏斗不符 "+f.pos());
			}
			if (p.ledger.consumed().getOrDefault("minecraft:name_tag",0)!=23*p.filled.size())
				throw new IllegalStateException("命名牌数量异常");
			Zongheng.LOGGER.info("重启测试保存 · 阶段 {} 进度 {} 已装 {} 命名牌 {}",p.stage,p.cursor,p.filled.size(),
				p.ledger.consumed().get("minecraft:name_tag"));
			service.close();
			server.stop(false);
		}
	}
}
