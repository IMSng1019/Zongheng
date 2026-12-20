package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import zongheng.modid.Model.View;
import zongheng.modid.plan.RouteSimulation;

import java.util.List;
import static zongheng.modid.client.ToolScreen.*;

/** A separate viewport over the approved or preview plan. Never moves the actual player or camera. */
final class RidePreview extends Screen {
	private final Editor parent;
	private final View view;
	private final Blueprint model;
	private final List<BlockPos> centers;
	private final int first;
	private final double eyeHeight;
	private double distance, yaw, pitch=.23;
	private boolean play, scrub;
	private int direction=1;
	private int last;
	private RouteSimulation.Run run;
	private double speed=.3;

	RidePreview(Editor parent,View view,Blueprint model,int start) {
		super(Text.literal("第一人称 · 沿线预览"));
		this.parent=parent;
		this.view=view;
		this.model=model;
		var path=view.plan().centers();
		int begin=0,end=path.size();
		for (int split:view.info().draft().centerBreaks()) {
			if (split<=start) begin=Math.max(begin,split);
			else end=Math.min(end,split);
		}
		this.centers=path.subList(begin,end);
		this.first=begin;
		last=centers.size()-1;
		distance=MathHelper.clamp(start-begin,0,last);
		eyeHeight=view.info().draft().width()==0 ? 1.65 : 2.45;
	}

	RidePreview simulation() {
		setSimulation(true);
		return this;
	}

	private int current() {
		return MathHelper.clamp((int)Math.round(distance),0,last);
	}

	private void setSimulation(boolean enabled) {
		int center=run==null?first+current():run.steps().get(current()).center();
		run=enabled?RouteSimulation.trace(view.info().draft(),view.plan(),center,direction):null;
		last=(enabled?run.steps().size():centers.size())-1;
		distance=enabled?run.nearest(center):center-first;
		speed=.3;
		play=false;
	}

	private void reverse() {
		direction=-direction;
		yaw=0;
		if (run!=null) setSimulation(true);
	}

	private void nextWarning() {
		if (run==null || run.warnings().isEmpty()) return;
		play=false;
		int i=current();
		distance=direction>0
			?run.warnings().stream().filter(n->n>i).findFirst().orElse(run.warnings().get(0))
			:run.warnings().stream().filter(n->n<i).reduce((a,b)->b).orElse(run.warnings().get(run.warnings().size()-1));
	}

	@Override public boolean shouldPause() { return false; }

	@Override public void close() { client.setScreen(parent); }

	@Override public void tick() {
		if (client.world==null || !parent.dimension.equals(client.world.getRegistryKey().getValue().toString())) {
			client.setScreen(null);
			return;
		}
		if (!play) return;
		if (run!=null) {
			speed=run.speed(current(),direction,speed);
			if (speed<.01) { play=false; return; }
		}
		move(speed*direction);
	}

	private void move(double step) {
		distance=MathHelper.clamp(distance+step,0,last);
		if (distance<=0 || distance>=last) play=false;
	}

	private Vec3d point(double n) {
		double position=MathHelper.clamp(n,0,last);
		int i=Math.min(last-1,(int)position);
		return position(i).lerp(position(i+1),position-i);
	}

	private Vec3d position(int i) {
		if (run==null) return Vec3d.ofBottomCenter(centers.get(i));
		var step=run.steps().get(i);
		var p=Vec3d.ofBottomCenter(step.tile()).add(0,step.elevation()-step.tile().getY(),0);
		if (step.curve() && i>0 && i<last) {
			var before=run.steps().get(i-1).tile().subtract(step.tile());
			var after=run.steps().get(i+1).tile().subtract(step.tile());
			p=p.add((before.getX()+after.getX())*.25,0,(before.getZ()+after.getZ())*.25);
		}
		return p;
	}

	@Override
	public void render(DrawContext g,int mx,int my,float delta) {
		g.fill(0,0,width,height,INK);
		g.fillGradient(0,HEADER,width,height-36,0xff275468,0xff101920);
		g.draw();
		double n=distance+(play?direction*speed*delta:0);
		Vec3d eye=point(n).add(0,eyeHeight,0);
		Vec3d facing=point(n+direction*2).subtract(point(n-direction*2));
		renderModels(g,eye,Math.atan2(facing.x,-facing.z)+yaw);
		String title="第一人称 · 方案预览";
		var tile=centers.get(Math.min(current(),centers.size()-1));
		if (run!=null) {
			var step=run.steps().get(current());
			tile=step.tile();
			var next=run.steps().get(MathHelper.clamp(current()+direction,0,last));
			var previous=run.steps().get(MathHelper.clamp(current()-direction,0,last));
			String type=step.controlled()?"受控区":step.curve()?"转弯":
				next.elevation()>previous.elevation()?"上坡":next.elevation()<previous.elevation()?"下坡":
				run.ice()?"冰面":step.drive()?"动力轨":"滑行";
			title=(run.ice()?"试船":"试车")+" · "+type+" · "+(play?Math.round(speed*200)/10.0+" 格/秒":"暂停");
			String status=step.warning().isEmpty()
				?speed<.01?"预计失速 · 空格重新起步":"静态估算 · "+run.warnings().size()+" 处警示 · 红石时序需实测"
				:step.warning()+" · "+tile.toShortString();
			g.fill(0,HEADER,width,HEADER+16,0xd8101719);
			g.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(status,width-14),7,HEADER+4,step.warning().isEmpty()?GOLD:RED);
		}
		String pos=current()+" / "+last+" 格 · "+tile.toShortString();
		int right=width-textRenderer.getWidth(pos)-7;
		g.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(title,Math.max(0,right-12)),7,8,TEAL);
		g.drawTextWithShadow(textRenderer,pos,right,8,WHITE);
		g.fill(10,height-30,width-10,height-26,PANEL);
		int progress=10+(int)((width-20)*distance/last);
		g.fill(10,height-30,progress,height-26,TEAL);
		if (run!=null) {
			int old=-1;
			for (int i:run.warnings()) {
				int x=10+(width-20)*i/last;
				if (x!=old) g.fill(x-1,height-32,x+1,height-24,RED);
				old=x;
			}
		}
		g.fill(progress-2,height-33,progress+2,height-23,GOLD);
		String hint="Esc 返回 · 空格"+(play?"暂停":"播放")+" · R 换向 · T "+(run==null?"模拟试车":"普通预览 · N 定位警示")+" · 滚轮前进后退 · 拖动视角或进度";
		g.drawCenteredTextWithShadow(textRenderer,textRenderer.trimToWidth(hint,width-10),width/2,height-14,MUTED);
	}

	private void renderModels(DrawContext g,Vec3d eye,double angle) {
		var stack=RenderSystem.getModelViewStack();
		var projection=RenderSystem.getProjectionMatrix();
		var sorter=RenderSystem.getVertexSorting();
		var matrices=new MatrixStack();
		matrices.multiply(RotationAxis.POSITIVE_X.rotation((float)pitch));
		matrices.multiply(RotationAxis.POSITIVE_Y.rotation((float)angle));
		var blocks=client.getBlockRenderManager();
		g.enableScissor(0,HEADER,width,height-36);
		stack.push();
		try {
			stack.loadIdentity();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.setProjectionMatrix(new Matrix4f().perspective((float)Math.toRadians(72),(float)width/height,.08f,56),VertexSorter.BY_DISTANCE);
			RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT,false);
			for (var section:model.nearby(eye,3)) for (var cell:section.cells) {
				var p=cell.pos();
				if (cell.state().isAir() || !p.isWithinDistance(eye,48)) continue;
				matrices.push();
				matrices.translate(p.getX()-eye.x,p.getY()-eye.y,p.getZ()-eye.z);
				blocks.renderBlockAsEntity(cell.state(),matrices,g.getVertexConsumers(),
					LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
				matrices.pop();
			}
			g.draw();
		} finally {
			stack.pop();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.setProjectionMatrix(projection,sorter);
			g.disableScissor();
		}
	}

	@Override public boolean mouseScrolled(double x,double y,double h,double v) {
		play=false;
		move(direction*v*(hasShiftDown()?10:1));
		return true;
	}

	private void seek(double x) {
		play=false;
		distance=MathHelper.clamp((x-10)/(width-20),0,1)*last;
	}

	@Override public boolean mouseClicked(double x,double y,int button) {
		scrub=y>=height-36;
		if (scrub) seek(x);
		return true;
	}

	@Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
		if (scrub) seek(x);
		else {
			yaw+=dx*.01;
			pitch=MathHelper.clamp(pitch+dy*.01,-1.45,1.45);
		}
		return true;
	}

	@Override public boolean keyPressed(int key,int scan,int mods) {
		switch(key) {
			case GLFW.GLFW_KEY_SPACE -> {
				if (!play && (direction>0 && distance>=last || direction<0 && distance<=0)) reverse();
				if (!play && speed<.01) speed=.3;
				play=!play;
			}
			case GLFW.GLFW_KEY_R -> reverse();
			case GLFW.GLFW_KEY_T -> setSimulation(run==null);
			case GLFW.GLFW_KEY_N -> nextWarning();
			case GLFW.GLFW_KEY_HOME -> { play=false; distance=0; }
			case GLFW.GLFW_KEY_END -> { play=false; distance=last; }
			case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_W -> move(direction);
			case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_S -> move(-direction);
			default -> { return super.keyPressed(key,scan,mods); }
		}
		return true;
	}
}
