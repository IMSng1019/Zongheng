package zongheng.modid.client;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.EmptyBlockView;
import net.minecraft.world.Heightmap;
import net.minecraft.world.LightType;
import net.minecraft.world.biome.ColorResolver;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;
import net.minecraft.world.chunk.light.LightingProvider;

import java.util.function.IntFunction;

/** A single chunk and a one-block border for face culling, ambient occlusion and water edges. */
final class SurfaceView implements BlockRenderView {
	record Column(int top,int cover) {
		static final Column UNKNOWN=new Column(Integer.MIN_VALUE,Integer.MAX_VALUE);

		static Column scan(int top,int bottom,IntFunction<BlockState> read) {
			// Foliage, grass and rails leave ground visible. Stop at the first roof or fluid.
			int y=top;
			for (;y>=bottom;y--) {
				var state=read.apply(y);
				if (!state.getFluidState().isEmpty()) break;
				if (state.isAir() || state.getBlock() instanceof LeavesBlock) continue;
				if (state.isOpaqueFullCube(EmptyBlockView.INSTANCE,BlockPos.ORIGIN)
						|| state.isSideSolidFullSquare(EmptyBlockView.INSTANCE,BlockPos.ORIGIN,Direction.UP)
						|| state.isSideSolidFullSquare(EmptyBlockView.INSTANCE,BlockPos.ORIGIN,Direction.DOWN)) break;
			}
			return new Column(top,y);
		}

		int lowest(Column west,Column east,Column north,Column south) {
			int neighbor=Math.min(Math.min(west.cover,east.cover),Math.min(north.cover,south.cover));
			return neighbor<cover?neighbor+1:cover;
		}
	}

	private static final int WIDTH=18;
	private final ClientWorld world;
	private final int x0,z0;
	private final WorldChunk[] chunks=new WorldChunk[WIDTH*WIDTH];
	private final Column[] columns=new Column[WIDTH*WIDTH];
	private final int[] low=new int[WIDTH*WIDTH];

	SurfaceView(ClientWorld world,int x0,int z0) {
		this.world=world;
		this.x0=x0;
		this.z0=z0;
		var pos=new BlockPos.Mutable();
		for (int dz=-1;dz<=16;dz++) for (int dx=-1;dx<=16;dx++) {
			int x=x0+dx,z=z0+dz,i=index(dx,dz);
			var chunk=world.getChunkManager().getChunk(x>>4,z>>4,ChunkStatus.FULL,false);
			chunks[i]=chunk;
			columns[i]=chunk==null?Column.UNKNOWN:Column.scan(chunk.sampleHeightmap(Heightmap.Type.WORLD_SURFACE,x&15,z&15),
				world.getBottomY(),y->chunk.getBlockState(pos.set(x,y,z)));
			low[i]=columns[i].cover;
		}
		for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
			int i=index(x,z);
			low[i]=Math.max(world.getBottomY(),columns[i].lowest(columns[i-1],columns[i+1],columns[i-WIDTH],columns[i+WIDTH]));
		}
	}

	private static int index(int x,int z) { return (z+1)*WIDTH+x+1; }
	int top(int x,int z) { return columns[index(x,z)].top; }
	int lowest(int x,int z) { return low[index(x,z)]; }

	// Even a model asking about its neighbors only sees the exposed shell. Unknown or
	// buried space occludes faces without querying block states or loading chunks.
	@Override public BlockState getBlockState(BlockPos pos) {
		int x=pos.getX()-x0,z=pos.getZ()-z0;
		if (x<-1 || z<-1 || x>16 || z>16) return Blocks.STONE.getDefaultState();
		int i=index(x,z);
		if (pos.getY()<low[i]) return Blocks.STONE.getDefaultState();
		if (pos.getY()>columns[i].top) return Blocks.AIR.getDefaultState();
		return chunks[i].getBlockState(pos);
	}

	@Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
	@Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
	@Override public int getHeight() { return world.getHeight(); }
	@Override public int getBottomY() { return world.getBottomY(); }
	@Override public LightingProvider getLightingProvider() { return world.getLightingProvider(); }
	@Override public int getLightLevel(LightType type,BlockPos pos) { return 15; }
	@Override public int getColor(BlockPos pos,ColorResolver resolver) { return world.getColor(pos,resolver); }
	@Override public float getBrightness(Direction face,boolean shade) { return world.getBrightness(face,shade)*.72f; }
}
