package zongheng.modid.client;

import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.HashSet;

/** Inspect pixels on an exposed wall below an unchanged roof in the disposable client test world. */
final class ClientCheckSurface {
	static void build(ServerWorld world,BlockPos center) {
		for (int x=-2;x<=2;x++) {
			for (int y=-1;y<=1;y++)
				world.setBlockState(center.add(x,y,0),(Math.abs(x)==2?Blocks.OAK_LOG:Blocks.BRICKS).getDefaultState());
			world.setBlockState(center.add(x,2,0),Blocks.STONE_BRICK_SLAB.getDefaultState());
			for (int z=3;z<=6;z++) world.setBlockState(center.add(x,-2,z),Blocks.WATER.getDefaultState());
		}
		world.setBlockState(center.add(1,-1,2),Blocks.CHEST.getDefaultState().with(Properties.HORIZONTAL_FACING,Direction.SOUTH));
		var tree=center.add(-10,-1,5);
		for (int y=0;y<4;y++) world.setBlockState(tree.up(y),Blocks.OAK_LOG.getDefaultState());
		for (int x=-2;x<=2;x++) for (int z=-2;z<=2;z++) for (int y=2;y<=4;y++) {
			if ((x!=0 || z!=0 || y==4) && Math.abs(x)+Math.abs(z)+y<=6)
				world.setBlockState(tree.add(x,y,z),Blocks.OAK_LEAVES.getDefaultState().with(Properties.PERSISTENT,true));
		}
	}

	static void check(MinecraftClient mc,Editor editor,MapCamera cam,BlockPos center,boolean changed) {
		if (!mc.world.getBlockState(center).isOf(changed?Blocks.LAPIS_BLOCK:Blocks.BRICKS))
			throw new IllegalStateException("墙面测试方块尚未同步");
		try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			var colors=new HashSet<Integer>();
			int red=0,blue=0;
			for (int i=-5;i<=5;i++) for (int j=-5;j<=5;j++) {
				double x=center.getX()+i/16.,y=center.getY()+j/16.,z=center.getZ()+.5;
				int u=(int)(cam.sx(x,y,z)*image.getWidth()/editor.width);
				int v=(int)(cam.sy(x,y,z)*image.getHeight()/editor.height);
				int pixel=image.getColor(u,v);
				colors.add(pixel);
				red+=pixel&255;
				blue+=pixel>>16&255;
			}
			if (colors.size()<4 || (changed?blue<=red:red<=blue))
				throw new IllegalStateException("地表侧面缺少方块材质或未更新 "+colors.size()+" colors, R/B="+red+"/"+blue);
			var chest=center.add(1,-1,2);
			int u=(int)(cam.sx(chest.getX(),chest.getY(),chest.getZ())*image.getWidth()/editor.width);
			int v=(int)(cam.sy(chest.getX(),chest.getY(),chest.getZ())*image.getHeight()/editor.height);
			int pixel=image.getColor(u,v);
			if ((pixel&255)<=(pixel>>8&255)) throw new IllegalStateException("地表箱子未显示 "+Integer.toHexString(pixel));
		}
	}
}
