package zongheng.modid.template;

import net.minecraft.block.*;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.EmptyBlockView;

import java.util.Map;
import java.util.Set;

/** The same rules apply to server imports, previews, deductions and refunds. */
public final class Material {
	private static final Set<Block> SAFE_BLOCK_ENTITIES = Set.of(
			Blocks.HOPPER, Blocks.BARREL, Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.DISPENSER,
			Blocks.DROPPER, Blocks.LECTERN, Blocks.COMPARATOR, Blocks.FURNACE, Blocks.BLAST_FURNACE,
			Blocks.SMOKER, Blocks.DAYLIGHT_DETECTOR);
	private static final Set<Block> FORBIDDEN = Set.of(
			Blocks.TNT, Blocks.BEDROCK, Blocks.BARRIER, Blocks.LIGHT, Blocks.STRUCTURE_VOID,
			Blocks.REINFORCED_DEEPSLATE, Blocks.END_PORTAL_FRAME, Blocks.FARMLAND, Blocks.DIRT_PATH,
			Blocks.BUDDING_AMETHYST, Blocks.FROSTED_ICE, Blocks.POWDER_SNOW, Blocks.DRAGON_EGG,
			Blocks.SUSPICIOUS_GRAVEL, Blocks.SUSPICIOUS_SAND, Blocks.RESPAWN_ANCHOR, Blocks.CAKE,
			Blocks.SCULK_SHRIEKER, Blocks.BUBBLE_COLUMN, Blocks.LAVA);

	private Material() {}

	/** Same upper rim condition as AbstractRailBlock.canPlaceAt in 1.20.4. */
	public static boolean supportsRail(BlockState state) {
		return state != null && state.isSideSolid(EmptyBlockView.INSTANCE, BlockPos.ORIGIN, Direction.UP, SideShapeType.RIGID);
	}

	public static Item item(BlockState state) {
		if (state.isOf(Blocks.REDSTONE_WIRE)) return Items.REDSTONE;
		if (state.isOf(Blocks.TRIPWIRE)) return Items.STRING;
		return state.getBlock().asItem();
	}

	public static int count(BlockState state) {
		if (state.getBlock() instanceof MultifaceGrowthBlock) {
			int faces = MultifaceGrowthBlock.collectDirections(state).size();
			if (faces == 0) throw new IllegalArgumentException("多面附着方块没有有效附着面");
			return faces;
		}
		if (state.getBlock() instanceof DoorBlock && state.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return 0;
		if (state.contains(Properties.SLAB_TYPE) && state.get(Properties.SLAB_TYPE) == SlabType.DOUBLE) return 2;
		if (state.contains(Properties.CANDLES)) return state.get(Properties.CANDLES);
		if (state.contains(Properties.LAYERS)) return state.get(Properties.LAYERS);
		if (state.contains(Properties.PICKLES)) return state.get(Properties.PICKLES);
		if (state.contains(Properties.EGGS)) return state.get(Properties.EGGS);
		return 1;
	}

	public static Map<Item, Integer> extra(BlockState state) {
		// One cake guarantees one level. The comparator reference on the junction
		// would otherwise disappear and the composter would contain free material.
		if (state.isOf(Blocks.COMPOSTER) && state.get(ComposterBlock.LEVEL) > 0) {
			return Map.of(Items.CAKE, state.get(ComposterBlock.LEVEL));
		}
		return Map.of();
	}

	public static boolean machine(BlockState state) {
		Block block = state.getBlock();
		return block instanceof AbstractRedstoneGateBlock || block instanceof HopperBlock ||
				block instanceof RedstoneWireBlock || block instanceof PistonBlock ||
				block instanceof ObserverBlock || block instanceof DispenserBlock ||
				block instanceof RedstoneTorchBlock || block instanceof TripwireHookBlock ||
				block instanceof NoteBlock || block instanceof DetectorRailBlock;
	}

	static void validate(BlockState state) {
		Block block = state.getBlock();
		var id = Registries.BLOCK.getId(block);
		if (!"minecraft".equals(id.getNamespace()) || FORBIDDEN.contains(block) ||
				block instanceof InfestedBlock || block instanceof PlantBlock || block instanceof BedBlock ||
				block instanceof CandleCakeBlock ||
				block instanceof AbstractCauldronBlock && block != Blocks.CAULDRON ||
				state.hasBlockEntity() && !(block instanceof AbstractSignBlock) && !SAFE_BLOCK_ENTITIES.contains(block) ||
				state.contains(Properties.WATERLOGGED) && state.get(Properties.WATERLOGGED) ||
				state.contains(Properties.EXTENDED) && state.get(Properties.EXTENDED) ||
				state.contains(Properties.HAS_BOOK) && state.get(Properties.HAS_BOOK) ||
				state.isOf(Blocks.COMPOSTER) && state.get(ComposterBlock.LEVEL) > 7 ||
				item(state) == Items.AIR || item(state) == Items.WATER_BUCKET || item(state) == Items.LAVA_BUCKET) {
			throw new IllegalArgumentException("禁用或无法安全计价的方块 " + id);
		}
		count(state);
	}

	static void validatePairs(Map<BlockPos, BlockState> blocks) {
		blocks.forEach((pos, state) -> {
			if (!(state.getBlock() instanceof DoorBlock)) return;
			boolean lower = state.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;
			BlockState other = state.with(Properties.DOUBLE_BLOCK_HALF, lower ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER);
			if (blocks.get(lower ? pos.up() : pos.down()) != other) {
				throw new IllegalArgumentException("门的上下半部不匹配 " + pos.toShortString());
			}
		});
	}
}
