package zongheng.modid.template;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.Terrain;

import java.util.*;

/** Local bench: the same planner as a project, with explicit, bounded test terrain. */
public final class TrialAssembly {
	public enum Test {
		SPLICE("直件相接"), SHORT("余长补齐"), SLOPE("坡底坡顶"), TURN("转角 90°"), STATION("车站接入"),
		CROSS("路口接入"), BRIDGE("跨沟接岸"), TUNNEL("隧道接入");
		public final String label;
		Test(String label) { this.label = label; }
	}

	private TrialAssembly() {}

	private static Point point(BlockPos pos) {
		return new Point(pos, false, true, "");
	}

	public static Plan run(List<Template> set, Template selected, Test test, int size) {
		if (size < 2 || size > 1024) throw new IllegalArgumentException("请指定 2 至 1024 格");
		int width = selected.width() >= 0 ? selected.width() : set.stream()
				.filter(t -> t.kind() == Kind.STRAIGHT && t.width() > 0).mapToInt(Template::width).min().orElse(5);
		Map<String,String> choices = Map.of(selected.kind().name(),selected.name());
		BlockPos zero = new BlockPos(0,64,0);
		int run = Math.max(24, Math.max(selected.sizeX(), selected.sizeZ()) + 4);
		Point a = point(zero.north(run)), b = point(zero.south(run));
		List<Point> route = switch (test) {
			case SPLICE, SHORT -> List.of(point(zero), point(zero.south(size - 1)));
			case SLOPE -> {
				int rise = Math.max(1,selected.rise());
				BlockPos high = zero.south(size - 1).up(rise);
				yield List.of(point(zero.north(10)), point(zero), point(high), point(high.south(10)));
			}
			case TURN -> List.of(a, point(zero), point(zero.east(run)));
			case STATION -> List.of(a, new Point(zero,true,true,""), b);
			case CROSS -> List.of(a,new Point(zero,false,true,selected.kind()==Kind.TEE?"":"试拼"),b);
			case BRIDGE, TUNNEL -> List.of(point(zero.north(8)), point(zero.south(size + 7)));
		};
		Terrain terrain = new Terrain() {
			@Override public int ground(int x, int z) {
				if (test == Test.SLOPE) return z >= size - 1 ? 62 + Math.max(1,selected.rise()) : 62;
				if (z >= 0 && z < size) {
					if (test == Test.BRIDGE) return 43;
					if (test == Test.TUNNEL) return 73;
				}
				return 62;
			}

			@Override public Set<Direction> connections(BlockPos pos, int width) {
				if (test != Test.CROSS || !pos.equals(zero)) return Set.of();
				return selected.kind() == Kind.TEE ? Set.of(Direction.EAST) : Set.of(Direction.EAST,Direction.WEST);
			}
		};
		var draft = new Draft(test.label, "workshop", width, route, choices, Map.of(zero.asLong(),"试拼"));
		return RoutePlanner.plan(draft, set, terrain, 100_000);
	}
}
