package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

/** A small margin allows camera motion without resampling all loaded columns each frame. */
final class SurfaceMesh implements AutoCloseable {
	static boolean detailed(MapCamera cam,Clip clip) {
		return cam.modelScale() && !clip.cutaway();
	}

	record Area(int x,int z,int rx,int rz,int stride,int ceiling) {
		private static int aligned(double coord,int stride) {
			return (int)Math.floor(coord/stride)*stride;
		}

		static Area around(MapCamera cam,Clip clip) {
			int step=cam.surfaceStride();
			return new Area(aligned(cam.x,step),aligned(cam.z,step),
				Math.min(MapCamera.SURFACE_RADIUS,cam.surfaceRadius(true,step)+8),
				Math.min(MapCamera.SURFACE_RADIUS,cam.surfaceRadius(false,step)+8),
				step,clip.cutaway()?clip.ceiling():Integer.MAX_VALUE);
		}

		boolean covers(MapCamera cam,Clip clip) {
			return ceiling==(clip.cutaway()?clip.ceiling():Integer.MAX_VALUE) && stride==cam.surfaceStride()
				&& Math.abs(aligned(cam.x,stride)-x)/stride+cam.surfaceRadius(true,stride)<=rx
				&& Math.abs(aligned(cam.z,stride)-z)/stride+cam.surfaceRadius(false,stride)<=rz;
		}
	}

	private final MapMesh mesh=new MapMesh();
	private Area area;
	private ClientWorld world;
	private long epoch;

	void invalidate(ChunkPos chunk) {
		if (area!=null && Math.abs(chunk.getCenterX()-area.x)<=area.rx*area.stride+8
				&& Math.abs(chunk.getCenterZ()-area.z)<=area.rz*area.stride+8) area=null;
	}

	void render(ToolScreen screen,MapCamera cam,Clip clip) {
		var current=MinecraftClient.getInstance().world;
		if (current==null) return;
		screen.g.draw();
		boolean detail=detailed(cam,clip);
		if (!detail || !screen.surfaceModels.prepare(current,cam)) overview(screen,cam,clip,current);
		if (detail) screen.surfaceModels.draw(screen.g,cam);
	}

	private void overview(ToolScreen screen,MapCamera cam,Clip clip,ClientWorld current) {
		var layer=RenderLayer.getGui();
		if (world!=current || epoch!=current.getTime()/10 || area==null || !area.covers(cam,clip)) {
			world=current;
			epoch=world.getTime()/10;
			area=Area.around(cam,clip);
			mesh.build(layer,this::build);
		}
		MapMesh.batch(layer,()->mesh.draw(cam.transform(MapMesh.pose(screen.g),new BlockPos(area.x,0,area.z),true)));
	}

	private void build(VertexConsumer out) {
		var pos=new BlockPos.Mutable();
		int step=area.stride;
		var row=new Row(out,step);
		for (int j=-area.rz;j<=area.rz;j++) {
			int dz=j*step,z=area.z+dz;
			int lastChunk=Integer.MIN_VALUE;
			WorldChunk chunk=null;
			for (int i=-area.rx;i<=area.rx;i++) {
				int dx=i*step,x=area.x+dx;
				if ((x>>4)!=lastChunk) {
					lastChunk=x>>4;
					chunk=world.getChunkManager().getChunk(lastChunk,z>>4,ChunkStatus.FULL,false);
				}
				if (chunk==null) continue;
				int top=chunk.sampleHeightmap(Heightmap.Type.WORLD_SURFACE,x&15,z&15);
				if (top<world.getBottomY()) continue;
				// Cutaways show depth only. Never sample the block below the surface.
				int color;
				if (top>area.ceiling) {
					color=((14+Math.min(40,top-area.ceiling))<<24)|0x849cc2;
					top=area.ceiling;
				} else {
					pos.set(x,top,z);
					color=0x39000000|chunk.getBlockState(pos).getMapColor(world,pos).color;
				}
				row.add(dx,top+1,dz,color);
			}
		}
		row.finish();
	}

	// Still sample every column at detail zoom. Only coalesce contiguous, identical surface tiles.
	static final class Row {
		private final VertexConsumer out;
		private final int step;
		private int left,right,height,z,color;

		Row(VertexConsumer out,int step) {
			this.out=out;
			this.step=step;
		}

		void add(int x,int y,int depth,int tint) {
			if (x!=right || height!=y || z!=depth || color!=tint) {
				finish();
				left=x;
				height=y;
				z=depth;
				color=tint;
			}
			right=x+step;
		}

		void finish() {
			if (left==right) return;
			out.vertex(right,height,z+step).color(color).next();
			out.vertex(right,height,z).color(color).next();
			out.vertex(left,height,z).color(color).next();
			out.vertex(left,height,z+step).color(color).next();
			left=right;
		}
	}

	@Override public void close() {
		world=null;
		area=null;
		mesh.close();
	}
}
