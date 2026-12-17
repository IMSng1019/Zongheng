package zongheng.modid.template;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.plan.StateRotation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Only a complete, unmodified copy of the known machine can be initialized. */
final class Junction {
	private static final List<String> LABELS = List.of("直行", "左转", "右转");
	private static final BlockPos PIVOT = new BlockPos(12, 0, 12);

	private Junction() {}

	static boolean looksStandard(Analysis a) {
		var size = a.region.size();
		if (size.getX() != 25 || size.getY() != 7 || size.getZ() != 25) return false;
		// A damaged copy must not silently lose its filter kit and pricing.
		for (var original : Reference.MACHINES) {
			int common = 0;
			for (var cell : original.entrySet()) {
				if (a.blocks.get(cell.getKey()) == cell.getValue() && ++common >= 1200) return true;
			}
		}
		return false;
	}

	static boolean matches(Map<BlockPos, BlockState> blocks) {
		return Reference.MACHINES.contains(blocks);
	}

	static Map<BlockPos, String> filters(Template template) {
		if (template.sizeX() != 25 || template.sizeY() != 7 || template.sizeZ() != 25 ||
				template.ports().size() != 4 || template.blocks().size() != 1532) return Map.of();
		if (!matches(template.blocks())) return Map.of();
		Map<BlockPos, String> result = new LinkedHashMap<>();
		for (Port port : template.ports()) {
			if (port.center().getY() != 6 || !port.center().offset(port.outward(), -12).equals(PIVOT.up(6))) return Map.of();
			for (int i = 0; i < LABELS.size(); i++) {
				BlockPos rail = port.incoming().offset(port.outward(), -i);
				if (!(template.blocks().get(rail).getBlock() instanceof AbstractRailBlock) ||
						!template.blocks().get(rail.down()).isOf(Blocks.HOPPER) ||
						!template.blocks().get(rail.down(2)).isOf(Blocks.HOPPER)) return Map.of();
				result.put(rail.down(), LABELS.get(i));
			}
		}
		return result.size() == 12 ? Map.copyOf(result) : Map.of();
	}

	private static final class Reference {
		static final List<Map<BlockPos, BlockState>> MACHINES = variants();

		private static List<Map<BlockPos, BlockState>> variants() {
			String file = "红石路口（默认直行）.litematic";
			var blocks = new BlueprintReader().read(file, Templates.resource(file)).get(0).blocks();
			List<Map<BlockPos, BlockState>> variants = new java.util.ArrayList<>();
			for (BlockRotation rotation : BlockRotation.values()) {
				Map<BlockPos, BlockState> rotated = new LinkedHashMap<>();
				blocks.forEach((p, s) -> rotated.put(p.subtract(PIVOT).rotate(rotation).add(PIVOT), StateRotation.rotate(s, rotation)));
				variants.add(rotated);
			}
			return variants;
		}
	}
}
