package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.AbstractChestBlock;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.CubeFace;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.random.Random;
import org.joml.Matrix4f;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.View;
import zongheng.modid.server.Construction;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

/** One active world projection. The section meshes survive camera motion and frustum changes. */
final class GhostRenderer implements AutoCloseable {
	static final int CONFLICT=0xffffdf25;
	private static final Direction[] SIDES=Direction.values();
	private static final long BUILD_NANOS=3_000_000;
	private static final int MAX_CACHED_BYTES=64*1024*1024;

	private static final class Batch {
		final Blueprint.Section section;
		final Box bounds;
		final List<BlockPos> kept=new ArrayList<>();
		final List<Cell> chests=new ArrayList<>();
		final List<Frame> frames=new ArrayList<>();
		final LongOpenHashSet warnings=new LongOpenHashSet();
		final MapMesh blocks=new MapMesh(),chestMesh=new MapMesh(),lines=new MapMesh(),highlights=new MapMesh();
		final Matrix4f pose=new Matrix4f();
		boolean wanted,scanned,ready,visible;
		Vec3d sortedAt;
		double distance;
		int bytes;

		Batch(Blueprint.Section section) {
			this.section=section;
			bounds=new Box(section.origin).stretch(15,15,15).expand(.15);
		}

		void release() {
			blocks.close();
			chestMesh.close();
			highlights.close();
			lines.close();
			ready=false;
			bytes=0;
		}
	}

	private record Frame(Box box,int color) {}
	private final Map<BlockPos,Batch> batches=new HashMap<>();
	private final List<Batch> visible=new ArrayList<>();
	private final Long2ObjectOpenHashMap<Cell> models=new Long2ObjectOpenHashMap<>();
	private final LongOpenHashSet conflicts=new LongOpenHashSet();
	private final Random random=Random.createLocal();
	private final Tint tint=new Tint();
	private final BlockPos.Mutable lookup=new BlockPos.Mutable();
	private ClientWorld world;
	private GhostView projected;
	private View view;
	private Set<BlockPos> done;
	private boolean repair,removal,clearance;
	private Clip.Range slice;
	private List<Blueprint.Section> nearby;

	static int color(Cell cell,BlockState actual) {
		var target=cell.state();
		if (actual==target) return target.isAir()?Blueprint.EMPTY:Blueprint.KEEP;
		if (!actual.isAir() && !(cell.pier() && !target.isAir() && actual.isOf(Blocks.WATER))) return CONFLICT;
		if (target.isAir()) return Blueprint.EMPTY;
		return cell.derived()?Blueprint.AUTO:ToolScreen.TEAL;
	}

	void draw(WorldRenderContext context,View view,List<Blueprint.Section> sections,boolean clearance,Clip clip,Set<BlockPos> done,
			boolean repair,boolean removal) {
		var key=clip.key();
		if (world!=context.world() || this.view!=view || this.done!=done || this.repair!=repair || this.removal!=removal
				|| this.clearance!=clearance || !key.equals(slice)) {
			close();
			world=context.world();
			projected=new GhostView(world,models);
			this.view=view;
			this.done=done;
			this.repair=repair;
			this.removal=removal;
			this.clearance=clearance;
			slice=key;
		}
		if (nearby!=sections) updateRange(sections,clip);
		var eye=context.camera().getPos();
		var frustum=context.frustum();
		visible.clear();
		int bytes=0;
		for (var batch:batches.values()) {
			bytes+=batch.bytes;
			batch.visible=frustum==null || frustum.isVisible(batch.bounds);
			if (!batch.visible) continue;
			var origin=batch.section.origin;
			batch.distance=eye.squaredDistanceTo(origin.getX()+8,origin.getY()+8,origin.getZ()+8);
			visible.add(batch);
		}
		// Keep off-screen meshes for turns, but reclaim them first under memory pressure.
		if (bytes>MAX_CACHED_BYTES) for (var batch:batches.values()) {
			if (batch.visible || batch.bytes==0) continue;
			bytes-=batch.bytes;
			batch.release();
			if (bytes<=MAX_CACHED_BYTES) break;
		}
		if (visible.isEmpty()) return;
		visible.sort(Comparator.comparingDouble(b->b.distance));
		var blocks=RenderLayer.getEntityTranslucentCull(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE);
		var chests=RenderLayer.getEntityTranslucentCull(TexturedRenderLayers.CHEST_ATLAS_TEXTURE);
		var pose=new Matrix4f(RenderSystem.getModelViewMatrix()).mul(context.matrixStack().peek().getPositionMatrix());
		long start=System.nanoTime();
		boolean hasChests=false,hasLines=false,hasHighlights=false;
		for (var batch:visible) {
			var origin=batch.section.origin;
			float x=(float)(eye.x-origin.getX()),y=(float)(eye.y-origin.getY()),z=(float)(eye.z-origin.getZ());
			if (!batch.ready) {
				if (System.nanoTime()-start>=BUILD_NANOS) continue;
				// Occlusion and lighting can read into a neighbor even if it is outside the frustum.
				neighbors(origin,b->{ if (!b.scanned) scan(b,clip); });
				bake(batch,blocks,chests,VertexSorter.byDistance(x,y,z));
				batch.sortedAt=eye;
			} else if (batch.sortedAt.squaredDistanceTo(eye)>=1 && System.nanoTime()-start<BUILD_NANOS) {
				var sorter=VertexSorter.byDistance(x,y,z);
				batch.blocks.resort(blocks,sorter);
				batch.chestMesh.resort(chests,sorter);
				batch.sortedAt=eye;
			}
			batch.pose.set(pose).translate(-x,-y,-z);
			hasChests|=!batch.chestMesh.empty();
			hasLines|=!batch.lines.empty();
			hasHighlights|=!batch.highlights.empty();
		}
		// Build near to far, draw translucent meshes far to near.
		drawLayer(blocks,b->b.blocks);
		if (hasChests) drawLayer(chests,b->b.chestMesh);
		if (hasHighlights) drawLayer(RenderLayer.getDebugSectionQuads(),b->b.highlights);
		if (hasLines) drawLayer(RenderLayer.getLines(),b->b.lines);
		var vertices=context.consumers();
		var matrices=context.matrixStack();
		for (var batch:visible) {
			if (batch.distance>28*28) break;
			if (!batch.ready || batch.kept.isEmpty()) continue;
			var lines=vertices.getBuffer(RenderLayer.getLines());
			for (var p:batch.kept) if (p.isWithinDistance(eye,12)) {
				double x=p.getX()-eye.x,y=p.getY()-eye.y,z=p.getZ()-eye.z;
				WorldRenderer.drawBox(matrices,lines,x-.008,y-.008,z-.008,x+1.008,y+1.008,z+1.008,
					(Blueprint.KEEP>>16&255)/255f,(Blueprint.KEEP>>8&255)/255f,(Blueprint.KEEP&255)/255f,.37f);
			}
		}
	}

	private void drawLayer(RenderLayer layer,Function<Batch,MapMesh> mesh) {
		MapMesh.batch(layer,()->{
			for (int i=visible.size()-1;i>=0;i--) {
				var b=visible.get(i);
				if (b.ready) mesh.apply(b).draw(b.pose);
			}
		});
	}

	private void neighbors(BlockPos origin,Consumer<Batch> visit) {
		for (int x=-16;x<=16;x+=16) for (int y=-16;y<=16;y+=16) for (int z=-16;z<=16;z+=16) {
			var b=batches.get(lookup.set(origin.getX()+x,origin.getY()+y,origin.getZ()+z));
			if (b!=null) visit.accept(b);
		}
	}

	private void updateRange(List<Blueprint.Section> sections,Clip clip) {
		nearby=sections;
		for (var batch:batches.values()) batch.wanted=false;
		for (var section:sections) {
			var p=section.origin;
			if (!clip.intersects(p) || !world.getChunkManager().isChunkLoaded(p.getX()>>4,p.getZ()>>4)) continue;
			var batch=batches.get(p);
			if (batch==null) {
				neighbors(p,b->b.ready=false);
				batch=new Batch(section);
				batches.put(p,batch);
			}
			batch.wanted=true;
		}
		batches.values().removeIf(batch->{
			if (batch.wanted) return false;
			neighbors(batch.section.origin,b->b.ready=false);
			forget(batch);
			batch.release();
			return true;
		});
	}

	void invalidate(ChunkPos chunk) {
		nearby=null;
		if (batches.isEmpty()) return;
		for (var b:batches.values()) {
			var p=b.section.origin;
			if (Math.abs((p.getX()>>4)-chunk.x)<=1 && Math.abs((p.getZ()>>4)-chunk.z)<=1)
				b.scanned=b.ready=false;
		}
	}

	// Include the one-block halo used by face culling and ambient occlusion. Coalesce repeated
	// block updates during a tick instead of deleting and re-uploading a mesh for each one.
	void invalidate(BlockPos p) {
		if (batches.isEmpty()) return;
		for (int x=(p.getX()-1)&~15;x<=p.getX()+1;x+=16)
			for (int y=(p.getY()-1)&~15;y<=p.getY()+1;y+=16)
				for (int z=(p.getZ()-1)&~15;z<=p.getZ()+1;z+=16) {
					var batch=batches.get(lookup.set(x,y,z));
					if (batch!=null) batch.scanned=batch.ready=false;
				}
	}

	private void forget(Batch b) {
		for (var cell:b.section.cells) models.remove(cell.pos().asLong());
		conflicts.removeAll(b.warnings);
		b.warnings.clear();
		b.chests.clear();
		b.kept.clear();
		b.frames.clear();
	}

	private void scan(Batch b,Clip clip) {
		forget(b);
		var origin=b.section.origin;
		for (var cell:b.section.cells) {
			var p=cell.pos();
			long key=p.asLong();
			if (!clip.contains(p) || !repair && view.unknown().contains(key)) continue;
			var actual=world.getBlockState(p);
			var target=cell.state();
			if (removal) {
				if (actual==target && !actual.isAir()) frame(b,p,ToolScreen.RED);
				continue;
			}
			int color=color(cell,actual);
			if (color==Blueprint.KEEP) {
				b.kept.add(p);
				continue;
			}
			if (color==Blueprint.EMPTY) {
				if (clearance) frame(b,p,color);
				continue;
			}
			if (!repair && (done.contains(p) || view.keep().contains(key)) && !view.blocked().contains(key)) {
				if (Construction.stable(view.plan(),cell,actual)) continue;
				color=CONFLICT;
			}
			if (color==CONFLICT) {
				conflicts.add(key);
				b.warnings.add(key);
				frame(b,p,color);
			}
			if (target.isAir()) continue;
			if (target.getBlock() instanceof AbstractChestBlock<?>) b.chests.add(cell);
			else if (target.getRenderType()==BlockRenderType.MODEL) models.put(key,cell);
			else for (var box:target.getOutlineShape(world,p).getBoundingBoxes())
				b.frames.add(new Frame(box.offset(p.subtract(origin)),color));
		}
		b.scanned=true;
	}

	private static void frame(Batch b,BlockPos p,int color) {
		b.frames.add(new Frame(new Box(p.subtract(b.section.origin)).expand(.008),color));
	}

	private static void outline(MatrixStack matrices,VertexConsumer lines,Box box,int c) {
		WorldRenderer.drawBox(matrices,lines,box,(c>>16&255)/255f,(c>>8&255)/255f,(c&255)/255f,
			c==CONFLICT || c==ToolScreen.RED?.93f:.37f);
	}

	private void bake(Batch b,RenderLayer blocks,RenderLayer chests,VertexSorter sorter) {
		var matrices=new MatrixStack();
		var origin=b.section.origin;
		try {
			b.bytes=b.blocks.build(blocks,sorter,out->{
				tint.destination=out;
				for (var cell:b.section.cells) if (models.get(cell.pos().asLong())==cell)
					model(matrices,cell,origin,false);
			});
			b.bytes+=b.chestMesh.build(chests,sorter,out->{
				tint.destination=out;
				for (var cell:b.chests) model(matrices,cell,origin,true);
			});
			b.bytes+=b.lines.build(RenderLayer.getLines(),out->{
				for (var frame:b.frames) outline(matrices,out,frame.box,frame.color);
			});
			b.bytes+=b.highlights.build(RenderLayer.getDebugSectionQuads(),out->highlight(out,origin,b.warnings,conflicts));
			b.ready=true;
		} finally {
			tint.destination=null;
		}
	}

	@Override public void close() {
		if (world==null) return;
		for (var b:batches.values()) b.release();
		batches.clear();
		visible.clear();
		models.clear();
		conflicts.clear();
		nearby=null;
		done=null;
		view=null;
		world=null;
		projected=null;
		slice=null;
	}

	// A solid obstruction may hide the model. Cache the exposed shell slightly outside
	// the real block. The section quad layer culls back faces as the camera moves.
	static void highlight(VertexConsumer fill,BlockPos origin,LongSet visible,LongSet conflicts) {
		if (visible.isEmpty()) return;
		float[] bounds=new float[6];
		for (var it=visible.iterator();it.hasNext();) {
			long key=it.nextLong();
			float x=BlockPos.unpackLongX(key)-origin.getX();
			float y=BlockPos.unpackLongY(key)-origin.getY();
			float z=BlockPos.unpackLongZ(key)-origin.getZ();
			bounds[Direction.WEST.getId()]=x-.004f;
			bounds[Direction.EAST.getId()]=x+1.004f;
			bounds[Direction.DOWN.getId()]=y-.004f;
			bounds[Direction.UP.getId()]=y+1.004f;
			bounds[Direction.NORTH.getId()]=z-.004f;
			bounds[Direction.SOUTH.getId()]=z+1.004f;
			for (var side:SIDES) {
				if (conflicts.contains(BlockPos.offset(key,side))) continue;
				var face=CubeFace.getFace(side);
				for (int i=0;i<4;i++) {
					var corner=face.getCorner(i);
					fill.vertex(bounds[corner.xSide],bounds[corner.ySide],bounds[corner.zSide])
						.color(255,223,37,90).next();
				}
			}
		}
	}

	private void model(MatrixStack matrices,Cell cell,BlockPos origin,boolean chest) {
		var state=cell.state();
		var p=cell.pos();
		boolean conflict=conflicts.contains(p.asLong());
		tint.color=conflict?CONFLICT:cell.derived()?Blueprint.AUTO:ToolScreen.TEAL;
		var manager=MinecraftClient.getInstance().getBlockRenderManager();
		matrices.push();
		try {
			matrices.translate(p.getX()-origin.getX(),p.getY()-origin.getY(),p.getZ()-origin.getZ());
			if (conflict) {
				matrices.translate(-.001,0,-.001);
				matrices.scale(1.002f,1.002f,1.002f);
			}
			if (!chest) {
				manager.renderBlock(state,p,projected,matrices,tint,true,random);
				return;
			}
			if (state.contains(Properties.HORIZONTAL_FACING)) {
				matrices.translate(.5,0,.5);
				matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(180-state.get(Properties.HORIZONTAL_FACING).asRotation()));
				matrices.translate(-.5,0,-.5);
			}
			manager.renderBlockAsEntity(state,matrices,ignored->tint,
				LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
		} finally {
			matrices.pop();
		}
	}

	// Apply opacity only to this projection. Never change global render state or the world.
	private static final class Tint implements VertexConsumer {
		private VertexConsumer destination;
		private int color;
		@Override public VertexConsumer vertex(double x,double y,double z) { destination.vertex(x,y,z); return this; }
		@Override public VertexConsumer texture(float u,float v) { destination.texture(u,v); return this; }
		@Override public VertexConsumer overlay(int u,int v) { destination.overlay(u,v); return this; }
		@Override public VertexConsumer light(int u,int v) { destination.light(u,v); return this; }
		@Override public VertexConsumer normal(float x,float y,float z) { destination.normal(x,y,z); return this; }
		@Override public void next() { destination.next(); }
		@Override public VertexConsumer color(int r,int g,int b,int a) {
			destination.color((r*3+(color>>16&255))/4,(g*3+(color>>8&255))/4,(b*3+(color&255))/4,a*2/5);
			return this;
		}
		@Override public void fixedColor(int r,int g,int b,int a) { destination.fixedColor(r,g,b,a*2/5); }
		@Override public void unfixColor() { destination.unfixColor(); }
	}
}
