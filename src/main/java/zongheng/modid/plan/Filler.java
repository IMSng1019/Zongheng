package zongheng.modid.plan;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

/** Select only complete cross-sections. The base piece always stays immutable. */
final class Filler {
	private final Profile profile;
	private final Direction across;
	private final int[] power, poweredRails, lamps, gaps;
	private final Map<Integer, Integer> starts = new HashMap<>();
	final int period;

	Filler(Profile profile) {
		this.profile = profile;
		int n = profile.length;
		int selected = profile.piece.t.repeat();
		period = selected > 0 && selected < n ? selected : n;
		across = profile.exit.outward().rotateYClockwise();
		power = new int[n + 1];
		poweredRails = new int[n + 1];
		lamps = new int[n + 1];
		gaps = new int[n + 1];
		for (int i = 0; i < n; i++) {
			power[i + 1] = power[i];
			poweredRails[i + 1] = poweredRails[i];
			lamps[i + 1] = lamps[i];
			gaps[i + 1] = gaps[i];
			for (var entry : profile.slices.get(i)) {
				BlockState s = entry.getValue();
				if (s.isOf(Blocks.REDSTONE_BLOCK) || s.isOf(Blocks.LEVER) && s.get(Properties.POWERED)
						|| s.isOf(Blocks.REDSTONE_TORCH) || s.isOf(Blocks.REDSTONE_WALL_TORCH)) power[i + 1]++;
				if (s.isOf(Blocks.POWERED_RAIL)) poweredRails[i + 1]++;
				if (s.isOf(Blocks.LANTERN) || s.isOf(Blocks.SOUL_LANTERN)) {
					lamps[i + 1]++;
					BlockPos attachment = s.get(Properties.HANGING) ? entry.getKey().up() : entry.getKey().down();
					if (!profile.piece.blocks.containsKey(attachment)) gaps[i + 1]++;
				}
			}
			if (profile.piece.width > 0) {
				for (int side : new int[]{-1,1}) {
					BlockPos edge = profile.axis[i].offset(across, (profile.piece.width / 2 + 1) * side);
					if (!profile.piece.blocks.containsKey(edge.up())) gaps[i + 1]++;
				}
			}
		}
	}

	/** Prefer the original phase when it carries power and any required lamps. */
	int first(int size) {
		return starts.computeIfAbsent(size, this::find);
	}

	private int find(int size) {
		int best = -1, highest = -1;
		for (int i = 0; i + size <= profile.length; i++) {
			int end = i + size;
			if (gaps[end] != gaps[i] || !profile.permits(i, size)) continue;
			if (poweredRails[end] > poweredRails[i] && power[end] == power[i]) continue;
			if (size >= period && lamps[profile.length] > 0 && lamps[end] == lamps[i]) continue;
			int rank = (i % period == 0 ? 2 : 0) + (lamps[end] > lamps[i] ? 1 : 0);
			if (rank > highest) {
				best = i;
				highest = rank;
			}
		}
		return best;
	}
}
