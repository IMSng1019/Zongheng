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

	ClientCheck(Function<MinecraftClient,Editor> open) {
		this.open=open;
	}

	@Override
	public void onEndTick(MinecraftClient mc) {
		if (step<0) return;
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
					editor.send(SAVE);
					step=6;
				}
				case 100 -> {
					if (fixture!=null && !fixture.isDone()) return;
					if (fixture!=null) fixture.join();
					if (strict.done()) {
						step=-1;
						mc.scheduleStop();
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
			step=-1;
			Zongheng.LOGGER.error("纵横客户端测试未通过",failure);
			mc.scheduleStop();
		}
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
				if (view!=null || !reply.message().contains("交料")) throw new IllegalStateException("draft can deposit");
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
					throw new IllegalStateException("final review or material discrepancy");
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
					step=-1;
					mc.scheduleStop();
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
				step=-1;
				mc.scheduleStop();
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

	private void click(int x,int y) {
		editor.mouseClicked(x,y,0);
		editor.mouseReleased(x,y,0);
	}

	private void screenshot(MinecraftClient mc,String name) throws IOException {
		if (mc.currentScreen!=editor) throw new IllegalStateException("editor lost focus");
		var path=mc.runDirectory.toPath().resolve("screenshots");
		Files.createDirectories(path);
		try (var image=ScreenshotRecorder.takeScreenshot(mc.getFramebuffer())) {
			image.writeTo(path.resolve("zongheng-"+name+".png"));
		}
	}
}
