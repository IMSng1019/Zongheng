package zongheng.modid.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.AbstractChestBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.View;

import java.util.ArrayList;
import java.util.List;

/** Baked block models on a translucent atlas, with separate outlines for local discrepancies. */
final class GhostRenderer {
	private final List<List<Cell>> distanceBands=new ArrayList<>();
	private final List<Box> frames=new ArrayList<>();
	private final List<Integer> colors=new ArrayList<>();
	private final Tint tint=new Tint();
	GhostRenderer() {
		for(int i=0;i<39;i++) distanceBands.add(new ArrayList<>());
	}

	void draw(WorldRenderContext context,View view,List<List<Cell>> groups,boolean clearance,Clip clip,java.util.Set<BlockPos> done,
			boolean repair,boolean removal) {
		var world=context.world();
		var eye=context.camera().getPos();
		for(var band:distanceBands) band.clear();
		frames.clear();
		colors.clear();
		for (List<Cell> group:groups) {
			for (Cell cell:group) {
				var p=cell.pos();
				if (!clip.contains(p) || !p.isWithinDistance(eye,48) || !repair && view.unknown().contains(p.asLong())) continue;
				if (!world.getChunkManager().isChunkLoaded(p.getX()>>4,p.getZ()>>4)) continue;
				if (context.frustum()!=null && !context.frustum().isVisible(new Box(p).expand(.15))) continue;
				double x=p.getX()+.5-eye.x,y=p.getY()+.5-eye.y,z=p.getZ()+.5-eye.z;
				int band=view.blocked().contains(p.asLong())?0:1+(int)((x*x+y*y+z*z)/64);
				distanceBands.get(Math.min(band,38)).add(cell);
			}
		}
		// Quantized distance buckets avoid re-sorting thousands of projected blocks by floating depth.
		var matrices=context.matrixStack();
		var vertices=context.consumers();
		int remaining=3200;
		render: for (var band:distanceBands) for (Cell cell:band) {
			var p=cell.pos();
			var target=cell.state();
			var actual=world.getBlockState(p);
			if (removal) {
				if (actual==target && !actual.isAir()) {
					frames.add(new Box(p).offset(-eye.x,-eye.y,-eye.z).expand(.008));
					colors.add(ToolScreen.RED);
					if (--remaining==0) break render;
				}
				continue;
			}
			if(!repair && (done.contains(p) || view.keep().contains(p.asLong())) && actual!=target && !view.blocked().contains(p.asLong())) {
				if(zongheng.modid.server.Construction.stable(view.plan(),cell,actual)) continue;
				frames.add(new Box(p).offset(-eye.x,-eye.y,-eye.z).expand(.008));
				colors.add(ToolScreen.GOLD);
				if (--remaining==0) break render;
				continue;
			}
			if (target.isAir() && actual.isAir() && !clearance) continue;
			boolean obstacle=actual!=target && !actual.isAir() && !(cell.pier() && actual.isOf(Blocks.WATER));
			if (obstacle || target.isAir() || actual==target) {
				if (actual==target && !target.isAir() && !p.isWithinDistance(eye,12)) continue;
				frames.add(new Box(p).offset(-eye.x,-eye.y,-eye.z).expand(obstacle?.008:-.006));
				colors.add(obstacle?ToolScreen.RED:target.isAir()?Blueprint.EMPTY:Blueprint.KEEP);
			}
			if (!target.isAir() && actual!=target) {
				int color=obstacle?ToolScreen.RED:cell.derived()?Blueprint.AUTO:ToolScreen.TEAL;
				model(matrices,vertices,target,p,eye,color);
			}
			if (--remaining==0) break render;
		}
		if (!frames.isEmpty()) {
			var lines=vertices.getBuffer(RenderLayer.getLines());
			for (int i=0;i<frames.size();i++) {
				int c=colors.get(i);
				WorldRenderer.drawBox(matrices,lines,frames.get(i),(c>>16&255)/255f,(c>>8&255)/255f,(c&255)/255f,
					c==ToolScreen.RED?.93f:.37f);
			}
		}
	}

	private void model(MatrixStack matrices,VertexConsumerProvider vertices,BlockState state,BlockPos p,Vec3d eye,int color) {
		boolean chest=state.getBlock() instanceof AbstractChestBlock<?>;
		if (state.getRenderType()!=BlockRenderType.MODEL && !chest) {
			// Non-baked renderers need their own block entity. Preserve directional outline geometry.
			var shape=state.getOutlineShape(MinecraftClient.getInstance().world,p);
			for (Box box:shape.getBoundingBoxes()) {
				frames.add(box.offset(p.getX()-eye.x,p.getY()-eye.y,p.getZ()-eye.z));
				colors.add(color);
			}
			return;
		}
		matrices.push();
		try {
			matrices.translate(p.getX()-eye.x,p.getY()-eye.y,p.getZ()-eye.z);
			if (chest && state.contains(Properties.HORIZONTAL_FACING)) {
				matrices.translate(.5,0,.5);
				matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(180-state.get(Properties.HORIZONTAL_FACING).asRotation()));
				matrices.translate(-.5,0,-.5);
			}
			var atlas=chest?TexturedRenderLayers.CHEST_ATLAS_TEXTURE:SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE;
			tint.destination=vertices.getBuffer(RenderLayer.getEntityTranslucentCull(atlas));
			tint.color=color;
			MinecraftClient.getInstance().getBlockRenderManager().renderBlockAsEntity(state,matrices,ignored->tint,
				LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
		} finally {
			matrices.pop();
			tint.destination=null;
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
