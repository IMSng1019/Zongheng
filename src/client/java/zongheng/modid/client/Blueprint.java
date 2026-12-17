package zongheng.modid.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.Heightmap;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.View;
import zongheng.modid.template.Template;

import java.util.*;

import static zongheng.modid.client.ToolScreen.*;

final class Blueprint {
	static final int UNKNOWN = 0xff9babb6, EMPTY = 0xff7dc4fc, KEEP = 0xff96e982, AUTO = 0xffd18afd;
	private final List<Cell> cells;
	private final Map<Long,List<Cell>> chunks = new HashMap<>();
	private final View view;
	private Map<BlockPos,Integer> differences=Map.of();
	private Map<BlockPos,Cell> replaced=Map.of();
	private final List<Cell> visible = new ArrayList<>();
	private boolean sampled;
	private MapCamera.View last;
	Cell hover;

	int size() {
		return cells.size();
	}

	Blueprint(View view) {
		this.view = view;
		this.cells = view.plan().cells();
		for (Cell cell : cells) chunks.computeIfAbsent(new ChunkPos(cell.pos()).toLong(), key -> new ArrayList<>()).add(cell);
	}

	Blueprint(Template template) {
		this.view = null;
		this.cells = new ArrayList<>();
		template.blocks().forEach((pos,state) -> cells.add(new Cell(pos, state, template.name(), false, false)));
	}

	Blueprint(List<Cell> cells) {
		this.view=null;
		this.cells=cells;
	}

	static Blueprint differences(List<Cell> before,List<Cell> after) {
		var delta=new Blueprint(new ArrayList<>());
		delta.differences=new HashMap<>();
		delta.replaced=new HashMap<>();
		Map<BlockPos,Cell> old=new LinkedHashMap<>();
		for (Cell c:before) old.put(c.pos(),c);
		for (Cell c:after) {
			Cell previous=old.remove(c.pos());
			if (previous!=null && previous.state()==c.state() && previous.pier()==c.pier()) continue;
			delta.cells.add(c);
			delta.differences.put(c.pos(),previous==null ? KEEP : GOLD);
			if (previous!=null) delta.replaced.put(c.pos(),previous);
		}
		for (Cell c:old.values()) {
			delta.cells.add(c);
			delta.differences.put(c.pos(),RED);
		}
		return delta;
	}

	int color(Cell cell) {
		if (!differences.isEmpty()) return differences.get(cell.pos());
		if (view != null) {
			long key = cell.pos().asLong();
			if (view.blocked().contains(key)) return RED;
			if (view.unknown().contains(key)) return UNKNOWN;
			if (view.keep().contains(key)) return KEEP;
			if (view.underwater().contains(key)) return 0xff3174ec;
		}
		if (cell.state().isAir()) return EMPTY;
		if (cell.derived()) return AUTO;
		if (cell.state().getBlock() instanceof AbstractRailBlock) return GOLD;
		return cell.pier() ? 0xff53b8d0 : TEAL;
	}

	String description(Cell cell) {
		if (!differences.isEmpty()) {
			Cell was=replaced.get(cell.pos());
			String prefix=was!=null ? was.state().getBlock().getName().getString()+" → "
				: color(cell)==RED ? "撤出 " : "新增 ";
			return prefix+cell.state().getBlock().getName().getString()+" · "+cell.pos().toShortString()+" · "+cell.source();
		}
		String role = switch (color(cell)) {
			case RED -> "需手拆";
			case UNKNOWN -> "待勘察";
			case KEEP -> "保留";
			case AUTO -> "推导";
			case EMPTY -> "净空";
			case 0xff3174ec -> "水下桥墩";
			default -> cell.pier() ? "桥墩" : "放置";
		};
		return role + " · " + cell.state().getBlock().getName().getString() + " · " + cell.source() + " · " + cell.pos().toShortString();
	}

	private void collect(MapCamera cam, int width, int height, int maxY, boolean clearance) {
		var key = cam.view(maxY,clearance);
		if (key.equals(last)) return;
		last = key;
		visible.clear();
		sampled = false;
		double d = cam.zoom * 1.45;
		for (var cell : cells) {
			if (cell.pos().getY() > maxY) continue;
			if (cell.state().isAir() && !clearance && (view==null || !view.blocked().contains(cell.pos().asLong()))) continue;
			int x = cam.px(cell.pos()), y = cam.py(cell.pos());
			if (x > -d && x < width + d && y > HEADER - d && y < HEADER + height + d) visible.add(cell);
		}
		if (visible.size() > 6800) {
			int step = (visible.size() + 6799) / 6800;
			int n = 0;
			for (int i = 0; i < visible.size(); i += step) visible.set(n++, visible.get(i));
			visible.subList(n, visible.size()).clear();
			sampled = true;
		}
		visible.sort(Comparator.comparingDouble(c -> cam.depth(c.pos())));
	}

	@SuppressWarnings("deprecation")
	void render(ToolScreen screen, MapCamera cam, boolean model, int maxY, boolean clearance) {
		DrawContext g = screen.g;
		collect(cam, screen.mapW, screen.mapH, maxY, clearance);
		g.draw(() -> drawVisible(screen, cam, model));
	}

	private void drawVisible(ToolScreen screen, MapCamera cam, boolean model) {
		DrawContext g = screen.g;
		hover = null;
		double r = Math.max(2, cam.zoom * .61);
		boolean detailed = model && cam.zoom >= 5 && visible.size() < 1400;
		var manager = MinecraftClient.getInstance().getBlockRenderManager();
		for (Cell cell : visible) {
			BlockPos p = cell.pos();
			int color = color(cell);
			boolean air = cell.state().isAir();
			if (Math.abs(cam.px(p) - screen.mx) < r && Math.abs(cam.py(p) - screen.my) < r) hover = cell;
			if (detailed && !air) {
				g.getMatrices().push();
				cam.modelTransform(g, p);
				manager.renderBlockAsEntity(cell.state(), g.getMatrices(), g.getVertexConsumers(),
					LightmapTextureManager.MAX_LIGHT_COORDINATE, OverlayTexture.DEFAULT_UV);
				g.getMatrices().pop();
			} else {
				cam.voxel(g, p, air && color != RED ? (color & 0xffffff) | 0x57000000 : color);
			}
		}
		if (sampled) screen.text("缩略显示 · 放大查看方块", 7, HEADER + 26, MUTED);
		if (hover != null) screen.hint = description(hover);
	}

	/** Only visible surface, no world generation or scanning for underground blocks. */
	@SuppressWarnings("deprecation")
	static void surface(ToolScreen screen, MapCamera cam) {
		screen.g.draw(() -> drawSurface(screen,cam));
	}

	private static void drawSurface(ToolScreen screen, MapCamera cam) {
		var world = MinecraftClient.getInstance().world;
		if (world == null) return;
		int stride = Math.max(1, (int) Math.ceil(Math.max(4, Math.max(screen.mapW, screen.mapH) / 68.0) / cam.zoom));
		int n = Math.min(47, (int) Math.ceil(Math.max(screen.mapW, screen.mapH) / (2 * stride * cam.zoom)) + 1);
		int cx = (int) (Math.floor(cam.x / stride) * stride);
		int cz = (int) (Math.floor(cam.z / stride) * stride);
		for (int j = -n; j <= n; j++) for (int i = -n; i <= n; i++) {
			int x = cx + i * stride, z = cz + j * stride;
			if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) continue;
			int top = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z) - 1;
			if (top < world.getBottomY()) continue;
			var pos = new BlockPos(x, top, z);
			var state = world.getBlockState(pos);
			int tint = state.getMapColor(world, pos).color;
			cam.tile(screen.g, pos, stride, 0x39000000 | tint);
		}
	}

	private final GhostRenderer ghosts=new GhostRenderer();

	void project(WorldRenderContext context,boolean clearance,int cut) {
		if (view==null || context.consumers()==null ||
			!context.world().getRegistryKey().getValue().toString().equals(view.info().dimension())) return;
		var eye=context.camera().getPos();
		int cx=(int)Math.floor(eye.x/16),cz=(int)Math.floor(eye.z/16);
		List<List<Cell>> nearby=new ArrayList<>();
		for (int x=cx-3;x<=cx+3;x++) for (int z=cz-3;z<=cz+3;z++) {
			var group=chunks.get(ChunkPos.toLong(x,z));
			if (group!=null) nearby.add(group);
		}
		ghosts.draw(context,view,nearby,clearance,cut);
	}
}
