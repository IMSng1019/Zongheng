package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import zongheng.modid.Model.*;
import static zongheng.modid.Model.Action.*;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.world.*;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.WorldPresets;
import net.minecraft.world.level.LevelInfo;
import zongheng.modid.Zongheng;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.function.Function;

/** Explicitly enabled development-only integrated client smoke test. Uses a fresh world for every run. */
final class ClientCheck implements net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.EndTick {
	private final Function<MinecraftClient,Editor> open;
	private Editor editor;
	private int step, wait, age;
	private String world;
	private BlockPos barrier,surfaceWall;
	private BlockPos breakAt;
	private net.minecraft.block.BlockState original;
	private ChestMinecartEntity eastbound, northbound;
	private boolean passedEast, passedNorth, mapChecked, assigned;
	private int rideTicks;
	private java.util.concurrent.CompletableFuture<Void> fixture;
	private zongheng.modid.server.ClientCheckAtp strict;
	private final ClientCheckWorkshop workshop=new ClientCheckWorkshop();
	private ClientCheckShortcuts shortcuts;
	private ClientCheckProjection projection;
	private Draft baseline,changed;
	private MapCamera.State beforePan;

	ClientCheck(Function<MinecraftClient,Editor> open) {
		this.open=open;
		if (Boolean.parseBoolean(System.getenv("ZONGHENG_PROJECTION_CHECK"))) ClientCheckProjection.startTimer();
	}

	@Override
	public void onEndTick(MinecraftClient mc) {
		if (step<0) return;
		if (editor!=null) mc.getToastManager().clear(); // Keep the first-run tutorial off test screenshots.
		try {
			if (++age>3600) throw new IllegalStateException("client check timed out at stage "+step);
			if (wait-- > 0 || mc.getOverlay()!=null) return;
			switch (step) {
				case 0 -> {
					if (!(mc.currentScreen instanceof TitleScreen)) return;
					step=1;
					String name=world="Zongheng-check-"+UUID.randomUUID();
					Zongheng.LOGGER.info("纵横客户端测试 · 创建独立世界 {}",name);
					var info=new LevelInfo(name, GameMode.SURVIVAL,false,Difficulty.PEACEFUL,true,new GameRules(),DataConfiguration.SAFE_MODE);
					mc.createIntegratedServerLoader().createAndStart(name,info,new GeneratorOptions(20261217,false,false),
						registries -> registries.get(RegistryKeys.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).createDimensionsRegistryHolder(),
						mc.currentScreen);
				}
				case 1 -> {
					if (mc.world==null || mc.player==null || mc.currentScreen!=null || mc.player.age<30) return;
					if (Boolean.parseBoolean(System.getenv("ZONGHENG_RENDER_BENCH"))) {
						mc.setScreen(new ClientCheckRender());
						step=201;
						return;
					}
					if (Boolean.getBoolean("zongheng.test.strict")) {
						strict = new zongheng.modid.server.ClientCheckAtp();
						step = 100;
						return;
					}
					if (Boolean.getBoolean("zongheng.test.shortcuts")) shortcuts = new ClientCheckShortcuts(mc);
					editor=open.apply(mc);
					step=2;
					wait=10;
				}
				case 2 -> {
					if (editor.lastReply()==null) return;
					if (Boolean.parseBoolean(System.getenv("ZONGHENG_PROJECTION_CHECK"))) {
						projection=new ClientCheckProjection(mc.player.getBlockPos());
						editor.applyDraft(projection.route());
						editor.send(PREVIEW);
						step=250;
						return;
					}
					if (shortcuts==null) {
						checkPen(mc.player.getBlockPos().up(2));
						step=210;
						wait=3;
					} else step=212;
				}
				case 210 -> {
					screenshot(mc,"editor-axes");
					var cam=(MapCamera)field("cam");
					var mid=mc.player.getBlockPos().up(2).north(7);
					editor.mouseClicked(cam.px(mid),cam.py(mid),1);
					editor.mouseReleased(cam.px(mid),cam.py(mid),1);
					if (editor.draft().points().size()!=7 || !editor.draft().points().get(3).pos().equals(mid))
						throw new IllegalStateException("右键中心线插点偏移 "+editor.draft().points());
					step=211;
					wait=2;
				}
				case 211 -> {
					screenshot(mc,"editor-insert");
					var cam=(MapCamera)field("cam");
					var mid=editor.draft().points().get(3).pos();
					click(cam.px(mid)+14,cam.py(mid)-25);
					if (!(boolean)field("branch")) throw new IllegalStateException("快捷菜单没有进入支线绘制");
					click(cam.px(mid.north(12)),cam.py(mid.north(12)));
					editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
					var route=editor.draft();
					if (!route.branched() || !route.points().get(7).pos().equals(mid) || !route.points().get(8).pos().equals(mid.north(12)))
						throw new IllegalStateException("分支接点错误 "+route);
					editor.send(PREVIEW);
					step=213;
					wait=5;
				}
				case 213 -> {
					if (editor.lastReply()==null) return;
					var cam=(MapCamera)field("cam");
					var result=editor.lastReply().view();
					var mid=editor.draft().points().get(3).pos();
					if (result==null || !result.info().draft().equals(editor.draft()) || result.plan().centers().size()!=86 ||
							!mid.equals(result.plan().centers().get(73)) || !result.plan().junctions().contains(mid))
						throw new IllegalStateException("分支预览错误 "+editor.lastReply().message());
					editor.keyPressed(GLFW.GLFW_KEY_O,0,0);
					step=214;
					wait=5;
				}
				case 214 -> {
					if (!field("panelMode").toString().equals("OBJECTS")) throw new IllegalStateException("对象树未打开");
					screenshot(mc,"editor-objects");
					editor.keyPressed(GLFW.GLFW_KEY_K,0,0);
					step=215;
					wait=4;
				}
				case 215 -> {
					if (!field("panelMode").toString().equals("MODELING")) throw new IllegalStateException("建模面板未打开");
					screenshot(mc,"editor-modeling");
					var cam=(MapCamera)field("cam");
					invoke("back");
					if (editor.draft().branched() || editor.draft().points().size()!=7) throw new IllegalStateException("支线撤销错误");
					Zongheng.LOGGER.info("纵横客户端测试 · 钢笔、折线吸附、横移、中心方块、取消、右键插点和新支线通过");
					editor.newProject();
					var at=mc.player.getBlockPos().up(2);
					var originalView=cam.snapshot();
					cam.focus(at);
					cam.zoom=4;
					cam.align(2,1);
					cam.finishTransition();
					editor.keyPressed(GLFW.GLFW_KEY_P,0,0);
					click(cam.px(at.west(10)),cam.py(at));
					click(cam.px(at.east(10)),cam.py(at.up(3)));
					editor.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
					if (editor.draft().points().size()!=2 || !editor.draft().points().get(1).pos().equals(at.east(10).up(3)))
						throw new IllegalStateException("正视图绘制坡道错位 "+editor.draft().points());
					editor.newProject();
					cam.restore(originalView);
					cam.orbit=false;
					step=212;
					wait=3;
				}
				case 212 -> {
					editor.locate(mc.player.getBlockPos().up(2));
					editor.mouseScrolled(editor.mapW/2.0,editor.height/2.0,0,-5.5);
					int cx=editor.mapW/2,cy=editor.height/2;
					click(cx-54,cy-30);
					click(cx+54,cy+30);
					step=3;
					wait=15;
				}
				case 3 -> {
					if (editor.scene==null) return;
					if (editor.scene.size()<30) {
						screenshot(mc,"error");
						throw new IllegalStateException("server returned too few blocks "+editor.lastReply().view().info().draft()
							+" "+editor.lastReply().view().plan().issues().stream().limit(4).toList());
					}
					Zongheng.LOGGER.info("纵横客户端测试 · 已收到服务端预览 {} 格",editor.scene.size());
					if (shortcuts != null) {
						editor.close();
						step = 200;
						return;
					}
					screenshot(mc,"plan");
					click(18+4*Math.min(47,(editor.mapW-12)/5),33);
					step=80;
					wait=4;
				}
				case 80 -> {
					var cam=(MapCamera)field("cam");
					var end=editor.draft().points().get(1).pos();
					if (cam.zoom<16 || !cam.ground(editor.mapW/2,ToolScreen.HEADER+editor.mapH/2,end.getY()).equals(end))
						throw new IllegalStateException("逐格视图未对准选中点");
					var points=editor.draft().points();
					var at=RouteCanvas.bend(points.get(0),points.get(1),false).south(2);
					cam.focus(at);
					editor.mouseClicked(cam.px(at.east()),cam.py(at),2);
					editor.mouseReleased(cam.px(at.east()),cam.py(at),2);
					var marker=(BlockPos)field("marker");
					if (marker==null || !marker.equals(at.east())) throw new IllegalStateException("中键选格偏移 "+marker);
					wait=4;
					step++;
				}
				case 81 -> {
					screenshot(mc,"blocks");
					click(18+3*Math.min(47,(editor.mapW-12)/5),33);
					step++;
					wait=4;
				}
				case 82 -> {
					screenshot(mc,"cells");
					click(15,33);
					wait=4;
					step++;
				}
				case 83 -> {
					screenshot(mc,"cells-3d");
					click(18+3*Math.min(47,(editor.mapW-12)/5),33);
					beforePan=((MapCamera)field("cam")).snapshot();
					editor.keyPressed(GLFW.GLFW_KEY_W,0,0);
					editor.keyPressed(GLFW.GLFW_KEY_D,0,0);
					wait=3;
					step=85;
				}
				case 85 -> {
					screenshot(mc,"keyboard-pan");
					editor.keyReleased(GLFW.GLFW_KEY_W,0,0);
					editor.keyReleased(GLFW.GLFW_KEY_D,0,0);
					var cam=(MapCamera)field("cam");
					if (cam.sx(beforePan.x(),beforePan.z())>=cam.sx(cam.x,cam.z)
							|| cam.sy(beforePan.x(),beforePan.y(),beforePan.z())<=cam.sy(cam.x,cam.y,cam.z))
						throw new IllegalStateException("W+D 未向右上方平移 3D 视角");
					editor.keyPressed(GLFW.GLFW_KEY_LEFT_BRACKET,0,0);
					wait=3;
					step=84;
				}
				case 84 -> {
					if (!beforePan.equals(((MapCamera)field("cam")).snapshot()))
						throw new IllegalStateException("松键后仍在移动或视角未能一步恢复");
					var camera=(MapCamera)field("cam");
					editor.keyPressed(GLFW.GLFW_KEY_S,0,0);
					editor.keyReleased(GLFW.GLFW_KEY_S,0,0);
					if (camera.sy(beforePan.x(),beforePan.y(),beforePan.z())>camera.sy(camera.x,camera.y,camera.z)-1)
						throw new IllegalStateException("两帧间点按 S 没有平移视角");
					editor.keyPressed(GLFW.GLFW_KEY_LEFT_BRACKET,0,0);
					editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,0);
					editor.keyPressed(GLFW.GLFW_KEY_A,0,0);
					editor.charTyped('a',0);
					editor.keyReleased(GLFW.GLFW_KEY_A,0,0);
					editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
					if (!beforePan.equals(camera.snapshot())) throw new IllegalStateException("点按回退或搜索输入改变了视角");
					Zongheng.LOGGER.info("纵横客户端测试 · 3D 键盘平移、点按、松键停止、搜索输入和视角回退通过");
					screenshot(mc,"blocks-3d");
					if (Boolean.parseBoolean(System.getenv("ZONGHENG_SURFACE_CHECK"))) {
						var cam=(MapCamera)field("cam");
						cam.zoom=12;
						surfaceWall=new BlockPos((int)cam.x+5,-59,(int)cam.z-2);
						editor.layers.grid=false;
						var server=mc.getServer();
						fixture=server.submit(()->{
							if (!world.equals(server.getSaveProperties().getLevelName())) throw new IllegalStateException("test world changed");
							ClientCheckSurface.build(server.getOverworld(),surfaceWall);
						});
						step=230;
						wait=15;
						return;
					}
					checkNavigation(mc);
					step=220;
					wait=7;
				}
				case 230,231,232 -> {
					if (!fixture.isDone()) return;
					fixture.join();
					var cam=(MapCamera)field("cam");
					screenshot(mc,step==230?"surface-3d":step==231?"surface-updated":"surface-perspective");
					ClientCheckSurface.check(mc,editor,cam,surfaceWall,step!=230);
					if (step==230) {
						var server=mc.getServer();
						fixture=server.submit(()->{
							if (!world.equals(server.getSaveProperties().getLevelName())) throw new IllegalStateException("test world changed");
							server.getOverworld().setBlockState(surfaceWall,Blocks.LAPIS_BLOCK.getDefaultState());
						});
					} else if (step==231) cam.projection(true);
					else ((Clip)field("clip")).cutAt(surfaceWall.getY()-1);
					step++;
					wait=15;
				}
				case 233 -> {
					screenshot(mc,"surface-cutaway");
					passed(mc);
				}
				case 220 -> {
					screenshot(mc,"editor-views");
					editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,0);
					for (char c:"车站".toCharArray()) editor.charTyped(c,0);
					step=221;
					wait=3;
				}
				case 221 -> {
					if (!editor.modal()) throw new IllegalStateException("搜索框未打开");
					screenshot(mc,"editor-search");
					editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
					editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,0);
					for (char c:"视角书签".toCharArray()) editor.charTyped(c,0);
					editor.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
					if (editor.modal() || !field("panelMode").toString().equals("BOOKMARKS"))
						throw new IllegalStateException("命令搜索或回车执行失败");
					editor.keyPressed(GLFW.GLFW_KEY_Q,0,GLFW.GLFW_MOD_CONTROL|GLFW.GLFW_MOD_SHIFT);
					if (!(boolean)field("quad")) throw new IllegalStateException("未进入四视图");
					editor.keyPressed(GLFW.GLFW_KEY_O,0,0);
					invoke("saveWorkspace");
					var workspace=Workspace.load(new LocalDrafts(mc,editor.dimension,s->{}).workspace());
					if (workspace==null || workspace.count()!=4) throw new IllegalStateException("工作区未落盘");
					editor.keyPressed(GLFW.GLFW_KEY_TAB,0,GLFW.GLFW_MOD_CONTROL);
					if (((MapCamera)field("cam")).slot!=(workspace.active()+1)%4) throw new IllegalStateException("切换活动视窗失败");
					editor.keyPressed(GLFW.GLFW_KEY_TAB,0,GLFW.GLFW_MOD_CONTROL);
					step=222;
					wait=8;
				}
				case 222 -> {
					screenshot(mc,"editor-quad");
					editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,GLFW.GLFW_MOD_CONTROL);
					if (!(boolean)field("maximized")) throw new IllegalStateException("未最大化视图");
					editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,GLFW.GLFW_MOD_CONTROL);
					editor.keyPressed(GLFW.GLFW_KEY_Q,0,GLFW.GLFW_MOD_CONTROL);
					invoke("stackViews");
					if (((MapCamera)field("cam")).top()<=ToolScreen.HEADER) throw new IllegalStateException("上下双视图布局错误");
					editor.keyPressed(GLFW.GLFW_KEY_Q,0,GLFW.GLFW_MOD_CONTROL);
					editor.keyPressed(GLFW.GLFW_KEY_8,0,0);
					var camera=(MapCamera)field("cam");
					if (camera.perspective() || camera.pivot()==null || (boolean)field("split"))
						throw new IllegalStateException("合并或恢复书签失败");
					((Rulers)field("rulers")).clear();
					editor.tab(Editor.Tab.ROUTE);
					invoke("fit");
					editor.mouseScrolled(editor.mapW/2.0,editor.height/2.0,0,1.6);
					step=4;
					wait=4;
				}
				case 200 -> {
					if (shortcuts.tick(mc, editor)) passed(mc);
				}
				case 201 -> {
					if (mc.currentScreen instanceof ClientCheckRender bench && bench.finished()) passed(mc);
				}
				case 250 -> {
					if (editor.scene==null || editor.lastReply()==null) return;
					projection.checkPlan(editor.lastReply().view());
					var cam=(MapCamera)field("cam");
					cam.orbit=true;
					cam.zoom=2.5;
					cam.focus(projection.bend.south(20));
					wait=20;
					step++;
				}
				case 251 -> {
					screenshot(mc,"projection-panel");
					var cam=(MapCamera)field("cam");
					cam.zoom=.75;
					if (cam.modelScale()) throw new IllegalStateException("3 倍精细距离阈值错误");
					int width=Math.min(47,(editor.mapW-12)/5);
					editor.mouseClicked(8+4*width+width/2,ToolScreen.HEADER+32,0);
					if (!cam.modelScale() || cam.detailDistance!=4) throw new IllegalStateException("精细距离按钮未生效");
					invoke("saveWorkspace");
					cam.detailDistance=3;
					var restore=Editor.class.getDeclaredMethod("restoreWorkspace",boolean.class);
					restore.setAccessible(true);
					restore.invoke(editor,true);
					if (cam.detailDistance!=4) throw new IllegalStateException("未恢复精细距离");
					wait=20;
					step=255;
				}
				case 255 -> {
					screenshot(mc,"projection-far");
					var server=mc.getServer();
					var id=mc.player.getUuid();
					fixture=server.submit(()->{
						if (!world.equals(server.getSaveProperties().getLevelName())) throw new IllegalStateException("test world changed");
						projection.build(server.getPlayerManager().getPlayer(id));
					});
					editor.projection=true;
					editor.close();
					wait=25;
					step=252;
				}
				case 252 -> {
					if (!fixture.isDone() || !projection.measured()) return;
					fixture.join();
					projection.check(mc,false);
					var server=mc.getServer();
					fixture=server.submit(()->{
						if (!world.equals(server.getSaveProperties().getLevelName())) throw new IllegalStateException("test world changed");
						server.getOverworld().setBlockState(projection.rail,Blocks.AIR.getDefaultState());
						server.getOverworld().setBlockState(projection.rail.down(),Blocks.AIR.getDefaultState());
					});
					step=254;
					wait=12;
				}
				case 254 -> {
					if (!fixture.isDone()) return;
					fixture.join();
					projection.checkCleared();
					var server=mc.getServer();
					var id=mc.player.getUuid();
					fixture=server.submit(()->projection.move(server.getPlayerManager().getPlayer(id),32));
					step=256;
					wait=12;
				}
				case 256 -> {
					if (!fixture.isDone()) return;
					fixture.join();
					projection.checkMoved(mc);
					((Clip)field("clip")).max[0]=projection.rail.getX()+1;
					step=257;
					wait=12;
				}
				case 257 -> {
					projection.check(mc,true);
					editor.projection=false;
					step=253;
					wait=4;
				}
				case 253 -> {
					projection.checkClosed();
					passed(mc);
				}
				case 4 -> {
					editor.projection=true;
					step=5;
					wait=12;
				}
				case 5 -> {
					screenshot(mc,"model");
					Zongheng.LOGGER.info("纵横客户端测试 · 完成预览与视图切换");
					invoke("toggleCutaway");
					invoke("startPlayback");
					for (int i=0;i<260;i++) ((BuildPlayback)field("playback")).tick();
					step=51;
					wait=8;
				}
				case 51 -> {
					var playback=(BuildPlayback)field("playback");
					if (!playback.active() || playback.cursor()<=0 || !((Clip)field("clip")).cutaway())
						throw new IllegalStateException("施工动画或地下透视未启用");
					screenshot(mc,"playback");
					playback.stop();
					invoke("toggleCutaway");
					invoke("ride");
					step=38;
					wait=10;
				}
				case 38 -> {
					if (!(mc.currentScreen instanceof RidePreview ride)) throw new IllegalStateException("第一人称预览不可用");
					screenshot(mc,"ride");
					ride.mouseScrolled(0,0,0,4);
					ride.keyPressed(GLFW.GLFW_KEY_T,0,0);
					step=223;
					wait=8;
				}
				case 223 -> {
					if (!(mc.currentScreen instanceof RidePreview ride)) throw new IllegalStateException("试车视角丢失");
					screenshot(mc,"ride-simulation");
					ride.close();
					var copies=new LocalDrafts(mc,editor.dimension,message->{}).available();
					if (copies.size()!=1 || !copies.get(0).draft().equals(invoke("draft")) ||
							!new LocalDrafts(mc,"zongheng:test",message->{}).available().isEmpty())
						throw new IllegalStateException("本地草稿丢失或跨维度混用");
					Zongheng.LOGGER.info("纵横客户端测试 · 沿线第一人称预览、本地草稿读回和维度隔离通过");
					editor.send(SAVE);
					step=40;
				}
				case 40 -> {
					if (editor.lastReply()==null) return;
					baseline=editor.lastReply().view().info().draft();
					if (editor.lastReply().projects().stream().noneMatch(v->v.id().equals(editor.project().id()))
							|| editor.lastReply().presets().isEmpty()) throw new IllegalStateException("保存草稿时丢失工程或套装目录");
					checkUpdates(editor.lastReply().view());
					checkDraft(mc);
					checkSelection();
					editor.tab(Editor.Tab.WORK);
					editor.send(DESIGN,"take");
					step=240;
					wait=4;
				}
				case 240 -> {
					if (editor.lastReply()==null) return;
					var saved=(View)field("saved");
					var board=saved.team().design();
					if (editor.lastReply().action()!=DESIGN || !board.mine() || saved.plan()==null || editor.scene==null)
						throw new IllegalStateException("取得编辑锁后主稿预览丢失 "+editor.lastReply().message());
					if (!editor.change(()->editor.edit.route="支线备选"))
						throw new IllegalStateException("取得编辑锁后未允许编辑");
					editor.perform(new Request(DESIGN,saved.info().id(),saved.info().version(),editor.draft(),
						"branch "+board.lease()+" 试算方案",java.util.Map.of(),java.util.List.of()));
					step=241;
					wait=3;
				}
				case 241 -> {
					if (editor.lastReply()==null) return;
					var saved=(View)field("saved");
					var board=saved.team().design();
					if (!(boolean)field("dirty") || !saved.info().draft().equals(baseline) || board.schemes().size()!=1 ||
							!board.schemes().get(0).draft().equals(editor.draft()))
						throw new IllegalStateException("方案分支覆盖主稿或丢失本地编辑 "+editor.lastReply().message());
					invoke("back");
					if (!editor.draft().equals(baseline) || editor.scene==null || (boolean)field("dirty"))
						throw new IllegalStateException("保存分支后撤销未恢复主稿");
					click(editor.mapW+editor.sideW-20,57);
					step=242;
					wait=4;
				}
				case 242 -> {
					screenshot(mc,"editor-design");
					var design=((View)field("saved")).team().design();
					editor.send(DESIGN,"release "+design.lease());
					step=243;
					wait=4;
				}
				case 243 -> {
					if (editor.lastReply()==null) return;
					var design=((View)field("saved")).team().design();
					if (!design.holder().isEmpty()) throw new IllegalStateException("未释放编辑锁");
					editor.send(DESIGN,"delete "+design.schemes().get(0).id());
					step=244;
					wait=4;
				}
				case 244 -> {
					if (editor.lastReply()==null) return;
					if (!((View)field("saved")).team().design().schemes().isEmpty())
						throw new IllegalStateException("删除方案失败");
					Zongheng.LOGGER.info("纵横客户端测试 · 设计锁、方案分支、主稿保护、撤销和释放通过");
					editor.tab(Editor.Tab.ROUTE);
					var cam=(MapCamera)field("cam");
					var end=baseline.points().get(1).pos();
					int x=cam.px(end),y=cam.py(end);
					click(x,y);
					if (((RouteDraft)field("edit")).restore(false)) throw new IllegalStateException("单击污染撤销栈");
					checkBlockDrag(cam,end);
					editor.mouseClicked(x,y-23,0);
					editor.mouseDragged(x,y-36,0,0,-13);
					if (editor.scene==null) throw new IllegalStateException("调高期间模型消失");
					wait=5;
					step=41;
				}
				case 41 -> {
					screenshot(mc,"drag");
					editor.mouseReleased(0,0,0);
					wait=12;
					step++;
				}
				case 42 -> {
					if (editor.lastReply()==null) return;
					if (editor.lastReply().action()!=PREVIEW) throw new IllegalStateException("改线预览缺失");
					changed=editor.lastReply().view().info().draft();
					checkPicks(editor.lastReply().view());
					if (changed.points().get(1).pos().getY()<=baseline.points().get(1).pos().getY())
						throw new IllegalStateException("手柄调高失败");
					click(editor.mapW+14,57);
					wait=5;
					step++;
				}
				case 43 -> {
					if (!((ElevationChart)field("chart")).open) throw new IllegalStateException("未展开纵断面");
					screenshot(mc,"profile");
					if (!editor.lastReply().view().beforeCells().isEmpty()) throw new IllegalStateException("旧版未按需加载");
					compare("BEFORE");
					step=49;
				}
				case 49 -> {
					if (editor.lastReply()==null) return;
					if (editor.lastReply().action()!=HISTORY || !field("compare").toString().equals("BEFORE"))
						throw new IllegalStateException("未读到旧版 "+editor.lastReply().message());
					// A cached HISTORY response can arrive within the same server tick.
					wait=3;
					step=50;
				}
				case 50 -> {
					editor.send(CHECK);
					step=44;
				}
				case 44 -> {
					if (editor.lastReply()==null) return;
					if (editor.lastReply().view()==null) throw new IllegalStateException("复核被拒绝 · "+editor.lastReply().message());
					if (!changed.equals(invoke("draft")) || !(boolean)field("dirty") ||
							!field("compare").toString().equals("BEFORE")) throw new IllegalStateException("复核覆盖改线");
					compare("CHANGES");
					editor.send(CHECK);
					step++;
					wait=8;
				}
				case 45 -> {
					if (editor.lastReply()==null) return;
					if (!changed.equals(invoke("draft")) || !(boolean)field("dirty") || !field("compare").toString().equals("CHANGES"))
						throw new IllegalStateException("差异复核丢失草稿");
					screenshot(mc,"changes");
					compare("CURRENT");
					invoke("back");
					if (!baseline.equals(invoke("draft")) || (boolean)field("dirty")) throw new IllegalStateException("撤销未恢复基线");
					Zongheng.LOGGER.info("纵横客户端测试 · 调高保留模型、纵断面、两种版本对照复核及撤销通过");
					wait=4;
					step=52;
				}
				case 52 -> {
					((ElevationChart)field("chart")).open=false;
					invoke("calculateWindow");
					wait=6;
					step=53;
				}
				case 53 -> {
					if (editor.lastReply()==null) return;
					if (field("portion")==null || !baseline.equals(editor.draft())) throw new IllegalStateException("局部试算丢失全线");
					invoke("clearWindow");
					editor.send(AUTO);
					step=54;
					wait=5;
				}
				case 54 -> {
					var reply=editor.lastReply();
					if (reply==null) return;
					if (reply.action()!=AUTO || reply.routes()==null || reply.routes().isEmpty())
						throw new IllegalStateException("无选线结果 "+reply.message());
					step=63;
					wait=5;
				}
				case 63 -> {
					screenshot(mc,"auto");
					var points=new java.util.ArrayList<>(baseline.points());
					points.set(1,new Point(points.get(0).pos().east(35000),false,true,""));
					editor.applyDraft(new Draft("超长拒绝","default",0,points,java.util.Map.of(),java.util.Map.of()));
					wait=12;
					step=55;
				}
				case 55 -> {
					if (editor.lastReply()==null) return;
					if (editor.lastReply().action()!=PREVIEW || editor.lastReply().view()!=null || (boolean)field("estimating"))
						throw new IllegalStateException("拒绝后试算未结束 "+editor.lastReply().message());
					invoke("back");
					if (!baseline.equals(editor.draft()) || editor.scene==null) throw new IllegalStateException("拒绝后未恢复基线");
					Zongheng.LOGGER.info("纵横客户端测试 · 施工动画、地下透视、局部核算、智能选线与超限重试状态通过");
					wait=4;
					step=58;
				}
				case 58 -> {
					editor.send(LIST,"0");
					wait=4;
					step++;
				}
				case 59 -> {
					Reply reply=editor.lastReply();
					if (reply==null) return;
					if (reply.action()!=LIST || reply.projects().size()!=1 || reply.more()) throw new IllegalStateException("分页目录错误");
					try (var input=getClass().getResourceAsStream("/data/zongheng/templates/直线.litematic")) {
						editor.perform(new Request(UPLOAD,"",0,null,"回收测试",java.util.Map.of("直线.litematic",input.readAllBytes()),java.util.List.of()));
					}
					wait=4;
					step++;
				}
				case 60,61,62 -> {
					var reply=editor.lastReply();
					if (reply==null) return;
					var action=step==60?UPLOAD:step==61?SHELVE:RESTORE_PRESET;
					var preset=reply.presets().stream().filter(p->p.mine() && p.title().equals("回收测试")).findFirst().orElseThrow();
					if (reply.action()!=action || preset.shelved()!=(step==61) || reply.projects().size()!=1)
						throw new IllegalStateException("预设回收或目录失效 "+reply.message());
					wait=4;
					if (step==62) {
						Zongheng.LOGGER.info("纵横客户端测试 · 服务端目录分页、私有预设上传归档恢复通过");
						step=46;
						return;
					}
					editor.perform(new Request(step==60?SHELVE:RESTORE_PRESET,preset.id(),0,null,"",java.util.Map.of(),java.util.List.of()));
					step++;
				}
				case 56 -> {
					if (!(mc.currentScreen instanceof NetworkScreen screen)) throw new IllegalStateException("路网未打开");
					if (!screen.loaded()) return;
					if (screen.count()==0) throw new IllegalStateException("通车后路网为空");
					step=57;
					wait=5;
				}
				case 57 -> {
					screenshot(mc,"network");
					var screen=(NetworkScreen)mc.currentScreen;
					pickOnMap(screen,baseline.points().get(0).pos());
					pickOnMap(screen,baseline.points().get(1).pos());
					step=70;
					wait=5;
				}
				case 70 -> {
					var screen=(NetworkScreen)mc.currentScreen;
					var pending=NetworkScreen.class.getDeclaredField("searching");
					pending.setAccessible(true);
					if (pending.getBoolean(screen)) return;
					var result=NetworkScreen.class.getDeclaredField("trip");
					result.setAccessible(true);
					var trip=(zongheng.modid.Transit.Trip)result.get(screen);
					int expected=RouteDraft.length(baseline.points().get(0),baseline.points().get(1));
					if (trip==null || trip.distance()!=expected || trip.transfers()!=0 || trip.steps().size()!=1 ||
							!trip.steps().get(0).from().equals(baseline.points().get(0).pos()) ||
							!trip.steps().get(0).to().equals(baseline.points().get(1).pos()))
						throw new IllegalStateException("路网行程不符，预期 "+expected+" 格，收到 "+trip);
					Zongheng.LOGGER.info("纵横客户端测试 · 实际地图选点后行程 {} 格，换乘 {} 次，通过",trip.distance(),trip.transfers());
					wait=4;
					step=71;
				}
				case 71 -> {
					screenshot(mc,"network-trip");
					mc.currentScreen.close();
					if (mc.currentScreen!=editor) throw new IllegalStateException("路网未返回编辑器");
					Zongheng.LOGGER.info("纵横客户端测试 · 通车后路网加载、线路显示和返回通过");
					step=20;
					wait=4;
				}
				case 46 -> {
					if (workshop.tick(mc,editor)) {
						editor.send(GET);
						wait=6;
						step=6;
					}
				}
				case 100 -> {
					if (fixture!=null && !fixture.isDone()) return;
					if (fixture!=null) fixture.join();
					if (strict.done()) {
						passed(mc);
						return;
					}
					var server=mc.getServer();
					var id=mc.player.getUuid();
					fixture=server.submit(() -> strict.tick(server,id,world));
				}
				default -> {
					Reply reply=editor.lastReply();
					if (reply!=null && (fixture==null || fixture.isDone())) {
						if (fixture!=null) fixture.join();
						checkBuild(mc,reply);
					}
				}
			}
		} catch (Exception failure) {
			Zongheng.LOGGER.error("ZONGHENG_CLIENT_CHECK_FAIL step={} 纵横客户端测试未通过",step,failure);
			step=-1;
			mc.scheduleStop();
		}
	}

	private void passed(MinecraftClient mc) {
		Zongheng.LOGGER.info("ZONGHENG_CLIENT_CHECK_PASS step={} world={}",step,world);
		step=-1;
		mc.scheduleStop();
	}

	// All mutations below use the normal versioned requests. Only the material and obstacle
	// fixtures need direct server access, guarded by the fresh test world's unique name.
	private void checkBuild(MinecraftClient mc,Reply reply) {
		var server=mc.getServer();
		if (server==null || !world.equals(server.getSaveProperties().getLevelName()))
			throw new IllegalStateException("test world changed");
		View view=reply.view();
		if (view==null && step!=7 && step!=9)
			throw new IllegalStateException("stage "+step+": "+reply.message());
		switch (step) {
			case 6 -> {
				if (view.info().stage()!=Stage.DRAFT) throw new IllegalStateException("save failed");
				editor.send(GIVE);
			}
			case 7 -> {
				if (view!=null || !reply.message().contains("交料")) throw new IllegalStateException("unexpected draft deposit response "+reply.message());
				editor.send(SUBMIT);
			}
			case 8 -> {
				if (view.info().stage()!=Stage.READY || !view.blocked().isEmpty())
					throw new IllegalStateException("unexpected approval "+view.info().stage()+" "+view.plan().issues().stream().limit(2).toList());
				if (!assigned) {
					editor.send(TEAM,"assign 0 "+mc.player.getUuid());
					step=64;
					wait=4;
					return;
				}
				var uuid=mc.player.getUuid();
				fixture=server.submit(() -> {
					var player=server.getPlayerManager().getPlayer(uuid);
					view.need().forEach((id,n) -> {
						var item=Registries.ITEM.get(new Identifier(id));
						for (int left=n;left>0;left-=item.getMaxCount()) {
							var stack=new ItemStack(item,Math.min(left,item.getMaxCount()));
							if (!player.getInventory().insertStack(stack) || !stack.isEmpty())
								throw new IllegalStateException("fixture inventory full");
						}
					});
				});
				editor.send(START);
			}
			case 64 -> {
				if (view.team()==null || view.team().contracts().size()!=1 || view.team().contracts().get(0).complete())
					throw new IllegalStateException("分包指派异常");
				editor.send(TEAM,"done 0");
			}
			case 65 -> {
				if (!view.team().contracts().get(0).complete()) throw new IllegalStateException("分包交付异常");
				assigned=true;
				Zongheng.LOGGER.info("纵横客户端测试 · 工程分包、现场交付、日志通过，记录 {} 项",view.team().log().size());
				step=8;
				wait=4;
				return;
			}
			case 9 -> {
				if (view!=null || !reply.message().contains("缺少")) throw new IllegalStateException("start without deposits");
				Zongheng.LOGGER.info("纵横客户端测试 · 草稿交料与缺料开工均被拒绝");
				editor.send(GIVE,"minecraft:rail 1");
			}
			case 10 -> {
				if (view.given().values().stream().mapToInt(Integer::intValue).sum()!=1) throw new IllegalStateException("partial deposit failed");
				editor.send(GIVE);
			}
			case 11 -> {
				if (!view.given().equals(view.need()) || !view.mine().equals(view.given())) throw new IllegalStateException("ledger mismatch");
				editor.send(START);
			}
			case 12 -> {
				var cells=view.plan().cells();
				barrier=cells.get(cells.size()-1).pos();
				fixture=server.submit(() -> {
					var w=server.getOverworld();
					if (!w.isAir(barrier)) throw new IllegalStateException("obstacle cell unavailable");
					w.setBlockState(barrier,Blocks.COBBLESTONE.getDefaultState());
				});
				wait=16;
				editor.send(GET);
			}
			case 13 -> {
				if (view.info().stage()==Stage.BUILDING) { wait=8; editor.send(GET); return; }
				if (view.info().stage()!=Stage.PAUSED || !view.info().note().contains(barrier.toShortString()))
					throw new IllegalStateException("no obstacle pause "+view.info().note());
				Zongheng.LOGGER.info("纵横客户端测试 · 分批交料完成，障碍触发暂停 {}",barrier.toShortString());
				fixture=server.submit(() -> {
					var w=server.getOverworld();
					if (!w.getBlockState(barrier).isOf(Blocks.COBBLESTONE)) throw new IllegalStateException("obstacle overwritten");
					w.setBlockState(barrier,Blocks.AIR.getDefaultState());
				});
				wait=3;
				editor.send(GET);
			}
			case 14 -> editor.send(START);
			case 15 -> { wait=25; editor.send(GET); }
			case 16 -> {
				if (view.info().stage()==Stage.BUILDING || view.info().stage()==Stage.BUILT) { wait=10; editor.send(GET); return; }
				if (view.info().stage()!=Stage.LOADED) throw new IllegalStateException("construction failed "+view.info().note());
				editor.send(CHECK);
			}
			case 17 -> {
				if (!view.blocked().isEmpty() || !view.unknown().isEmpty() || !view.given().equals(view.need()))
					throw new IllegalStateException("final review or material discrepancy "+view.plan().issues().stream().limit(5).toList()+" "+view.given()+"/"+view.need());
				Zongheng.LOGGER.info("纵横客户端测试 · 续建后复核通过，工程共 {} 格，实体方块 {}，实交 {}",view.info().total(),view.keep().size(),view.given());
				var points=view.info().draft().points();
				fixture=server.submit(() -> {
					var w=server.getOverworld();
					eastbound=launch(w,points.get(0).pos().south(),.35,0);
					northbound=launch(w,points.get(1).pos().east(),0,-.35);
				});
			}
			case 18 -> {
				var points=view.info().draft().points();
				if (!passedEast || !passedNorth) {
					fixture=server.submit(() -> {
						if (eastbound.getBlockPos().isWithinDistance(points.get(1).pos().west(),1.5)) passedEast=true;
						if (northbound.getBlockPos().isWithinDistance(points.get(0).pos().north(),1.5)) passedNorth=true;
						if (++rideTicks>220) throw new IllegalStateException("minecart trip failed " + eastbound.getPos()+" "+northbound.getPos());
					});
					return;
				}
				Zongheng.LOGGER.info("纵横客户端测试 · 两辆箱子矿车均已靠右抵达对应转角出口");
				editor.send(VERIFY);
			}
			case 19 -> {
				if (view.info().stage()!=Stage.OPEN) throw new IllegalStateException("open failed");
				wait=12;
				editor.send(GET);
			}
			case 20 -> {
				if (view.info().atp().equals("待同步")) { editor.send(GET); wait=10; return; }
				if (!mapChecked) {
					mapChecked=true;
					editor.openMap();
					step=56;
					wait=5;
					return;
				}
				Zongheng.LOGGER.info("纵横客户端测试 · 通车后 ATP 状态 {}",view.info().atp());
				if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("advanced_teleport") && !view.info().atp().startsWith("已同步")) throw new IllegalStateException("ATP sync failed");
				breakAt=view.info().draft().points().get(0).pos().south().east(5);
				fixture=server.submit(() -> {
					var w=server.getOverworld();
					original=w.getBlockState(breakAt);
					if (!(original.getBlock() instanceof net.minecraft.block.AbstractRailBlock)) throw new IllegalStateException("wrong track fixture");
					w.setBlockState(breakAt,Blocks.AIR.getDefaultState());
				});
			}
			case 21 -> wait=105;
			case 23 -> {
				if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("advanced_teleport") && !view.info().atp().startsWith("待修复")) throw new IllegalStateException("break "+view.info().atp());
				Zongheng.LOGGER.info("纵横客户端测试 · 断轨后 ATP 状态 {}",view.info().atp());
				editor.send(REPAIR,"scan");
				step=66;
				wait=4;
				return;
			}
			case 66 -> {
				var quote=view.team().repair();
				if (quote==null || quote.cells().size()!=1 || !quote.cells().get(0).pos().equals(breakAt) ||
						quote.cost().values().stream().mapToInt(Integer::intValue).sum()!=1)
					throw new IllegalStateException("错误的维修单 "+quote);
				editor.repairProjection(quote.cells());
				if (!editor.projection) throw new IllegalStateException("维修投影未开启");
				var uuid=mc.player.getUuid();
				fixture=server.submit(()->{
					var player=server.getPlayerManager().getPlayer(uuid);
					if (!player.getInventory().insertStack(new ItemStack(original.getBlock().asItem())))
						throw new IllegalStateException("无法提供测试物资");
				});
			}
			case 67 -> editor.send(REPAIR,"give "+view.team().repair().token());
			case 68 -> {
				var quote=view.team().repair();
				if (!quote.cost().entrySet().stream().allMatch(entry->entry.getValue().equals(view.team().stock().get(entry.getKey()))))
					throw new IllegalStateException("维修物资未入库");
				editor.send(REPAIR,"fix "+quote.token());
			}
			case 69 -> {
				if (view.team().repair()!=null || view.team().stock().values().stream().anyMatch(n->n!=0))
					throw new IllegalStateException("维修后仓库或订单残留");
				fixture=server.submit(()->{
					if (!server.getOverworld().getBlockState(breakAt).isOf(original.getBlock()))
						throw new IllegalStateException("损坏轨道未修复");
				});
				Zongheng.LOGGER.info("纵横客户端测试 · 实际断轨后出单、维修投影、交料入库、补建消费通过");
				wait=105;
				step=24;
				return;
			}
			case 25 -> {
				if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("advanced_teleport")) {
					passed(mc);
					return;
				}
				if (!view.info().atp().startsWith("已同步")) throw new IllegalStateException("repair "+view.info().atp());
				Zongheng.LOGGER.info("纵横客户端测试 · 恢复后 ATP 状态 {}",view.info().atp());
				editor.send(RETIRE);
				wait=105;
			}
			case 22, 24, 26 -> editor.send(GET);
			case 27 -> {
				if (!view.info().atp().startsWith("已撤回")) throw new IllegalStateException("retire "+view.info().atp());
				Zongheng.LOGGER.info("纵横客户端测试 · 停用后 ATP 状态 {}",view.info().atp());
				passed(mc);
				return;
			}
		}
		step++;
		wait=Math.max(wait,3);
	}

	private ChestMinecartEntity launch(ServerWorld world,BlockPos p,double dx,double dz) {
		var cart=new ChestMinecartEntity(world,p.getX()+.5,p.getY()+.125,p.getZ()+.5);
		cart.setVelocity(dx,0,dz);
		if (!world.spawnEntity(cart)) throw new IllegalStateException("cannot spawn test cart");
		return cart;
	}

	private void checkDraft(MinecraftClient mc) {
		if (!new LocalDrafts(mc,editor.dimension,message->{}).available().isEmpty())
			throw new IllegalStateException("保存后本地草稿仍在");
		var draft=new RouteDraft();
		draft.reset(baseline);
		draft.selectAll();
		var a=baseline.points().get(0).pos();
		var b=baseline.points().get(1).pos();
		try {
			draft.translate(new BlockPos(1,0,0),p->!p.equals(b.east()));
			throw new IllegalStateException("批量移动未拒绝越界点");
		} catch (IllegalArgumentException expected) {
			if (!baseline.equals(draft.snapshot())) throw new IllegalStateException("批量移动只处理了部分点");
		}
		draft.translate(new BlockPos(2,1,0),p->true);
		draft.changed(baseline);
		var moved=draft.snapshot();
		if (!draft.points.get(0).pos().equals(a.add(2,1,0)) || !draft.points.get(1).pos().equals(b.add(2,1,0))
				|| !draft.restore(false) || !draft.snapshot().equals(baseline) || !draft.restore(true) || !draft.snapshot().equals(moved))
			throw new IllegalStateException("多选平移或撤销重做失败");
		draft.choosePreset("test",true);
		draft.insert(a,1);
		if (!draft.presetAt(0).equals("test") || !draft.presetAt(1).equals("test")) throw new IllegalStateException("分段插点");
		draft.delete();
		if (!draft.presetAt(0).equals("test") || draft.choices.containsKey("@segment.1")) throw new IllegalStateException("分段删点");
		Zongheng.LOGGER.info("纵横客户端测试 · 批量移动边界、撤销重做、分段套装插删通过");
	}

	private void checkUpdates(View base) {
		View otherSurvey=new View(base.info(),null,base.before(),base.previous(),base.need(),base.given(),base.mine(),
			null,null,null,null,base.added(),base.released(),java.util.List.of(),base.beforeVersion(),base.beforeStops(),
			base.beforeFilters(),base.survey()+1,base.team());
		if (ViewUpdates.materials(base,otherSurvey)!=null || ViewUpdates.materials(base,base)==null)
			throw new IllegalStateException("交料回包错误沿用旧勘察");
	}

	private void checkSelection() throws Exception {
		var route=new RouteDraft();
		route.reset(baseline);
		route.select(0,true);
		route.choosePreset("variant",true);
		var before=route.snapshot();
		var copy=route.copy();
		var end=before.points().get(1).pos();
		try {
			route.paste(copy,end,p->p.equals(end));
			throw new IllegalStateException("粘贴未拒绝无效位置");
		} catch (IllegalArgumentException expected) {
			if (!before.equals(route.snapshot())) throw new IllegalStateException("粘贴失败污染草稿");
		}
		route.paste(copy,end,p->true);
		if (route.points.size()!=3 || !"variant".equals(route.presetAt(1)) || !route.window().points().get(0).pos().equals(end))
			throw new IllegalStateException("粘贴未衔接末点或丢失套装");
		var cam=(MapCamera)field("cam");
		var canvas=(RouteCanvas)field("canvas");
		canvas.selectBox(-100000,-100000,100000,100000,false);
		var actual=(RouteDraft)field("edit");
		if (actual.size()!=2) throw new IllegalStateException("框选不完整");
		actual.select(1,false);
		var snap=canvas.snapToRoute(editor.lastReply().view(),cam.px(end),cam.py(end),false);
		if (!end.equals(snap)) throw new IllegalStateException("中心线吸附失败");
		Zongheng.LOGGER.info("纵横客户端测试 · 框选、复制粘贴、越界保护、套装和实际中心线吸附通过");
	}

	private void checkPen(BlockPos center) throws ReflectiveOperationException {
		var cam=(MapCamera)field("cam");
		editor.locate(center);
		cam.orbit=true;
		cam.zoom=4.25;
		cam.layout(editor.mapW,editor.mapH);
		editor.keyPressed(GLFW.GLFW_KEY_P,0,0);
		var a=center.add(-20,0,9);
		var b=center.add(-10,0,9);
		var c=center.add(-10,0,-7);
		var d=center.add(10,0,-7);
		for (var p:java.util.List.of(a,b.south(2),c)) click(cam.px(p),cam.py(p));
		if (editor.draft().points().size()!=3 || !editor.draft().points().get(1).pos().equals(b))
			throw new IllegalStateException("钢笔未正交锁轴 "+editor.draft().points());
		click(cam.px(a),cam.py(a));
		if (editor.draft().points().size()!=5 || !editor.draft().points().get(3).pos().equals(c.west(10)))
			throw new IllegalStateException("同层 L 形吸附错误 "+editor.draft().points());
		invoke("back");
		for (var p:java.util.List.of(d,d.south(16),d.south(16).east(10))) click(cam.px(p),cam.py(p));
		editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
		var original=editor.draft();
		if (original.points().size()!=6) throw new IllegalStateException("收笔后控制点错误 "+original.points());
		var selection=(RouteDraft)field("edit");
		selection.select(1,false);
		editor.keyPressed(GLFW.GLFW_KEY_G,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_X,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_3,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
		if (!editor.draft().points().get(1).pos().equals(b.east(3)) || !editor.draft().points().get(2).pos().equals(c.east(3)))
			throw new IllegalStateException("键盘精确平移未保持直角");
		editor.keyPressed(GLFW.GLFW_KEY_F9,0,0);
		if (!editor.modal()) throw new IllegalStateException("无法调整上次操作");
		editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_R,0,GLFW.GLFW_MOD_SHIFT);
		if (!editor.draft().points().get(1).pos().equals(b.east(6))) throw new IllegalStateException("重复平移失败");
		invoke("back");
		editor.layers.toggleLock(0);
		invoke("back");
		if (editor.draft().equals(original)) throw new IllegalStateException("撤销修改了锁定线");
		editor.layers.toggleLock(0);
		invoke("back");
		if (!editor.draft().equals(original)) throw new IllegalStateException("精确平移撤销失败");
		selection.select(0,true);
		editor.keyPressed(GLFW.GLFW_KEY_D,0,GLFW.GLFW_MOD_SHIFT);
		editor.keyPressed(GLFW.GLFW_KEY_Z,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_8,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
		if (!editor.draft().branched() || editor.draft().points().stream().noneMatch(p->p.pos().equals(a.south(8))))
			throw new IllegalStateException("复制路段没有按偏移量接入");
		invoke("back");
		if (!editor.draft().equals(original)) throw new IllegalStateException("副本与连接线未一起撤销");
		Zongheng.LOGGER.info("纵横客户端测试 · G 数值移动、图层锁定、Shift+D 副本接入和整步撤销通过");
		var mid=c.east(10);
		for (var point:java.util.List.of(mid.west(5),mid.east(5))) {
			editor.mouseClicked(cam.px(point),cam.py(point),1);
			editor.mouseReleased(cam.px(point),cam.py(point),1);
		}
		drag(cam,mid,mid.north(5),0,false);
		if (editor.draft().points().size()!=10 || !editor.draft().points().get(4).pos().equals(mid.west(5).north(5)))
			throw new IllegalStateException("拖动插点之间的线未形成绕行 "+editor.draft().points());
		for (int i=0;i<3;i++) invoke("back");
		if (!editor.draft().equals(original)) throw new IllegalStateException("绕行撤销异常");
		drag(cam,mid,mid.south(4),0,false);
		var moved=editor.draft().points();
		if (!moved.get(2).pos().equals(c.south(4)) || !moved.get(3).pos().equals(d.south(4)))
			throw new IllegalStateException("横移错误 "+moved);
		invoke("back");
		drag(cam,d,d.add(3,0,4),0,false);
		moved=editor.draft().points();
		if (!moved.get(2).pos().equals(c.south(4)) || !moved.get(4).pos().equals(d.south(16).east(3)))
			throw new IllegalStateException("中心方块联动错误 "+moved);
		invoke("back");
		drag(cam,mid,mid.north(5),0,true);
		drag(cam,mid,mid.north(5),1,false);
		if (!editor.draft().equals(original)) throw new IllegalStateException("取消拖动或右键平移造成了编辑");
		cam.focus(center);
		click(cam.px(d),cam.py(d));
	}

	private void checkNavigation(MinecraftClient mc) throws ReflectiveOperationException {
		MapCamera cam=(MapCamera)field("cam");
		var route=editor.draft();
		var at=RouteCanvas.bend(route.points().get(0),route.points().get(1),false).south(2);
		var clip=(Clip)field("clip");
		int x=cam.px(at),y=cam.py(at);
		editor.mouseClicked(x,y,2);
		editor.beginNavigation(true);
		editor.mouseReleased(x,y,2);
		if (!at.equals(cam.pivot())) throw new IllegalStateException("未钉住轨道中心 "+cam.pivot());
		var initial=cam.snapshot();
		editor.keyPressed(GLFW.GLFW_KEY_8,0,GLFW.GLFW_MOD_CONTROL);
		var stored=new ViewBookmarks(new LocalDrafts(mc,editor.dimension,s->{}).bookmarks(),s->{});
		if (stored.get(7)==null || !stored.get(7).camera().equals(initial)) throw new IllegalStateException("书签未落盘");
		editor.mouseClicked(x,y,2);
		editor.mouseDragged(x+33,y+12,2,33,12);
		editor.mouseReleased(x+33,y+12,2);
		if (cam.px(at)!=x || cam.py(at)!=y || initial.yaw()==cam.yaw()) throw new IllegalStateException("中键绕点失败");
		editor.mouseClicked(x,y,2);
		editor.beginNavigation(true);
		editor.mouseDragged(x+8,y+9,2,8,9);
		editor.mouseReleased(x+8,y+9,2);
		if (cam.px(at)!=x+8 || cam.py(at)!=y+9 || !at.equals(cam.pivot())) throw new IllegalStateException("平移后参考点意外变化");
		editor.keyPressed(GLFW.GLFW_KEY_KP_3,0,0);
		cam.finishTransition();
		if (!cam.side()) throw new IllegalStateException("未对齐正侧面");
		clip.cutAt(at.getY()-1);
		editor.keyPressed(GLFW.GLFW_KEY_8,0,0);
		if (!initial.equals(cam.snapshot()) || clip.cutaway()) throw new IllegalStateException("旋转中心、相机或剖面未恢复");
		for (String command:java.util.List.of("沿线路观察","从侧面观察")) {
			editor.keyPressed(GLFW.GLFW_KEY_SPACE,0,0);
			for (char c:command.toCharArray()) editor.charTyped(c,0);
			editor.keyPressed(GLFW.GLFW_KEY_ENTER,0,0);
			cam.finishTransition();
			if (!cam.side() || !at.equals(cam.pivot())) throw new IllegalStateException("线路视角未对齐或丢失旋转中心");
		}
		editor.keyPressed(GLFW.GLFW_KEY_8,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_SLASH,0,0);
		if (!editor.layers.isolated()) throw new IllegalStateException("未隔离选段");
		editor.keyPressed(GLFW.GLFW_KEY_SLASH,0,0);
		if (!initial.equals(cam.snapshot())) throw new IllegalStateException("隔离未恢复");
		editor.keyPressed(GLFW.GLFW_KEY_M,0,0);
		click(x,y);
		click(cam.px(at.south(3)),cam.py(at.south(3)));
		editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
		if (((Rulers)field("rulers")).size()!=1) throw new IllegalStateException("标尺未保留");
		editor.keyPressed(GLFW.GLFW_KEY_G,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_Y,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_2,0,0);
		editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
		if (!route.equals(editor.draft())) throw new IllegalStateException("取消变换修改了草稿");
		editor.keyPressed(GLFW.GLFW_KEY_Q,0,GLFW.GLFW_MOD_CONTROL);
		var second=(MapCamera)field("cam");
		if (second==cam || !second.orbit || cam.orbit) throw new IllegalStateException("双视图相机未分离");
		int divider=second.left()-2;
		editor.mouseClicked(divider,y,0);
		editor.mouseDragged(divider-12,y,0,-12,0);
		editor.mouseReleased(divider-12,y,0);
		if (second.left()!=divider-10) throw new IllegalStateException("分隔条拖动失败");
		editor.keyPressed(GLFW.GLFW_KEY_KP_5,0,0);
		if (!second.perspective() || cam.perspective()) throw new IllegalStateException("透视投影未分离");
		cam.zoom=10;
		second.zoom=12;
		Zongheng.LOGGER.info("纵横客户端测试 · 中键旋转、标准视图、书签读回、隔离、标尺、取消变换、分屏和透视通过");
	}

	private void drag(MapCamera cam,BlockPos from,BlockPos to,int button,boolean cancel) {
		double x=cam.sx(from.getX(),from.getZ()),y=cam.sy(from.getX(),from.getY(),from.getZ());
		double u=cam.sx(to.getX(),to.getZ()),v=cam.sy(to.getX(),to.getY(),to.getZ());
		editor.mouseClicked(x,y,button);
		editor.mouseDragged(u,v,button,u-x,v-y);
		if (cancel) editor.keyPressed(GLFW.GLFW_KEY_ESCAPE,0,0);
		editor.mouseReleased(u,v,button);
	}

	private void checkBlockDrag(MapCamera cam,BlockPos end) throws ReflectiveOperationException {
		double x=cam.sx(end.getX(),end.getZ()),y=cam.sy(end.getX(),end.getY(),end.getZ());
		double u=cam.sx(end.getX()+1,end.getZ()),v=cam.sy(end.getX()+1,end.getY(),end.getZ());
		editor.mouseClicked(x,y,0);
		editor.mouseDragged(x+.1,y,0,.1,0);
		if ((boolean)field("estimating")) throw new IllegalStateException("格内微动触发重算");
		editor.mouseDragged(u,v,0,u-x-.1,v-y);
		editor.mouseReleased(u,v,0);
		if (!end.east().equals(editor.draft().points().get(1).pos())) throw new IllegalStateException("逐格拖动偏移");
		invoke("back");
		if (!baseline.equals(editor.draft()) || (boolean)field("dirty")) throw new IllegalStateException("逐格拖动撤销失败");
		Zongheng.LOGGER.info("纵横客户端测试 · 逐格放大、中键选轨、格内微动和 3D 单格平移撤销通过");
	}

	private void checkPicks(View view) throws ReflectiveOperationException {
		var cam=(MapCamera)field("cam");
		var method=Editor.class.getDeclaredMethod("snappable",double.class,double.class);
		method.setAccessible(true);
		var target=view.plan().centers().get(19);
		for (int i=0;i<4;i++) {
			var hits=(java.util.List<?>)method.invoke(editor,cam.sx(target.getX(),target.getZ()),
				cam.sy(target.getX(),target.getY(),target.getZ()));
			if (hits.isEmpty()) throw new IllegalStateException("漏选实际坡道");
			var hit=hits.get(0);
			if (!target.equals(hit.getClass().getDeclaredMethod("pos").invoke(hit)))
				throw new IllegalStateException("坡道逆投影偏移");
			cam.rotate(Math.PI/.024,0);
		}
		var cells=java.util.stream.IntStream.range(0,6801).mapToObj(i->new Cell(new BlockPos(i%83,70,i/83),
			Blocks.STONE.getDefaultState(),"测试",false,false)).toList();
		Cell bad=cells.get(3401);
		var plan=new Plan(cells,java.util.List.of(),java.util.List.of(),java.util.List.of(),java.util.List.of());
		var scene=new Blueprint(new View(view.info(),plan,null,java.util.Map.of(),java.util.Map.of(),java.util.Map.of(),java.util.Map.of(),
			java.util.Set.of(),java.util.Set.of(bad.pos().asLong()),java.util.Set.of(),java.util.Set.of(),0,0,java.util.List.of()));
		var testCam=new MapCamera();
		testCam.layout(285,198);
		testCam.focus(new BlockPos(41,70,41));
		testCam.zoom=.8;
		var list=scene.collect(testCam,285,198,new Clip(),false,false);
		if (list.size()>=6801 || !list.contains(bad)) throw new IllegalStateException("远景冲突被遗漏");
		Zongheng.LOGGER.info("纵横客户端测试 · 四方向坡道选点正确，6801 格聚合到 {} 格，唯一冲突仍可见",list.size());
	}

	private Object field(String name) throws ReflectiveOperationException {
		var f=Editor.class.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(editor);
	}

	private Object invoke(String name) throws ReflectiveOperationException {
		var m=Editor.class.getDeclaredMethod(name);
		m.setAccessible(true);
		return m.invoke(editor);
	}

	private void compare(String name) throws ReflectiveOperationException {
		var type=field("compare").getClass();
		var m=Editor.class.getDeclaredMethod("compare",type);
		m.setAccessible(true);
		m.invoke(editor,java.util.Arrays.stream(type.getEnumConstants()).filter(e->name.equals(e.toString())).findFirst().orElseThrow());
	}

	private void pickOnMap(NetworkScreen screen, BlockPos pos) throws ReflectiveOperationException {
		var projectX=NetworkScreen.class.getDeclaredMethod("x",int.class);
		var projectZ=NetworkScreen.class.getDeclaredMethod("y",int.class);
		projectX.setAccessible(true);
		projectZ.setAccessible(true);
		int x=(int)projectX.invoke(screen,pos.getX()), y=(int)projectZ.invoke(screen,pos.getZ());
		if (!screen.mouseClicked(x,y,0)) throw new IllegalStateException("地图端点不可选 "+pos.toShortString());
		screen.mouseReleased(x,y,0);
	}

	private void click(int x,int y) {
		editor.mouseClicked(x,y,0);
		editor.mouseReleased(x,y,0);
	}

	private void screenshot(MinecraftClient mc,String name) throws IOException {
		if (mc.currentScreen!=editor && !(mc.currentScreen instanceof RidePreview) && !(mc.currentScreen instanceof NetworkScreen)) throw new IllegalStateException("editor lost focus");
		var path=mc.runDirectory.toPath().resolve("screenshots");
		Files.createDirectories(path);
		try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve("zongheng-"+name+".png"));
		}
	}
}
