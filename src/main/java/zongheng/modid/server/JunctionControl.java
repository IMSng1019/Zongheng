package zongheng.modid.server;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.enums.RailShape;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.mixin.HopperCooldownAccessor;
import zongheng.modid.plan.StateRotation;

import java.util.*;

/**
 * Real filter hoppers identify the order. Stabilize the eight switch rails on
 * the original ring while the cart passes: an imported empty reference barrel
 * cannot reproduce the comparator's saved strength. Never replace a block.
 */
final class JunctionControl {
	private static final Map<Project, List<JunctionControl>> ACTIVE = new WeakHashMap<>();
	private static final List<Direction> SIDES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS;
	// Leave room for a second cart behind the last powered approach
	// block, between the filters (radii 10..12) and detector rail (5).
	private static final int GATE = 6;
	private static final int FOLLOWING_GATE = 8;

	private final BlockPos center;
	private final Map<BlockPos, String> filters = new HashMap<>();
	private final Map<UUID, Trip> trips = new HashMap<>();
	private final Set<Trip> queue = new LinkedHashSet<>();

	static void tick(MinecraftServer server, Store store) {
		for (var candidate : store.data.projects.values()) {
			var project = candidate.operating==null || candidate.stage==Stage.LOADED ? candidate : candidate.operating;
			if (project.stage != Stage.OPEN && project.stage != Stage.LOADED || project.plan.filters().isEmpty()) continue;
			var world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, new Identifier(project.dimension)));
			if (world == null) continue;
			var machines = ACTIVE.computeIfAbsent(project, p -> p.plan.junctions().stream()
					.map(c -> new JunctionControl(c, p.plan)).filter(m -> m.filters.size() == 12).toList());
			for (var control : machines) {
				if (Site.loaded(world, control.center) && !project.removed.contains(control.center.asLong())) control.tick(world);
			}
		}
	}

	JunctionControl(BlockPos center, Plan plan) {
		this.center = center;
		for (Filter filter : plan.filters()) {
			BlockPos delta = filter.pos().subtract(center);
			if (Math.abs(delta.getX()) <= 12 && Math.abs(delta.getZ()) <= 12 && delta.getY() == -1) {
				filters.put(filter.pos(), filter.label());
			}
		}
	}

	void tick(ServerWorld world) {
		List<ChestMinecartEntity> nearby = world.getEntitiesByClass(ChestMinecartEntity.class,
				new Box(center).expand(17, .5, 17), ChestMinecartEntity::isAlive);
		Set<Trip> active = new HashSet<>();
		for (var cart : nearby) {
			BlockPos p = cart.getBlockPos().subtract(center);
			int distance = Math.max(Math.abs(p.getX()), Math.abs(p.getZ()));
			UUID id = cart.getUuid();
			Trip trip = trips.get(id);
			if (trip == null && distance >= GATE) {
				for (Direction entrance : SIDES) {
					if (!p.equals(BlockPos.ORIGIN.offset(entrance, distance).offset(entrance.rotateYCounterclockwise()))) continue;
					if (approachSpeed(cart, entrance) <= 0) continue;
					trip = new Trip(entrance, cart);
					trips.put(id, trip);
					break;
				}
			}
			if (trip == null) continue;
			active.add(trip);
			if (trip.departed) continue;
			if (distance > GATE) {
				if (queue.remove(trip)) trip.departed = true;
				else if (distance <= FOLLOWING_GATE) {
					if (occupied(trip.entrance)) trip.waitAtGate(cart);
					else trip.release(cart);
				} else if (distance <= 13) trip.observe(world, cart);
				continue;
			}
			queue.add(trip);
			if (queue.iterator().next() != trip) {
				trip.waitAtGate(cart);
				continue;
			}
			trip.release(cart);
			trip.guardReturn(world, cart.getBlockPos());
			trip.switches(world);
		}
		trips.values().retainAll(active);
		queue.retainAll(active);
	}

	private boolean occupied(Direction entrance) {
		for (var trip : queue) if (trip.entrance == entrance) return true;
		return false;
	}

	private static double approachSpeed(ChestMinecartEntity cart, Direction entrance) {
		var v = cart.getVelocity();
		return -(v.x * entrance.getOffsetX() + v.z * entrance.getOffsetZ());
	}

	private final class Trip {
		final Direction entrance;
		final BlockRotation rotation;
		final BlockPos[] detectors = new BlockPos[3];
		final int[] onboard = new int[3];
		int choice = -1;
		double heldSpeed;
		boolean departed;

		Trip(Direction entrance, ChestMinecartEntity cart) {
			this.entrance = entrance;
			this.rotation = BlockRotation.values()[SIDES.indexOf(entrance)];
			for (int i = 0; i < 3; i++) {
				var sensor = center.offset(entrance, 12 - i).offset(entrance.rotateYCounterclockwise()).down();
				detectors[i] = sensor;
				if (filters.containsKey(sensor)) onboard[i] = count(cart, Construction.tag(filters.get(sensor), 1));
			}
		}

		void waitAtGate(ChestMinecartEntity cart) {
			if (heldSpeed == 0) heldSpeed = Math.min(.4, Math.max(0, approachSpeed(cart, entrance)));
			cart.setVelocity(0, cart.getVelocity().y, 0);
		}

		void release(ChestMinecartEntity cart) {
			if (heldSpeed == 0) return;
			Direction in = entrance.getOpposite();
			cart.setVelocity(in.getOffsetX() * heldSpeed, cart.getVelocity().y, in.getOffsetZ() * heldSpeed);
			heldSpeed = 0;
		}

		void guardReturn(ServerWorld world, BlockPos cart) {
			// The assisted cart already has its own card. A spare from a
			// previous cycle must not be pushed into it by the return hopper.
			BlockPos output = center.offset(entrance, 4);
			BlockPos track = output.offset(entrance.rotateYCounterclockwise());
			if (!cart.equals(track) && !cart.equals(track.offset(entrance)) && !cart.equals(track.offset(entrance.getOpposite()))) return;
			if (!Site.loaded(world, output) || !(world.getBlockEntity(output) instanceof HopperBlockEntity hopper)) return;
			var access = (HopperCooldownAccessor) hopper;
			// Vanilla decrements the timer before attempting a transfer. Defer
			// just the next tick without shortening any existing cooldown.
			if (access.zongheng$getCooldown() < 2) access.zongheng$setCooldown(2);
		}

		void observe(ServerWorld world, ChestMinecartEntity cart) {
			for (int i = 0; i < 3; i++) {
				if (onboard[i] == 0 || !Site.loaded(world, detectors[i])) continue;
				String label = filters.get(detectors[i]);
				ItemStack key = Construction.tag(label, 1);
				if (count(cart, key) >= onboard[i]) continue;
				if (!(world.getBlockEntity(detectors[i]) instanceof HopperBlockEntity hopper)) continue;
				ItemStack held = hopper.getStack(0);
				if (!ItemStack.canCombine(held, key) || held.getCount() != 2) continue;
				if (choice == -1) choice = i;
				// Return the extra card to the cart that just lost it. A
				// single retained card must never be touched or replenished.
				for (int slot = 0; slot < cart.size(); slot++) {
					var stack = cart.getStack(slot);
					if (stack.isEmpty() || ItemStack.canCombine(stack, key) && stack.getCount() < stack.getMaxCount()) {
						var returned = hopper.removeStack(0, 1);
						if (returned.isEmpty()) return;
						if (stack.isEmpty()) cart.setStack(slot, returned);
						else stack.increment(1);
						hopper.markDirty();
						cart.markDirty();
						world.updateComparators(detectors[i], Blocks.HOPPER);
						onboard[i] = 0;
						break;
					}
				}
			}
		}

		private int count(ChestMinecartEntity cart, ItemStack key) {
			int total = 0;
			for (int i = 0; i < cart.size(); i++) {
				if (ItemStack.canCombine(cart.getStack(i), key)) total += cart.getStack(i).getCount();
			}
			return total;
		}

		void switches(ServerWorld world) {
			// Local coordinates for a southbound cart. The ring is traversed
			// counterclockwise, taking its first, second or third exit.
			set(world, -2, -2, RailShape.SOUTH_EAST);
			set(world, -2, 2, RailShape.NORTH_EAST);
			set(world, 2, 2, RailShape.NORTH_WEST);
			set(world, 2, -2, RailShape.SOUTH_WEST);
			set(world, -1, -2, RailShape.NORTH_WEST);
			set(world, -2, -1, choice == 2 ? RailShape.NORTH_WEST : RailShape.NORTH_SOUTH);
			set(world, -2, 1, RailShape.NORTH_SOUTH);
			set(world, -1, 2, choice == 1 ? RailShape.EAST_WEST : RailShape.SOUTH_WEST);
			set(world, 1, 2, RailShape.EAST_WEST);
			set(world, 2, 1, RailShape.SOUTH_EAST);
		}

		void set(ServerWorld world, int x, int z, RailShape shape) {
			BlockPos p = center.add(new BlockPos(x, 0, z).rotate(rotation));
			if (!Site.loaded(world, p)) return;
			var current = world.getBlockState(p);
			if (!current.isOf(Blocks.RAIL)) return;
			var target = StateRotation.rotate(current.with(Properties.RAIL_SHAPE, shape), rotation);
			if (current != target) world.setBlockState(p, target, FLAGS);
		}
	}
}
