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
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.StateRotation;
import zongheng.modid.template.Material;
import zongheng.modid.template.Templates;

import java.util.*;

/** Four independent copies at separate elevations, one approaching cart per copy. */
public final class JunctionGameTests implements FabricGameTest {
	private static final List<Direction> ENTRANCES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	private static final List<String> LABELS = List.of("", "南湖直行", "南湖左转", "南湖右转", "西湖左转");
	private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS;

	@GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 3550, batchId = "zongheng_junction")
	public void checkEveryEntranceAndDestination(TestContext context) {
		ServerWorld world = context.getWorld();
		BlockPos origin = context.getAbsolutePos(new BlockPos(4, 0, 4)).withY(112);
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
			int start = 870;
			for (var entrance : ENTRANCES) {
				for (String label : LABELS) {
					trial(context, center, entrance, label, failures, start);
					start += 110;
				}
			}
			trial(context, center, Direction.WEST, "南湖左转", failures, start);
			trial(context, center, Direction.WEST, "南湖右转", failures, start + 55);
			context.runAtTick(3300, () -> {
				for (var f : plan.filters()) {
					if (!(world.getBlockEntity(f.pos()) instanceof HopperBlockEntity hopper) || !Construction.settled(hopper, f.label())) {
						failures.add("通车后未复位 " + f.pos().toShortString());
					}
				}
			});
		}
		context.runAtTick(3400, () -> {
			for (var chunk : chunks) world.setChunkForced(chunk.x, chunk.z, false);
			context.assertTrue(failures.isEmpty(), failures.toString());
			context.complete();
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

	private static void trial(TestContext context, BlockPos center, Direction entrance, String label, List<String> failures, int begin) {
		Direction in = entrance.getOpposite();
		Direction expected = switch (label) {
			case "南湖左转" -> in.rotateYCounterclockwise();
			case "南湖右转" -> in.rotateYClockwise();
			default -> in;
		};
		BlockPos start = center.offset(entrance, 18).offset(in.rotateYClockwise());
		var w = context.getWorld();
		ChestMinecartEntity cart = new ChestMinecartEntity(w, start.getX() + .5, start.getY() + .125, start.getZ() + .5);
		if (!label.isEmpty()) cart.setStack(0, Construction.tag(label, 1));
		cart.setStack(2, new ItemStack(Items.STONE_BUTTON, 20));
		cart.setStack(10, new ItemStack(Items.DIAMOND, 4));
		cart.setVelocity(in.getOffsetX() * .35, 0, in.getOffsetZ() * .35);
		boolean[] checked = {false};
		context.runAtTick(begin, () -> context.assertTrue(w.spawnEntity(cart), "无法生成测试矿车"));
		context.runAtTick(begin + 106, () -> context.assertTrue(checked[0], "矿车异常消失 " + entrance + label));
		for (int tick = 52; tick <= 105; tick++) {
			final int elapsed = tick;
			context.runAtTick(begin + tick, () -> {
				if (!cart.isAlive()) return;
				BlockPos offset = cart.getBlockPos().subtract(center);
				boolean passed = Math.max(Math.abs(offset.getX()), Math.abs(offset.getZ())) >= 14;
				if (!passed && elapsed < 105) return;
				boolean returned = label.isEmpty() ? cart.count(Items.NAME_TAG) == 0 :
						cart.count(Items.NAME_TAG) == 1 && cart.containsAny(s -> ItemStack.areEqual(s, Construction.tag(label, 1)));
				boolean cargo = cart.count(Items.DIAMOND) == 4 && cart.count(Items.STONE_BUTTON) == 20;
				boolean correct = offset.equals(BlockPos.ORIGIN.offset(expected, 14).offset(expected.rotateYClockwise()));
				checked[0] = true;
				String observation = center.getY() + " " + entrance + " " + (label.isEmpty() ? "无牌" : label) + " → " + offset.toShortString() +
						" 预期 " + expected + " 牌 " + returned + " 货 " + cargo;
				Zongheng.LOGGER.info("GameTest {}", observation);
				if (!correct || !returned || !cargo) failures.add(observation);
				cart.discard();
			});
		}
	}
}
