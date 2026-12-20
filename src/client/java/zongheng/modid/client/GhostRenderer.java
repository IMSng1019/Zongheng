package zongheng.modid.client;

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
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.random.Random;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.View;
import zongheng.modid.server.Construction;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Collect the whole visible projection before asking Minecraft to cull model faces. */
final class GhostRenderer {
	static final int CONFLICT=0xffffdf25;
	private static final Direction[] SIDES=Direction.values();
	private final Long2ObjectOpenHashMap<Cell> models=new Long2ObjectOpenHashMap<>();
	private final LongOpenHashSet conflicts=new LongOpenHashSet();
	private final List<Cell> chests=new ArrayList<>();
	private final List<Box> frames=new ArrayList<>();
	private final List<Integer> colors=new ArrayList<>();
	private final Random random=Random.createLocal();
	private final Tint tint=new Tint();

	static int color(Cell cell,BlockState actual) {
		var target=cell.state();
		if (actual==target) return target.isAir()?Blueprint.EMPTY:Blueprint.KEEP;
		if (!actual.isAir() && !(cell.pier() && !target.isAir() && actual.isOf(Blocks.WATER))) return CONFLICT;
		if (target.isAir()) return Blueprint.EMPTY;
		return cell.derived()?Blueprint.AUTO:ToolScreen.TEAL;
	}

	void draw(WorldRenderContext context,View view,List<Blueprint.Section> sections,boolean clearance,Clip clip,Set<BlockPos> done,
			boolean repair,boolean removal) {
		var world=context.world();
		var eye=context.camera().getPos();
		var frustum=context.frustum();
		models.clear();
		conflicts.clear();
		chests.clear();
		frames.clear();
		colors.clear();
		for (var section:sections) {
			var origin=section.origin;
			if (!clip.intersects(origin) || !world.getChunkManager().isChunkLoaded(origin.getX()>>4,origin.getZ()>>4)) continue;
			if (frustum!=null && !frustum.isVisible(new Box(origin).stretch(15,15,15).expand(.15))) continue;
			for (var cell:section.cells) {
				var p=cell.pos();
				long key=p.asLong();
				if (!clip.contains(p) || !repair && view.unknown().contains(key)) continue;
				if (frustum!=null && !frustum.isVisible(new Box(p).expand(.15))) continue;
				var actual=world.getBlockState(p);
				var target=cell.state();
				if (removal) {
					if (actual==target && !actual.isAir()) frame(p,eye,ToolScreen.RED);
					continue;
				}
				int color=color(cell,actual);
				if (color==Blueprint.KEEP) {
					if (p.isWithinDistance(eye,12)) frame(p,eye,color);
					continue;
				}
				if (color==Blueprint.EMPTY) {
					if (clearance) frame(p,eye,color);
					continue;
				}
				if (!repair && (done.contains(p) || view.keep().contains(key)) && !view.blocked().contains(key)) {
					if (Construction.stable(view.plan(),cell,actual)) continue;
					color=CONFLICT;
				}
				if (color==CONFLICT) {
					conflicts.add(key);
					frame(p,eye,color);
				}
				if (target.isAir()) continue;
				if (target.getBlock() instanceof AbstractChestBlock<?>) chests.add(cell);
				else if (target.getRenderType()==BlockRenderType.MODEL) models.put(key,cell);
				else {
					for (var box:target.getOutlineShape(world,p).getBoundingBoxes()) {
						frames.add(box.offset(p.getX()-eye.x,p.getY()-eye.y,p.getZ()-eye.z));
						colors.add(color);
					}
				}
			}
		}

		var matrices=context.matrixStack();
		var vertices=context.consumers();
		var projected=new GhostView(world,models);
		try {
			if (!models.isEmpty()) {
				tint.destination=vertices.getBuffer(RenderLayer.getEntityTranslucentCull(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE));
				for (var cell:models.values()) model(matrices,projected,cell,eye,false);
			}
			if (!chests.isEmpty()) {
				tint.destination=vertices.getBuffer(RenderLayer.getEntityTranslucentCull(TexturedRenderLayers.CHEST_ATLAS_TEXTURE));
				for (var cell:chests) model(matrices,projected,cell,eye,true);
			}
		} finally {
			tint.destination=null;
		}
		if (!conflicts.isEmpty()) highlight(matrices,vertices.getBuffer(RenderLayer.getDebugQuads()),eye,conflicts);
		if (!frames.isEmpty()) {
			var lines=vertices.getBuffer(RenderLayer.getLines());
			for (int i=0;i<frames.size();i++) {
				int c=colors.get(i);
				WorldRenderer.drawBox(matrices,lines,frames.get(i),(c>>16&255)/255f,(c>>8&255)/255f,(c&255)/255f,
					c==CONFLICT || c==ToolScreen.RED?.93f:.37f);
			}
		}
	}

	// A solid obstruction may hide the model. Tint just the exposed, camera-facing
	// sides of the warning volume, slightly outside the real block to avoid flicker.
	static void highlight(MatrixStack matrices,VertexConsumer fill,Vec3d eye,LongSet conflicts) {
		var matrix=matrices.peek().getPositionMatrix();
		float[] bounds=new float[6];
		for (var it=conflicts.iterator();it.hasNext();) {
			long key=it.nextLong();
			float x=(float)(BlockPos.unpackLongX(key)-eye.x);
			float y=(float)(BlockPos.unpackLongY(key)-eye.y);
			float z=(float)(BlockPos.unpackLongZ(key)-eye.z);
			bounds[Direction.WEST.getId()]=x-.004f;
			bounds[Direction.EAST.getId()]=x+1.004f;
			bounds[Direction.DOWN.getId()]=y-.004f;
			bounds[Direction.UP.getId()]=y+1.004f;
			bounds[Direction.NORTH.getId()]=z-.004f;
			bounds[Direction.SOUTH.getId()]=z+1.004f;
			for (var side:SIDES) {
				if (bounds[side.getId()]*side.getDirection().offset()>=0 || conflicts.contains(BlockPos.offset(key,side))) continue;
				var face=CubeFace.getFace(side);
				for (int i=0;i<4;i++) {
					var corner=face.getCorner(i);
					fill.vertex(matrix,bounds[corner.xSide],bounds[corner.ySide],bounds[corner.zSide])
						.color(255,223,37,90).next();
				}
			}
		}
	}

	private void frame(BlockPos p,Vec3d eye,int color) {
		frames.add(new Box(p).offset(-eye.x,-eye.y,-eye.z).expand(.008));
		colors.add(color);
	}

	private void model(MatrixStack matrices,GhostView projected,Cell cell,Vec3d eye,boolean chest) {
		var state=cell.state();
		var p=cell.pos();
		boolean conflict=conflicts.contains(p.asLong());
		tint.color=conflict?CONFLICT:cell.derived()?Blueprint.AUTO:ToolScreen.TEAL;
		var manager=MinecraftClient.getInstance().getBlockRenderManager();
		matrices.push();
		try {
			matrices.translate(p.getX()-eye.x,p.getY()-eye.y,p.getZ()-eye.z);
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
