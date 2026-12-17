package zongheng.modid;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Model {
	public record Point(BlockPos pos, boolean station, boolean xFirst, String junction) {}
	public record Draft(String title, String preset, int width, List<Point> points, Map<String,String> choices, Map<Long,String> names) {}
	public record Cell(BlockPos pos, BlockState state, String source, boolean derived, boolean pier) {}
	public record Issue(BlockPos pos, String reason, boolean blocking) {}
	public record Filter(BlockPos pos, String label) {}
	public record Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
			List<BlockPos> junctions, Map<String,Integer> extensionCost, Map<Long,List<BlockPos>> stationStops) {
		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
				List<BlockPos> junctions, Map<String,Integer> extensionCost) {
			this(cells, issues, filters, centers, supports, junctions, extensionCost, Map.of());
		}

		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports,
				List<BlockPos> junctions) {
			this(cells, issues, filters, centers, supports, junctions, Map.of());
		}

		public Plan(List<Cell> cells, List<Issue> issues, List<Filter> filters, List<BlockPos> centers, List<BlockPos> supports) {
			this(cells, issues, filters, centers, supports, List.of());
		}

		public Plan {
			if (junctions == null) junctions = List.of();
			if (extensionCost == null) extensionCost = Map.of();
			if (stationStops == null) stationStops = Map.of();
		}
	}

	public enum Action {
		LIST, GET, PREVIEW, SAVE, SUBMIT, APPROVE, AMEND, RETURN, REJECT, ACCEPT, INVITE, GIVE, CHECK,
		START, PAUSE, CANCEL, CLAIM, TAG, VERIFY, RETIRE, UPLOAD, DOWNLOAD, PUBLISH, ALLOW, DENY
	}
	public enum Stage {
		DRAFT, REVIEW, RETURNED, REJECTED, WAITING, READY, BUILDING, PAUSED, BUILT, LOADED, OPEN, CANCELLED, RETIRED
	}
	// id = project or preset id. text = comment, invited name, tag label or upload title.
	public record Request(Action action, String id, int version, Draft draft, String text, Map<String,byte[]> files, List<String> edits) {}
	public record Preset(String id, String title, String owner, int version, boolean published, boolean pending, boolean mine) {}
	public record Summary(String id, String owner, String dimension, Draft draft, int version, Stage stage, boolean mine, boolean invited,
		String note, String atp, int completed, int total) {}
	// Material keys are item IDs. Positions in sets are BlockPos.asLong().
	public record View(Summary info, Plan plan, Draft before, Map<String,Integer> previous, Map<String,Integer> need,
		Map<String,Integer> given, Map<String,Integer> mine, Set<Long> keep, Set<Long> blocked, Set<Long> unknown,
		Set<Long> underwater, int added, int released, List<Cell> beforeCells) {}
	public record Reply(Action action, String message, boolean op, List<Summary> projects, List<Preset> presets, View view,
		Map<String,Integer> refunds, Map<String,byte[]> files, List<String> edits) {}
}
