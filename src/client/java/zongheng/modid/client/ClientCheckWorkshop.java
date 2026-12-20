package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.Issue;
import zongheng.modid.Zongheng;
import zongheng.modid.template.Templates;

import java.nio.file.Files;
import java.util.*;

/** End-to-end pointer check in the development client, never included in the release. */
final class ClientCheckWorkshop {
	private int stage, delay, age;
	private Workshop screen;
	private MapCamera.State beforePan;

	boolean tick(MinecraftClient mc, Editor editor) throws Exception {
		if (++age > 450) throw new IllegalStateException("工坊测试超时，步骤 "+stage);
		if (delay-- > 0) return false;
		if (stage > 0 && mc.currentScreen != screen) throw new IllegalStateException("工坊未打开");
		switch (stage) {
			case 0 -> {
				var set = new ArrayList<>(Templates.defaults());
				if (set.size()!=31) throw new IllegalStateException("内置模板数量不符");
				set.sort(Comparator.comparingInt(t -> t.name().equals("直线") ? 0 : 1));
				screen = new Workshop(editor, "纵横原版", Map.of(), List.of(), false, List.copyOf(set));
				mc.setScreen(screen);
			}
			case 1 -> {
				var camera = screen.camera();
				BlockPos log = new BlockPos(1,0,6);
				int x = camera.px(log), y = camera.py(log);
				var prior = camera.view(Integer.MAX_VALUE);
				screen.mouseClicked(x,y,0);
				screen.mouseDragged(x+30,y+10,0,30,10);
				screen.mouseReleased(x+30,y+10,0);
				if (prior.equals(camera.view(Integer.MAX_VALUE)) || screen.selectedBlock()!=null)
					throw new IllegalStateException("工坊旋转未生效或拖动误选");
				click(166,ToolScreen.HEADER+12);
				beforePan=camera.snapshot();
				screen.keyPressed(GLFW.GLFW_KEY_A,0,0);
			}
			case 2 -> {
				screen.keyReleased(GLFW.GLFW_KEY_A,0,0);
				var camera = screen.camera();
				if (camera.sx(beforePan.x(),beforePan.z())<=camera.sx(camera.x,camera.z) || camera.y!=beforePan.y())
					throw new IllegalStateException("工坊 A 键未向左平移或改变了网格高度");
				camera.restore(beforePan);
				if (camera.detailDistance!=4) throw new IllegalStateException("工坊精细距离没有切换到 4 倍");
				BlockPos log = new BlockPos(1,0,6);
				click(camera.px(log),camera.py(log));
				if (screen.selectedBlock()==null) throw new IllegalStateException("单击未选中方块");
				Zongheng.LOGGER.info("工坊测试 · 左拖旋转未误选，随后射线单击选中 {}",screen.selectedBlock().toShortString());
				// Second pair in the read-only toolbar, right-hand button, 90 degree corner.
				click(screen.mapW + screen.sideW*3/4, ToolScreen.HEADER+32);
			}
			case 3 -> {
				if (screen.preview()==null) return false;
				var plan=screen.preview();
				if (plan.issues().stream().anyMatch(Issue::blocking) || plan.cells().stream().noneMatch(c->c.source().contains("直角弯")))
					throw new IllegalStateException("工坊转角试拼错误 "+plan.issues());
				Zongheng.LOGGER.info("工坊测试 · 真实规划器转角试拼通过，共 {} 格",plan.cells().size());
			}
			case 4 -> {
				var path=mc.runDirectory.toPath().resolve("screenshots");
				Files.createDirectories(path);
				try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
					image.writeTo(path.resolve("zongheng-workshop.png"));
				}
				click(screen.mapW+12,ToolScreen.HEADER+12);
				if (screen.preview()!=null) throw new IllegalStateException("未能返回单件校正");
				screen.close();
				if (mc.currentScreen!=editor) throw new IllegalStateException("未能返回编辑器");
				return true;
			}
		}
		stage++;
		delay=6;
		return false;
	}

	private void click(int x,int y) {
		screen.mouseClicked(x,y,0);
		screen.mouseReleased(x,y,0);
	}
}
