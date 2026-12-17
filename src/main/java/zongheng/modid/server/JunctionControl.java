package zongheng.modid.server;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.enums.RailShape;
import net.minecraft.entity.vehicle.ChestMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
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
import zongheng.modid.CartJourney;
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
	private static final List<Direction> SIDES = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
	private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE | Block.SKIP_DROPS;
	// Leave room for a second cart behind the last powered approach
	// block, between the filters (radii 10..12) and detector rail (5).
	private static final int GATE = 6;
	private static final int FOLLOWING_GATE = 8;

	private final BlockPos center;
	private Map<BlockPos, String> filters;
	private long lastRound, lastOrder;
	private final Map<UUID, Trip> trips = new HashMap<>();
	private final Set<Trip> queue = new TreeSet<>(Comparator.comparingLong((Trip t) -> t.order).thenComparing(t -> t.id));

	private record Location(String dimension, BlockPos center) {}
	private record Machine(Location location, Map<BlockPos,String> labels) {}
	private record Layout(Plan plan, List<Machine> machines) {}
	private record Traffic(int waiting, List<BlockPos> jams) {}
	private static final Map<Store, Dispatch> NETWORKS = new WeakHashMap<>();
	private static final Map<Project, Traffic> REPORTS = Collections.synchronizedMap(new WeakHashMap<>());

	private static final class Dispatch {
		private final Map<Project, Layout> layouts = new WeakHashMap<>();
		private final Map<Location, JunctionControl> controls = new HashMap<>();
		private long round;

		private List<Machine> machines(Project project) {
			var prior = layouts.get(project);
			if (prior != null && prior.plan == project.plan) return prior.machines;
			var machines = new ArrayList<Machine>();
			for (var center : project.plan.junctions()) {
				var labels = filters(project.plan, center);
				if (labels.size() == 12) machines.add(new Machine(new Location(project.dimension, center), labels));
			}
			layouts.put(project, new Layout(project.plan, machines));
			return machines;
		}

		private void visit(MinecraftServer server, Project project, List<JunctionControl> shared) {
			if (project.stage != Stage.OPEN && project.stage != Stage.LOADED || project.plan.filters().isEmpty()) return;
			for (var machine : machines(project)) {
				Location loc = machine.location;
				if (project.removed.contains(loc.center.asLong())) continue;
				var control = controls.computeIfAbsent(loc, key -> new JunctionControl(key.center, machine.labels));
				if (control.lastRound == round) continue;
				control.lastRound = round;
				var world = world(server, loc);
				if (world == null || !Site.loaded(world, loc.center)) continue;
				// A cart already over a filter keeps its own detector labels.
				control.filters = machine.labels;
				control.tick(world);
				shared.add(control);
			}
		}

		// Independent project versions may reference the same physical machine.
		// Visit the open version first, then any *additional* test junctions.
		void tick(MinecraftServer server, Store store) {
			round++;
			var shared = new ArrayList<JunctionControl>();
			for (var p : store.data.projects.values()) {
				shared.clear();
				if (p.operating != null) {
					visit(server, p.operating, shared);
					report(p.operating, shared);
				}
				visit(server, p, shared);
				report(p, shared);
			}
			// A retired approach accepts no new traffic but releases existing
			// waiters in order instead of leaving their velocity at zero.
			for (var it = controls.entrySet().iterator(); it.hasNext();) {
				var entry = it.next();
				var control = entry.getValue();
				if (control.lastRound == round) continue;
				if (!control.trips.isEmpty()) {
					var world = world(server, entry.getKey());
					if (world != null && Site.loaded(world, control.center)) control.tick(world, false);
				}
				if (control.trips.isEmpty()) it.remove();
			}
		}

		private static ServerWorld world(MinecraftServer server, Location location) {
			return server.getWorld(RegistryKey.of(RegistryKeys.WORLD, new Identifier(location.dimension)));
		}
	}

	private static void report(Project project, List<JunctionControl> controls) {
		if (controls.isEmpty()) {
			REPORTS.remove(project);
			return;
		}
		int waiting = 0;
		var blocked = new ArrayList<BlockPos>();
		for (var control : controls) {
			boolean jammed = false;
			for (var trip : control.trips.values()) {
				if (trip.departed) continue;
				if (trip.heldSpeed > 0) waiting++;
				if (trip.still >= (trip.heldSpeed > 0 ? 120 : 60)) jammed = true;
			}
			if (jammed) blocked.add(control.center);
		}
		REPORTS.put(project, new Traffic(waiting, List.copyOf(blocked)));
	}

	static String status(Project project) {
		var traffic = REPORTS.get(project);
		return traffic == null ? "" : "候车 " + traffic.waiting + " · 拥堵 " + traffic.jams.size();
	}

	static List<BlockPos> jams(Project project) {
		var traffic = REPORTS.get(project);
		return traffic == null ? List.of() : traffic.jams;
	}

	static void tick(MinecraftServer server, Store store) {
		NETWORKS.computeIfAbsent(store, ignored -> new Dispatch()).tick(server, store);
	}

	// Only the verified four-port template emits this exact array of
	// 12 filters. The source/filename is intentionally not consulted.
	private static int detector(BlockPos center, BlockPos pos) {
		if (pos.getY() != center.getY() - 1) return -1;
		int x = pos.getX() - center.getX(), z = pos.getZ() - center.getZ();
		if (x == -1 && z <= -10 && z >= -12) return 12 + z;
		if (z == -1 && x >= 10 && x <= 12) return 3 + (12 - x);
		if (x == 1 && z >= 10 && z <= 12) return 6 + (12 - z);
		if (z == 1 && x <= -10 && x >= -12) return 9 + (12 + x);
		return -1;
	}

	private static Map<BlockPos,String> filters(Plan plan, BlockPos center) {
		var result = new HashMap<BlockPos,String>();
		for (Filter f : plan.filters()) if (detector(center, f.pos()) >= 0) result.put(f.pos(), f.label());
		return result;
	}

	static boolean standard(Plan plan, BlockPos center) {
		if (plan.filters().size() < 12) return false;
		int mask = 0;
		for (Filter f : plan.filters()) {
			int index = detector(center, f.pos());
			if (index >= 0) mask |= 1 << index;
			if (mask == 0xfff) return true;
		}
		return false;
	}

	JunctionControl(BlockPos center, Plan plan) {
		this(center, filters(plan, center));
	}

	private JunctionControl(BlockPos center, Map<BlockPos,String> filters) {
		this.center = center;
		this.filters = filters;
	}

	void tick(ServerWorld world) {
		tick(world, true);
	}

	private void tick(ServerWorld world, boolean accepting) {
		List<ChestMinecartEntity> nearby = world.getEntitiesByClass(ChestMinecartEntity.class,
				new Box(center).expand(17, .5, 17), ChestMinecartEntity::isAlive);
		// Rebuild the complete queue first. Entity iteration after a chunk
		// load is not a reliable indication of original arrival order.
		for (var cart : nearby) {
			if (!trips.containsKey(cart.getUuid())) restore(world, cart);
		}
		Set<Trip> active = new HashSet<>();
		for (var cart : nearby) {
			BlockPos p = cart.getBlockPos().subtract(center);
			int distance = Math.max(Math.abs(p.getX()), Math.abs(p.getZ()));
			UUID id = cart.getUuid();
			Trip trip = trips.get(id);
			if (trip == null && accepting && distance >= GATE) {
				for (Direction entrance : SIDES) {
					if (!inbound(entrance, p, distance)) continue;
					if (approachSpeed(cart, entrance) <= 0) continue;
					trip = new Trip(entrance, cart);
					trips.put(id, trip);
					trip.save(cart);
					break;
				}
			}
			if (trip == null) continue;
			active.add(trip);
			if (trip.departed) continue;
			trip.still = p.equals(trip.lastPosition) ? Math.min(120, trip.still + 1) : 0;
			trip.lastPosition = p;
			if (distance > GATE) {
				if (queue.remove(trip)) {
					trip.departed = true;
					((CartJourney)cart).zongheng$setTrip(null);
				} else if (distance <= FOLLOWING_GATE) {
					if (occupied(trip.entrance)) trip.waitAtGate(cart);
					else trip.release(cart);
				} else if (distance <= 13) trip.observe(world, cart);
				continue;
			}
			if (trip.order == 0) {
				trip.order = ++lastOrder;
				queue.add(trip);
				trip.save(cart);
			}
			if (queue.iterator().next() != trip || distance == GATE && inbound(trip.entrance, p, distance) && !ready(world)) {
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

	private boolean ready(ServerWorld world) {
		for (int x : new int[]{-GATE, GATE}) for (int z : new int[]{-GATE, GATE}) {
			if (!Site.loaded(world, center.add(x, 0, z))) return false;
		}
		return true;
	}

	private static boolean inbound(Direction entrance, BlockPos pos, int distance) {
		return pos.equals(BlockPos.ORIGIN.offset(entrance, distance).offset(entrance.rotateYCounterclockwise()));
	}

	private void restore(ServerWorld world, ChestMinecartEntity cart) {
		var tag = ((CartJourney)cart).zongheng$getTrip();
		if (tag == null || center.asLong() != tag.getLong("center") ||
				!world.getRegistryKey().getValue().toString().equals(tag.getString("dimension"))) return;
		int side = tag.getInt("side"), choice = tag.getInt("choice");
		int[] counts = tag.getIntArray("counts");
		long order = tag.getLong("order");
		double speed = tag.getDouble("held");
		if (side < 0 || side >= SIDES.size() || choice < -1 || choice > 2 || counts.length != 3
				|| !Double.isFinite(speed) || speed < 0 || speed > .4 || order < 0 || order > Long.MAX_VALUE / 2) return;
		Direction entrance = SIDES.get(side);
		var pos = cart.getBlockPos().subtract(center);
		int distance = Math.max(Math.abs(pos.getX()), Math.abs(pos.getZ()));
		if (order > 0 && distance > GATE || order == 0 && !inbound(entrance, pos, distance)) return;
		if (speed > 0 && (distance < GATE || distance > FOLLOWING_GATE || !inbound(entrance, pos, distance))) return;
		var trip = new Trip(entrance, cart);
		System.arraycopy(counts, 0, trip.onboard, 0, 3);
		trip.order = order;
		trip.choice = choice;
		trip.heldSpeed = speed;
		trips.put(cart.getUuid(), trip);
		if (order != 0) {
			lastOrder = Math.max(order, lastOrder);
			queue.add(trip);
		}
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
		final UUID id;
		final Map<BlockPos,String> labels;
		int still;
		long order;
		BlockPos lastPosition;
		final BlockRotation rotation;
		final BlockPos[] detectors = new BlockPos[3];
		final int[] onboard = new int[3];
		int choice = -1;
		double heldSpeed;
		boolean departed;

		Trip(Direction entrance, ChestMinecartEntity cart) {
			this.entrance = entrance;
			id = cart.getUuid();
			labels = filters;
			this.rotation = BlockRotation.values()[SIDES.indexOf(entrance)];
			for (int i = 0; i < 3; i++) {
				var sensor = center.offset(entrance, 12 - i).offset(entrance.rotateYCounterclockwise()).down();
				detectors[i] = sensor;
				if (filters.containsKey(sensor)) onboard[i] = count(cart, Construction.tag(filters.get(sensor), 1));
			}
		}

		void waitAtGate(ChestMinecartEntity cart) {
			if (heldSpeed == 0) {
				heldSpeed = Math.min(.4, Math.max(0, approachSpeed(cart, entrance)));
				save(cart);
			}
			cart.setVelocity(0, cart.getVelocity().y, 0);
		}

		void release(ChestMinecartEntity cart) {
			if (heldSpeed == 0) return;
			Direction in = entrance.getOpposite();
			cart.setVelocity(in.getOffsetX() * heldSpeed, cart.getVelocity().y, in.getOffsetZ() * heldSpeed);
			heldSpeed = 0;
			save(cart);
		}

		void save(ChestMinecartEntity cart) {
			var tag = new NbtCompound();
			tag.putLong("center", center.asLong());
			tag.putString("dimension", cart.getWorld().getRegistryKey().getValue().toString());
			tag.putInt("side", SIDES.indexOf(entrance));
			tag.putInt("choice", choice);
			tag.putIntArray("counts", onboard.clone());
			tag.putLong("order", order);
			tag.putDouble("held", heldSpeed);
			((CartJourney)cart).zongheng$setTrip(tag);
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
				String label = labels.get(detectors[i]);
				ItemStack key = Construction.tag(label, 1);
				if (count(cart, key) >= onboard[i]) continue;
				if (!(world.getBlockEntity(detectors[i]) instanceof HopperBlockEntity hopper)) continue;
				ItemStack held = hopper.getStack(0);
				if (!ItemStack.canCombine(held, key) || held.getCount() != 2) continue;
				if (choice == -1) {
					choice = i;
					save(cart);
				}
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
						save(cart);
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
