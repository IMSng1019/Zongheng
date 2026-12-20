package zongheng.modid.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.RailShape;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/** Development-only projection check in ClientCheck's disposable flat world. */
final class ClientCheckProjection {
	final BlockPos bend,rail;
	private final BlockPos junction;

	ClientCheckProjection(BlockPos spawn) {
		bend=spawn.south(16).east(7).up(12);
		junction=bend.south(52);
		rail=bend.west(12).north();
	}

	Draft route() {
		return new Draft("高架转角","default",0,List.of(new Point(bend.west(48),false,true,""),
			new Point(junction,false,true,"南湖"),new Point(junction.south(28),false,true,"")),Map.of(),Map.of());
	}

	void checkPlan(View view) {
		var cells=view.plan().cells();
		if (!view.plan().junctions().contains(junction) || cells.stream().noneMatch(c->c.source().contains("直角弯"))
				|| cells.stream().noneMatch(c->c.pos().equals(rail) && c.state().isOf(Blocks.POWERED_RAIL)))
			throw new IllegalStateException("预览缺少弯桥、十字路口或引轨 "+view.plan().issues());
	}

	void build(ServerPlayerEntity player) {
		var world=player.getServerWorld();
		var stand=bend.west(7).north(16).up(10);
		world.setBlockState(stand.down(),Blocks.STONE.getDefaultState());
		player.networkHandler.requestTeleport(stand.getX()+.5,stand.getY(),stand.getZ()+.5,0,22);
		world.setBlockState(rail.down(),Blocks.DIAMOND_BLOCK.getDefaultState());
		world.setBlockState(rail,Blocks.POWERED_RAIL.getDefaultState().with(Properties.STRAIGHT_RAIL_SHAPE,RailShape.NORTH_SOUTH),
			Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
	}

	private static Object read(Object source,String name) throws ReflectiveOperationException {
		var field=source.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(source);
	}

	@SuppressWarnings("unchecked")
	void check(MinecraftClient mc,Blueprint scene,boolean clipped) throws Exception {
		var path=mc.runDirectory.toPath().resolve("screenshots");
		Files.createDirectories(path);
		try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve(clipped?"zongheng-projection-cut.png":"zongheng-projection.png"));
		}
		var renderer=read(scene,"ghosts");
		var models=(Long2ObjectMap<Cell>)read(renderer,"models");
		var conflicts=(LongSet)read(renderer,"conflicts");
		var projection=new GhostView(mc.world,models);
		var base=rail.down().east();
		if (projection.getBlockState(base).isAir()
				|| Block.shouldDrawSide(projection.getBlockState(base),projection,base,Direction.EAST,base.east())!=clipped)
			throw new IllegalStateException("路基接触面或剖面显示错误");
		if (clipped) {
			if (!conflicts.isEmpty() || !models.containsKey(rail.asLong()) || models.containsKey(base.east().asLong()))
				throw new IllegalStateException("清障后未更新投影或未应用剖面");
			return;
		}
		if (!conflicts.contains(rail.asLong()) || !conflicts.contains(rail.down().asLong()))
			throw new IllegalStateException("未标记轨向错误及占位方块");
		if (models.values().stream().noneMatch(c->c.source().contains("直角弯") && c.state().isOf(Blocks.RAIL))
				|| models.values().stream().noneMatch(c->c.pos().isWithinDistance(junction,15) && c.state().isOf(Blocks.HOPPER)))
			throw new IllegalStateException("投影缺少弯轨或远端路口漏斗");
		Zongheng.LOGGER.info("纵横客户端测试 · 弯桥和十字路口投影 {} 格，冲突 {} 格",models.size(),conflicts.size());
	}
}
