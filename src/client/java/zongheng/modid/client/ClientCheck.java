package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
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
	private BlockPos barrier;
	private BlockPos breakAt;
	private net.minecraft.block.BlockState original;
	private ChestMinecartEntity eastbound, northbound;
	private boolean passedEast, passedNorth;
	private int rideTicks;
	private java.util.concurrent.CompletableFuture<Void> fixture;
	private zongheng.modid.server.ClientCheckAtp strict;
	private final ClientCheckWorkshop workshop=new ClientCheckWorkshop();
	private Draft baseline,changed;

	ClientCheck(Function<MinecraftClient,Editor> open) {
		this.open=open;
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
					if (Boolean.getBoolean("zongheng.test.strict")) {
						strict = new zongheng.modid.server.ClientCheckAtp();
						step = 100;
						return;
					}
					editor=open.apply(mc);
					step=2;
					wait=10;
				}
				case 2 -> {
					if (editor.lastReply()==null) return;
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
					screenshot(mc,"plan");
					click(15,33);
					step=4;
					wait=4;
				}
				case 4 -> {
					click(18+3*Math.min(47,(editor.mapW-10)/4),33);
					editor.mouseScrolled(editor.mapW/2.0,editor.height/2.0,0,3);
					editor.projection=true;
					step=5;
					wait=12;
				}
				case 5 -> {
					screenshot(mc,"model");
					Zongheng.LOGGER.info("纵横客户端测试 · 完成预览与视图切换");
					invoke("ride");
					step=38;
					wait=10;
				}
				case 38 -> {
					if (!(mc.currentScreen instanceof RidePreview ride)) throw new IllegalStateException("第一人称预览不可用");
					screenshot(mc,"ride");
					ride.mouseScrolled(0,0,0,4);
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
					checkDraft(mc);
					var cam=(MapCamera)field("cam");
					var end=baseline.points().get(1).pos();
					int x=cam.px(end),y=cam.py(end);
					click(x,y);
					if (((RouteDraft)field("edit")).restore(false)) throw new IllegalStateException("单击污染撤销栈");
					editor.mouseClicked(x,y-23,0);
					editor.mouseDragged(x,y-36,0,0,-13);
					if (editor.scene==null) throw new IllegalStateException("调高期间模型消失");
					wait=5;
					step++;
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
					step++;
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
				Zongheng.LOGGER.info("纵横客户端测试 · 通车后 ATP 状态 {}",view.info().atp());
				if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("advanced_teleport")) {
					passed(mc);
					return;
				}
				if (!view.info().atp().startsWith("已同步")) throw new IllegalStateException("ATP sync failed");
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
				if (!view.info().atp().startsWith("待修复")) throw new IllegalStateException("break "+view.info().atp());
				Zongheng.LOGGER.info("纵横客户端测试 · 断轨后 ATP 状态 {}",view.info().atp());
				fixture=server.submit(() -> {
					var w=server.getOverworld();
					if (!w.isAir(breakAt)) throw new IllegalStateException("track occupied");
					w.setBlockState(breakAt,original);
				});
				wait=105;
			}
			case 25 -> {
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
		var collect=Blueprint.class.getDeclaredMethod("collect",MapCamera.class,int.class,int.class,Clip.class,boolean.class);
		collect.setAccessible(true);
		collect.invoke(scene,testCam,285,198,new Clip(),false);
		var visible=Blueprint.class.getDeclaredField("visible");
		visible.setAccessible(true);
		var list=(java.util.List<?>)visible.get(scene);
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

	private void click(int x,int y) {
		editor.mouseClicked(x,y,0);
		editor.mouseReleased(x,y,0);
	}

	private void screenshot(MinecraftClient mc,String name) throws IOException {
		if (mc.currentScreen!=editor && !(mc.currentScreen instanceof RidePreview)) throw new IllegalStateException("editor lost focus");
		var path=mc.runDirectory.toPath().resolve("screenshots");
		Files.createDirectories(path);
		try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve("zongheng-"+name+".png"));
		}
	}
}
