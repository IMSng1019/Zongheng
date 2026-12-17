package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.entity.vehicle.BoatEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class IceGameTests implements FabricGameTest {
	@GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 300)
	public void sailBothWidthsThroughTunnelAndBend(TestContext test) {
		ServerWorld world = test.getWorld();
		BlockPos origin = test.getAbsolutePos(new BlockPos(4, 0, 4)).east(128).withY(258);
		Set<ChunkPos> tickets = new HashSet<>();
		List<Trip> trips = new ArrayList<>();
		for (int width : List.of(5, 7)) {
			BlockPos start = origin.up((width - 5) * 6);
			BlockPos bend = start.east(24);
			BlockPos end = bend.south(20);
			Draft draft = new Draft("冰道试船", "default", width,
					List.of(new Point(start, false, true, ""), new Point(end, false, true, "")), Map.of(), Map.of());
			Plan plan = RoutePlanner.plan(draft, Templates.defaults(),
					(x,z) -> start.getY() + (x >= start.getX()+4 && x <= start.getX()+12 ? 8 : -1), 10000);
			for (Issue issue : plan.issues()) test.assertTrue(!issue.blocking(), width+" 格 "+issue.reason());
			for (Cell cell : plan.cells()) {
				ChunkPos chunk = new ChunkPos(cell.pos());
				if (!world.getForcedChunks().contains(chunk.toLong()) && tickets.add(chunk))
					world.setChunkForced(chunk.x, chunk.z, true);
				if (!cell.state().isAir()) world.setBlockState(cell.pos(), cell.state(),
						Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS);
			}
			for (int i = 0; i <= 24; i++) {
				BlockPos p = start.east(i);
				section(test, p, Direction.SOUTH, width);
				if (i>=4 && i<=12) test.assertTrue(world.getBlockState(p.up(4)).isSolidBlock(world,p.up(4)), "隧道未封顶 "+p);
			}
			for (int i = 0; i <= 20; i++) section(test, bend.south(i), Direction.EAST, width);
			BoatEntity boat = new BoatEntity(world,start.getX()+1.5,start.getY()+1.01,start.getZ()+.5);
			test.assertTrue(world.spawnEntity(boat), "试船生成失败");
			trips.add(new Trip(width,boat,bend,end));
		}
		test.runAtEveryTick(() -> {
			for (Trip trip : trips) trip.steer(test);
			if (trips.stream().allMatch(t -> t.finished)) {
				for (ChunkPos chunk : tickets) world.setChunkForced(chunk.x, chunk.z, false);
				test.complete();
			}
		});
	}

	private static void section(TestContext test, BlockPos center, Direction side, int width) {
		for (int i = -width/2; i <= width/2; i++) {
			BlockPos p = center.offset(side,i);
			test.assertTrue(test.getWorld().getBlockState(p).isOf(Blocks.BLUE_ICE), width+" 格冰面缺口 "+p);
			for (int dy=1; dy<=3; dy++) test.assertTrue(test.getWorld().isAir(p.up(dy)), width+" 格通道净空不足 "+p.up(dy));
		}
	}

	/** Give the unmanned boat a steering impulse. Vanilla ticks handle motion, friction and collisions. */
	private static final class Trip {
		final int width;
		final BoatEntity boat;
		final BlockPos bend, end;
		boolean finished;

		Trip(int width, BoatEntity boat, BlockPos bend, BlockPos end) {
			this.width=width;
			this.boat=boat;
			this.bend=bend;
			this.end=end;
		}

		void steer(TestContext test) {
			if (finished) return;
			test.assertTrue(!boat.isRemoved() && Math.abs(boat.getY()-end.getY()-1)<.25, "船离开冰面 "+boat.getPos());
			test.assertTrue(!boat.horizontalCollision, "试船碰撞 "+boat.getPos());
			double dx = bend.getX()+.5-boat.getX();
			double dz = end.getZ()+.5-boat.getZ();
			if (Math.abs(dx)<.5 && dz<1.5) {
				finished=true;
				Zongheng.LOGGER.info("GameTest {} 格冰船通过直道、隧道及直角弯，抵达 {}",width,boat.getPos());
				boat.discard();
				return;
			}
			double vx = Math.max(-.32,Math.min(.32,dx));
			double vz = dx<.85 ? .32 : 0;
			boat.setYaw((float)Math.toDegrees(Math.atan2(-vx,vz)));
			boat.setVelocity(vx,boat.getVelocity().y,vz);
		}
	}
}
