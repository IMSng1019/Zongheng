package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.block.AbstractChestBlock;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.random.Random;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/** Shared by all panes of an open editor. Model coordinates, including fluid vertices, are section-local. */
final class SurfaceModels implements AutoCloseable {
	private static final long BUILD_NANOS=3_000_000;
	private static final int MAX_BYTES=48*1024*1024, MAX_CHUNKS=384;
	private static final List<ChunkPos> NEAREST_FIRST=chunkOffsets();
	private final LinkedHashMap<Long,Tile> cache=new LinkedHashMap<>(64,.75f,true);
	private final List<Section> visible=new ArrayList<>();
	private final List<Section> transparent=new ArrayList<>();
	private final List<Special> specials=new ArrayList<>();
	private ClientWorld world;
	private long frame,spent;
	private int bytes;

	private record Special(BlockPos pos,BlockState state) {}
	private record Section(BlockPos origin,MapMesh solid,MapMesh transparent,List<Special> specials) {}

	private static List<ChunkPos> chunkOffsets() {
		int radius=(MapCamera.SURFACE_RADIUS+15)/16;
		var offsets=new ArrayList<ChunkPos>();
		for (int z=-radius;z<=radius;z++) for (int x=-radius;x<=radius;x++) offsets.add(new ChunkPos(x,z));
		offsets.sort(Comparator.comparingInt(p->p.x*p.x+p.z*p.z));
		return List.copyOf(offsets);
	}

	private static final class Tile {
		final List<Section> sections=new ArrayList<>();
		int bytes;
		long lastFrame;

		void close() {
			for (var section:sections) {
				section.solid.close();
				section.transparent.close();
			}
		}
	}

	void beginFrame() {
		frame++;
		spent=0;
	}

	// Chunk borders also participate in side exposure, fluid height and ambient occlusion.
	void invalidate(int x,int z,int radius) {
		for (int cz=(z-radius)>>4;cz<=(z+radius)>>4;cz++) for (int cx=(x-radius)>>4;cx<=(x+radius)>>4;cx++) {
			var old=cache.remove(ChunkPos.toLong(cx,cz));
			if (old!=null) {
				bytes-=old.bytes;
				old.close();
			}
		}
	}

	/** Return false while some columns still need the inexpensive overview behind them. */
	boolean prepare(ClientWorld current,MapCamera cam) {
		if (world!=current) {
			close();
			world=current;
		}
		visible.clear();
		transparent.clear();
		specials.clear();
		int x=(int)Math.floor(cam.x),z=(int)Math.floor(cam.z);
		int rx=cam.surfaceRadius(true,1),rz=cam.surfaceRadius(false,1);
		boolean complete=true;
		// Visit the center before pinning old edge tiles. A large view can exceed the cache.
		for (var offset:NEAREST_FIRST) {
			int cx=(x>>4)+offset.x,cz=(z>>4)+offset.z;
			if (cx<(x-rx)>>4 || cx>(x+rx)>>4 || cz<(z-rz)>>4 || cz>(z+rz)>>4) continue;
			long key=ChunkPos.toLong(cx,cz);
			var tile=cache.get(key);
			if (tile==null) {
				if (!current.getChunkManager().isChunkLoaded(cx,cz)) continue;
				if (spent>=BUILD_NANOS || !reserve()) {
					complete=false;
					continue;
				}
				long start=System.nanoTime();
				tile=build(new ChunkPos(cx,cz));
				cache.put(key,tile);
				bytes+=tile.bytes;
				spent+=System.nanoTime()-start;
			}
			show(tile,cam);
		}
		return complete;
	}

	private boolean reserve() {
		while (cache.size()>=MAX_CHUNKS || bytes>=MAX_BYTES) {
			var entries=cache.values().iterator();
			var oldest=entries.next();
			if (oldest.lastFrame==frame) return false;
			entries.remove();
			bytes-=oldest.bytes;
			oldest.close();
		}
		return true;
	}

	private void show(Tile tile,MapCamera cam) {
		tile.lastFrame=frame;
		double rx=cam.width()*.5,ry=cam.height()*.5;
		for (var section:tile.sections) {
			if (!cam.section(section.origin,cam.left()+rx,cam.top()+ry,rx,ry)) continue;
			if (!section.solid.empty()) visible.add(section);
			if (!section.transparent.empty()) transparent.add(section);
			for (var special:section.specials) if (cam.visibleCell(special.pos)) specials.add(special);
		}
	}

	private Tile build(ChunkPos chunk) {
		var view=new SurfaceView(world,chunk.getStartX(),chunk.getStartZ());
		int min=world.getTopY(),max=world.getBottomY()-1;
		for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
			min=Math.min(min,view.lowest(x,z));
			max=Math.max(max,view.top(x,z));
		}
		var tile=new Tile();
		for (int y=min&~15;y<=max;y+=16) {
			var origin=new BlockPos(chunk.getStartX(),y,chunk.getStartZ());
			var section=new Section(origin,new MapMesh(),new MapMesh(),new ArrayList<>());
			int size=bake(view,section,false)+bake(view,section,true);
			if (size>0 || !section.specials.isEmpty()) tile.sections.add(section);
			tile.bytes+=size;
		}
		return tile;
	}

	private static RenderLayer layer(boolean transparent) {
		return transparent?RenderLayer.getTranslucentMovingBlock():RenderLayer.getCutout();
	}

	private static int bake(SurfaceView view,Section section,boolean transparent) {
		var origin=section.origin;
		var mesh=transparent?section.transparent:section.solid;
		var manager=MinecraftClient.getInstance().getBlockRenderManager();
		var matrices=new MatrixStack();
		var random=Random.createLocal();
		var pos=new BlockPos.Mutable();
		return mesh.build(layer(transparent),out->{
			for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
				int bottom=Math.max(view.lowest(x,z),origin.getY());
				int top=Math.min(view.top(x,z),origin.getY()+15);
				for (int y=bottom;y<=top;y++) {
					pos.set(origin.getX()+x,y,origin.getZ()+z);
					var state=view.getBlockState(pos);
					if (state.isAir()) continue;
					if (!transparent && state.getRenderType()==BlockRenderType.ENTITYBLOCK_ANIMATED)
						section.specials.add(new Special(pos.toImmutable(),state));
					if (transparent && !state.getFluidState().isEmpty())
						manager.renderFluid(pos,view,out,state,state.getFluidState());
					if (state.getRenderType()!=BlockRenderType.MODEL
							|| (RenderLayers.getBlockLayer(state)==RenderLayer.getTranslucent())!=transparent) continue;
					matrices.loadIdentity();
					matrices.translate(x,y-origin.getY(),z);
					manager.renderBlock(state,pos,view,matrices,out,true,random);
				}
			}
		});
	}

	// Use the built-in preview, never the live block entity, its inventory or NBT.
	private void drawSpecials(DrawContext g,MapCamera cam) {
		var matrices=g.getMatrices();
		var manager=MinecraftClient.getInstance().getBlockRenderManager();
		cam.immediate(g,()->{
			for (var special:specials) {
				var state=special.state;
				matrices.push();
				cam.modelPosition(matrices.peek().getPositionMatrix(),special.pos);
				if (state.getBlock() instanceof AbstractChestBlock<?> && state.contains(Properties.HORIZONTAL_FACING)) {
					matrices.translate(.5,0,.5);
					matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-state.get(Properties.HORIZONTAL_FACING).asRotation()));
					matrices.translate(-.5,0,-.5);
				}
				manager.renderBlockAsEntity(state,matrices,g.getVertexConsumers(),
					LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
				matrices.pop();
			}
		});
		g.draw();
	}

	void draw(DrawContext g,MapCamera cam) {
		if (visible.isEmpty() && specials.isEmpty() && transparent.isEmpty()) return;
		var pose=MapMesh.pose(g);
		MapMesh.batch(layer(false),()->{
			for (var s:visible) s.solid.draw(cam.transform(new Matrix4f(pose),s.origin,false));
		});
		if (!specials.isEmpty()) drawSpecials(g,cam);
		if (!transparent.isEmpty()) {
			transparent.sort(Comparator.comparingDouble(s->cam.depth(s.origin)));
			MapMesh.batch(layer(true),()->{
				for (var s:transparent) s.transparent.draw(cam.transform(new Matrix4f(pose),s.origin,false));
			});
		}
		// Both callers have scissored this pane. Preserve its color but let the editing grid
		// and blueprint use their own depth, even when the route runs behind a hillside.
		RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT,MinecraftClient.IS_SYSTEM_MAC);
	}

	@Override public void close() {
		for (var tile:cache.values()) tile.close();
		cache.clear();
		visible.clear();
		transparent.clear();
		specials.clear();
		bytes=0;
		world=null;
	}
}
