package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.mixin.HopperCooldownAccessor;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.StateRotation;
import zongheng.modid.template.Material;
import zongheng.modid.template.Templates;

import java.util.*;

/** Four independent copies at separate elevations, one per rotation. */
public final class JunctionGameTests implements FabricGameTest {
	private static final List<Direction> ENTRANCES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	private static final List<String> LABELS = List.of("", "南湖直行", "南湖左转", "南湖右转", "西湖左转");
	private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS;

	@GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 3550, batchId = "zongheng_junction")
	public void checkEveryEntranceAndDestination(TestContext context) {
		runTrials(context, false);
	}

	@GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 4200, batchId = "zongheng_junction_traffic")
	public void checkConcurrentTraffic(TestContext context) {
		runTrials(context, true);
	}

	private static void runTrials(TestContext context, boolean traffic) {
		ServerWorld world = context.getWorld();
		BlockPos origin = context.getAbsolutePos(new BlockPos(4, 0, 4)).withY(traffic ? 184 : 112);
		List<String> failures = new ArrayList<>();
		Set<net.minecraft.util.math.ChunkPos> chunks = new HashSet<>();
		for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
			var chunk = new net.minecraft.util.math.ChunkPos((origin.getX() >> 4) + x, (origin.getZ() >> 4) + z);
			if (world.setChunkForced(chunk.x, chunk.z, true)) chunks.add(chunk);
		}
		for (int i = 0; i < ENTRANCES.size(); i++) {
			BlockPos center = origin.up(i * 18);
			BlockRotation rotation = BlockRotation.values()[i];
			Plan plan = assemble(context, center, rotation);
			var controller = new JunctionControl(center, plan);
			context.runAtEveryTick(() -> controller.tick(world));
			int delay = 40;
			for (var f : plan.filters()) {
				context.runAtTick(delay, () -> {
					HopperBlockEntity hopper = (HopperBlockEntity) world.getBlockEntity(f.pos());
					context.assertTrue(hopper != null && hopper.isEmpty(), "识别漏斗非空 " + f.pos());
					Construction.kit(hopper, f.label());
					world.updateComparators(f.pos(), Blocks.HOPPER);
				});
				delay += 61;
			}
			context.runAtTick(868, () -> {
				int settled = 0;
				for (var f : plan.filters()) {
					HopperBlockEntity hopper = (HopperBlockEntity)world.getBlockEntity(f.pos());
					if (hopper != null && Construction.settled(hopper, f.label())) settled++;
					else Zongheng.LOGGER.warn("GameTest 识别漏斗异常 {} {} {}", f.pos(), f.label(), hopper == null ? "缺失" : hopper.getStack(0));
				}
				Zongheng.LOGGER.info("GameTest {} 稳定识别漏斗 {}/12", rotation, settled);
				if (settled != 12) failures.add(rotation + " 稳定识别漏斗 " + settled + "/12");
			});
			if (traffic) {
				traffic(context, center, failures, i == 0);
			} else {
				int start = 870;
				for (var entrance : ENTRANCES) {
					for (String label : LABELS) {
						trial(context, center, entrance, label, failures, start, 105);
						start += 110;
					}
				}
				trial(context, center, Direction.WEST, "南湖左转", failures, start, 105);
				trial(context, center, Direction.WEST, "南湖右转", failures, start + 55, 105);
			}
			context.runAtTick(traffic ? 4060 : 3300, () -> {
				for (var f : plan.filters()) {
					if (!(world.getBlockEntity(f.pos()) instanceof HopperBlockEntity hopper) || !Construction.settled(hopper, f.label())) {
						failures.add("通车后未复位 " + f.pos().toShortString());
					}
				}
			});
		}
		context.runAtTick(traffic ? 4110 : 3400, () -> {
			for (var chunk : chunks) world.setChunkForced(chunk.x, chunk.z, false);
			context.assertTrue(failures.isEmpty(), failures.toString());
			context.complete();
		});
	}

	private static void traffic(TestContext context, BlockPos center, List<String> failures, boolean blockLane) {
		int start = 870;
		for (int a = 0; a < ENTRANCES.size(); a++) {
			for (int b = a + 1; b < ENTRANCES.size(); b++) {
				for (int gap : List.of(0, 12)) {
					trial(context, center, ENTRANCES.get(a), "南湖左转", failures, start, 165);
					trial(context, center, ENTRANCES.get(b), "南湖右转", failures, start + gap, 165);
					start += 190;
				}
			}
		}
		for (int i = 0; i < ENTRANCES.size(); i++) {
			trial(context, center, ENTRANCES.get(i), LABELS.get(i), failures, start, 275);
		}
		// A leftover card in the physical return hopper must stay there when
		// the next assisted cart has no card to retrieve.
		BlockPos output = center.south(4);
		ItemStack spare = Construction.tag("南湖左转", 1);
		context.runAtTick(start + 295, () -> {
			var hopper = (HopperBlockEntity) context.getWorld().getBlockEntity(output);
			context.assertTrue(hopper != null && hopper.getStack(4).isEmpty(), "回牌漏斗异常");
			hopper.setStack(4, spare.copy());
			hopper.markDirty();
		});
		trial(context, center, Direction.SOUTH, "", failures, start + 300, 105);
		context.runAtTick(start + 410, () -> {
			var hopper = (HopperBlockEntity) context.getWorld().getBlockEntity(output);
			if (hopper == null || !ItemStack.areEqual(hopper.getStack(4), spare)) failures.add("余牌被取走 " + output.toShortString());
			else if (((HopperCooldownAccessor) hopper).zongheng$getCooldown() > 0) failures.add("回牌未恢复 " + output.toShortString());
		});
		// The second westbound approach must not push the first waiting
		// cart onto occupied switches, even with another entrance in use.
		trial(context, center, Direction.NORTH, "南湖左转", failures, start + 440, 200);
		trial(context, center, Direction.EAST, "南湖右转", failures, start + 448, 200);
		trial(context, center, Direction.EAST, "南湖左转", failures, start + 460, 200);

		// Stop a cart in only one of the four junctions. The other three
		// must finish before the test removes the blockage.
		int jam = start + 680;
		var next = trial(context, center, Direction.EAST, "南湖右转", failures, jam, blockLane ? 190 : 105);
		if (!blockLane) return;
		BlockPos entry = center.north(7).west();
		var blocker = new ChestMinecartEntity(context.getWorld(), entry.getX() + .5, entry.getY() + .125, entry.getZ() + .5);
		blocker.setVelocity(0, 0, .35);
		context.runAtTick(jam, () -> context.assertTrue(context.getWorld().spawnEntity(blocker), "无法生成占用路口的车"));
		for (int t = 5; t < 120; t++) context.runAtTick(jam + t, () -> blocker.setVelocity(0, 0, 0));
		context.runAtTick(jam + 120, () -> {
			if (!next.isAlive() || !next.getBlockPos().equals(center.east(6).north())) {
				failures.add("入口等候异常 " + next.getBlockPos().toShortString());
			}
			blocker.discard();
		});
	}

	private static Plan assemble(TestContext context, BlockPos center, BlockRotation rotation) {
		ServerWorld w = context.getWorld();
		List<Point> points = List.of(new Point(center.north(20), false, true, ""),
				new Point(center, false, true, "南湖"), new Point(center.south(20), false, true, ""));
		var draft = new Draft("试车", "default", 0, points, Map.of(), Map.of());
		Plan base = Construction.ordered(RoutePlanner.plan(draft, Templates.defaults(), (x,z) -> center.getY() - 2, 5000));
		Plan plan = new Plan(base.cells().stream().map(c -> new Cell(center.add(c.pos().subtract(center).rotate(rotation)),
				StateRotation.rotate(c.state(), rotation), c.source(), c.derived(), c.pier())).toList(), base.issues(),
				base.filters().stream().map(f -> new Filter(center.add(f.pos().subtract(center).rotate(rotation)), f.label())).toList(),
				base.centers(), base.supports(), base.junctions());
		context.assertTrue(plan.filters().size() == 12, "应识别 12 个漏斗");
		for (var c : plan.cells()) {
			w.setBlockState(c.pos(), c.state(), FLAGS);
			// Add the same straight approach to both side arms.
			BlockPos relative = c.pos().subtract(center);
			if (Math.max(Math.abs(relative.getX()), Math.abs(relative.getZ())) > 12) {
				var r = BlockRotation.CLOCKWISE_90;
				w.setBlockState(center.add(relative.rotate(r)), c.state().rotate(r), FLAGS);
			}
		}
		for (var c : plan.cells()) {
			if (Material.machine(c.state()) || c.state().isOf(Blocks.REDSTONE_BLOCK)) {
				w.updateNeighbors(c.pos(), c.state().getBlock());
			}
		}
		return plan;
	}

	private static ChestMinecartEntity trial(TestContext context, BlockPos center, Direction entrance, String label, List<String> failures, int begin, int deadline) {
		Direction in = entrance.getOpposite();
		Direction expected = switch (label) {
			case "南湖左转" -> in.rotateYCounterclockwise();
			case "南湖右转" -> in.rotateYClockwise();
			default -> in;
		};
		BlockPos start = center.offset(entrance, 18).offset(in.rotateYClockwise());
		var w = context.getWorld();
		ChestMinecartEntity cart = new ChestMinecartEntity(w, start.getX() + .5, start.getY() + .125, start.getZ() + .5);
		UUID id = cart.getUuid();
		if (!label.isEmpty()) cart.setStack(0, Construction.tag(label, 1));
		cart.setStack(2, new ItemStack(Items.STONE_BUTTON, 20));
		cart.setStack(10, new ItemStack(Items.DIAMOND, 4));
		cart.setVelocity(in.getOffsetX() * .35, 0, in.getOffsetZ() * .35);
		boolean[] checked = {false};
		context.runAtTick(begin, () -> context.assertTrue(w.spawnEntity(cart), "无法生成测试矿车"));
		context.runAtTick(begin + deadline + 1, () -> context.assertTrue(checked[0], "矿车异常消失 " + entrance + label));
		for (int tick = 52; tick <= deadline; tick++) {
			final int elapsed = tick;
			context.runAtTick(begin + tick, () -> {
				if (!cart.isAlive()) return;
				BlockPos offset = cart.getBlockPos().subtract(center);
				boolean passed = Math.max(Math.abs(offset.getX()), Math.abs(offset.getZ())) >= 14;
				if (!passed && elapsed < deadline) return;
				boolean returned = label.isEmpty() ? cart.count(Items.NAME_TAG) == 0 :
						cart.count(Items.NAME_TAG) == 1 && cart.containsAny(s -> ItemStack.areEqual(s, Construction.tag(label, 1)));
				boolean cargo = cart.count(Items.DIAMOND) == 4 && cart.count(Items.STONE_BUTTON) == 20;
				boolean correct = offset.equals(BlockPos.ORIGIN.offset(expected, 14).offset(expected.rotateYClockwise()));
				checked[0] = true;
				List<String> tags = new ArrayList<>();
				for (int slot = 0; slot < cart.size(); slot++) {
					var stack = cart.getStack(slot);
					if (stack.isOf(Items.NAME_TAG)) tags.add(stack.getName().getString() + "×" + stack.getCount());
				}
				String observation = center.getY() + " " + entrance + " " + (label.isEmpty() ? "无牌" : label) + " → " + offset.toShortString() +
						" 预期 " + expected + " 牌 " + tags + " 货 " + cargo + " 发车 " + begin + " 用时 " + elapsed;
				Zongheng.LOGGER.info("GameTest {}", observation);
				if (!id.equals(cart.getUuid()) || !correct || !returned || !cargo) failures.add(observation);
				cart.discard();
			});
		}
		return cart;
	}
}
