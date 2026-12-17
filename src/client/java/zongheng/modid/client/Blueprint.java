package zongheng.modid.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.EmptyBlockView;
import zongheng.modid.Model.Plan;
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
	private boolean repair;
	private final Map<BlockPos,List<Cell>> sections=new LinkedHashMap<>();
	private List<BlockPos> bounds=List.of();
	private final Set<BlockPos> anchors=new HashSet<>();
	private final Map<BlockPos,Integer> counts=new HashMap<>();
	private Clip.Range lastRange;
	private final Set<BlockPos> done=new HashSet<>();
	private final List<BlockPos> markers=new ArrayList<>();
	private Map<BlockPos,Integer> differences=Map.of();
	private Map<BlockPos,Cell> replaced=Map.of();
	private final List<Cell> visible = new ArrayList<>();
	private boolean sampled;
	private MapCamera.View last;
	private record Surface(BlockPos pos,int tint) {}
	private static final Map<Long,Surface> surfaceCache=new HashMap<>();
	private static java.lang.ref.WeakReference<net.minecraft.client.world.ClientWorld> surfaceWorld=new java.lang.ref.WeakReference<>(null);
	private static long surfaceEpoch;
	Cell hover;

	int size() {
		return cells.size();
	}

	Blueprint(View view) {
		this(view,view.plan().cells(),false);
	}

	Blueprint(View view,List<Cell> cells,boolean repair) {
		this.view=view;
		this.cells=cells;
		this.repair=repair;
		int n=0;
		for (Cell cell : cells) {
			chunks.computeIfAbsent(new ChunkPos(cell.pos()).toLong(), k->new ArrayList<>()).add(cell);
			if (!repair && n++<view.info().completed()) done.add(cell.pos());
		}
		index();
		if (!repair) mark(view.plan());
	}

	private void index() {
		if(cells.isEmpty()) return;
		int x=Integer.MAX_VALUE,y=x,z=x,u=Integer.MIN_VALUE,v=u,w=u;
		for(Cell c:cells) {
			var p=c.pos();
			x=Math.min(x,p.getX()); y=Math.min(y,p.getY()); z=Math.min(z,p.getZ());
			u=Math.max(u,p.getX()); v=Math.max(v,p.getY()); w=Math.max(w,p.getZ());
			var section=new BlockPos(p.getX()&~15,p.getY()&~15,p.getZ()&~15);
			sections.computeIfAbsent(section,k->new ArrayList<>()).add(c);
		}
		bounds=List.of(new BlockPos(x,y,z),new BlockPos(u,v,w));
	}

	private void mark(Plan plan) {
		anchors.addAll(plan.junctions());
		anchors.addAll(plan.supports());
		for(var f:plan.filters()) anchors.add(f.pos());
		for(var issue:plan.issues()) if(issue.blocking() && issue.pos()!=null) markers.add(issue.pos());
	}

	List<BlockPos> bounds() { return bounds; }

	Blueprint(Plan plan) {
		this(plan.cells());
		mark(plan);
	}

	Blueprint(Template template) {
		this.view = null;
		this.cells = new ArrayList<>();
		template.blocks().forEach((pos,state) -> cells.add(new Cell(pos, state, template.name(), false, false)));
		for(var port:template.ports()) anchors.add(port.center());
		index();
	}

	Blueprint(List<Cell> cells) {
		this.view=null;
		this.cells=cells;
		index();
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
		delta.index();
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
			if(was!=null && was.state().getBlock()==cell.state().getBlock()) {
				var result=new StringJoiner(" · ");
				for(var key:was.state().getProperties()) if(was.state().get(key)!=cell.state().get(key))
					result.add(key.getName()+" "+was.state().get(key)+" → "+cell.state().get(key));
				if(was.pier()!=cell.pier()) result.add(cell.pier()?"改作桥墩":"移除墩位");
				return cell.pos().toShortString()+" · "+result;
			}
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

	private int priority(Cell c) {
		if (!differences.isEmpty()) return 8;
		if (view!=null) {
			if(view.blocked().contains(c.pos().asLong())) return 10;
			if(view.unknown().contains(c.pos().asLong())) return 9;
		}
		if (anchors.contains(c.pos())) return 7;
		if (c.pier()) return 6;
		if (c.state().getBlock() instanceof AbstractRailBlock) return 5;
		if (c.derived()) return 4;
		return c.state().isAir()?0:1;
	}

	private boolean accepted(Cell c,Clip clip,boolean clearance) {
		return clip.contains(c.pos()) && (clearance || !c.state().isAir() ||
			view!=null && view.blocked().contains(c.pos().asLong()));
	}

	private void collect(MapCamera cam,int width,int height,Clip clip,boolean clearance) {
		var key=cam.view(clip.ceiling(),clearance);
		if (key.equals(last) && clip.key().equals(lastRange)) return;
		last=key;
		lastRange=clip.key();
		visible.clear();
		counts.clear();
		double d=cam.zoom*1.45;
		for (var section:sections.entrySet()) {
			if (!clip.intersects(section.getKey()) || !cam.section(section.getKey(),width*.5,HEADER+height*.5,width*.5,height*.5)) continue;
			for (Cell cell:section.getValue()) {
				if(!accepted(cell,clip,clearance)) continue;
				int x=cam.px(cell.pos()),y=cam.py(cell.pos());
				if(x>-d && x<width+d && y>HEADER-d && y<HEADER+height+d) visible.add(cell);
			}
		}
		sampled=visible.size()>6800;
		if (sampled) {
			int grid=Math.max(2,(int)Math.ceil(Math.sqrt((long)width*height/5800.0)));
			// A dense screen-space grid avoids boxed maps and per-cell allocation at world scale.
			int cols=(width+grid-1)/grid+2;
			Cell[] bins=new Cell[cols*((height+grid-1)/grid+2)];
			int[] totals=new int[bins.length], ranks=new int[bins.length];
			for (var c:visible) {
				int col=Math.max(0,Math.min(cols-1,1+Math.floorDiv(cam.px(c.pos()),grid)));
				int row=Math.max(0,Math.min(bins.length/cols-1,1+Math.floorDiv(cam.py(c.pos())-HEADER,grid)));
				int bin=row*cols+col;
				var prev=bins[bin];
				int rank=priority(c);
				if (prev==null || rank>ranks[bin] || rank==ranks[bin] && cam.depth(c.pos())>cam.depth(prev.pos())) {
					bins[bin]=c;
					ranks[bin]=rank;
				}
				totals[bin]++;
			}
			visible.clear();
			for (int i=0;i<bins.length;i++) {
				Cell winner=bins[i];
				if (winner==null) continue;
				visible.add(winner);
				counts.put(winner.pos(),totals[i]);
			}
			visible.sort(Comparator.comparingInt(this::priority));
		} else visible.sort(Comparator.comparingDouble(c->cam.depth(c.pos())));
	}

	List<Cell> pick(MapCamera cam,double x,double y,int top,boolean clearance) {
		Clip clip=new Clip();
		clip.max[1]=top;
		return pick(cam,x,y,clip,clearance);
	}

	List<Cell> pick(MapCamera cam,double x,double y,Clip clip,boolean clearance) {
		record Hit(Cell cell,double distance) {}
		List<Hit> hits=new ArrayList<>();
		// Trace the camera ray through actual outline shapes without consulting world terrain.
		for(var section:sections.entrySet()) {
			var origin=section.getKey();
			if (!clip.intersects(origin) || !cam.section(origin,x,y,0,0)) continue;
			double depth=cam.depth(origin);
			var start=cam.ray(x,y,depth+36);
			var end=cam.ray(x,y,depth-36);
			for(Cell c:section.getValue()) {
				if (!accepted(c,clip,clearance)) continue;
				var p=c.pos();
				if (Math.abs(cam.px(p)-x)>2*cam.zoom+1 || Math.abs(cam.py(p)-y)>2*cam.zoom+1) continue;
				var shape=c.state().getOutlineShape(EmptyBlockView.INSTANCE,p);
				var hit=shape.isEmpty()?new Box(p).raycast(start,end).orElse(null):shape.raycast(start,end,p);
				if(hit instanceof net.minecraft.util.hit.BlockHitResult block)
					hits.add(new Hit(c,depth+36-start.distanceTo(block.getPos())));
				else if(hit instanceof net.minecraft.util.math.Vec3d point)
					hits.add(new Hit(c,depth+36-start.distanceTo(point)));
			}
		}
		return hits.stream().sorted(Comparator.comparingDouble(Hit::distance).reversed()).map(Hit::cell).toList();
	}

	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance) {
		render(screen,cam,model,clip,clearance,false);
	}

	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance,boolean stale) {
		render(screen,cam,model,clip,clearance,stale,null);
	}

	@SuppressWarnings("deprecation")
	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance,boolean stale,BuildPlayback preview) {
		collect(cam,screen.mapW,screen.mapH,clip,clearance);
		screen.g.draw(()->drawVisible(screen,cam,model,stale,preview));
		if(stale || preview!=null && preview.active()) return;
		if(!markers.isEmpty() || view!=null) {
			for(var p:markers) if(clip.contains(p)) screen.g.drawBorder(cam.px(p)-4,cam.py(p)-4,9,9,RED);
		}
		if (hover!=null && sampled) screen.hint+=" · 此处 "+counts.getOrDefault(hover.pos(),1)+" 格";
	}

	private void drawVisible(ToolScreen screen, MapCamera cam, boolean model,boolean stale,BuildPlayback preview) {
		DrawContext g = screen.g;
		hover = null;
		double r = Math.max(2, cam.zoom * .61);
		boolean detailed = !stale && model && cam.zoom >= 5 && visible.size() < 1400;
		var manager = MinecraftClient.getInstance().getBlockRenderManager();
		for (Cell cell : visible) {
			if (preview!=null && !preview.includes(cell)) continue;
			BlockPos p = cell.pos();
			int color = stale ? 0x85495155 : color(cell);
			boolean air = cell.state().isAir();
			if (Math.abs(cam.px(p) - screen.mx) < r && Math.abs(cam.py(p) - screen.my) < r) hover = cell;
			if (sampled && priority(cell)>=8 && !stale) {
				g.fill(cam.px(p)-2,cam.py(p)-2,cam.px(p)+3,cam.py(p)+3,color);
			} else if (detailed && !air && color!=UNKNOWN) {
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
	static void surface(ToolScreen screen, MapCamera cam,Clip clip) {
		screen.g.draw(() -> drawSurface(screen,cam,clip));
	}

	private static void drawSurface(ToolScreen screen, MapCamera cam,Clip clip) {
		var world = MinecraftClient.getInstance().world;
		if (world == null) return;
		if (surfaceWorld.get()!=world || surfaceEpoch!=world.getTime()/10 || surfaceCache.size()>32768) {
			surfaceCache.clear();
			surfaceWorld=new java.lang.ref.WeakReference<>(world);
			surfaceEpoch=world.getTime()/10;
		}
		int stride = Math.max(1, (int) Math.ceil(Math.max(4, Math.max(screen.mapW, screen.mapH) / 68.0) / cam.zoom));
		int n = Math.min(47, (int) Math.ceil(Math.max(screen.mapW, screen.mapH) / (2 * stride * cam.zoom)) + 1);
		int cx = (int) (Math.floor(cam.x / stride) * stride);
		int cz = (int) (Math.floor(cam.z / stride) * stride);
		for (int j = -n; j <= n; j++) for (int i = -n; i <= n; i++) {
			int x = cx + i * stride, z = cz + j * stride;
			if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) continue;
			long key=ChunkPos.toLong(x,z);
			Surface cached=surfaceCache.get(key);
			if(cached==null) {
				int top=world.getTopY(Heightmap.Type.WORLD_SURFACE,x,z)-1;
				if(top<world.getBottomY()) continue;
				var pos=new BlockPos(x,top,z);
				cached=new Surface(pos,world.getBlockState(pos).getMapColor(world,pos).color);
				surfaceCache.put(key,cached);
			}
			if (clip.cutaway() && cached.pos().getY()>clip.ceiling()) {
				// Only indicate overburden from surface height. Never sample hidden blocks.
				int depth=Math.min(40,cached.pos().getY()-clip.ceiling());
				cam.tile(screen.g,cached.pos().withY(clip.ceiling()),stride,((14+depth)<<24)|0x849cc2);
			} else cam.tile(screen.g,cached.pos(),stride,0x39000000|cached.tint());
		}
	}

	private final GhostRenderer ghosts=new GhostRenderer();

	void project(WorldRenderContext context,boolean clearance,Clip clip) {
		if (view==null || context.consumers()==null ||
			!context.world().getRegistryKey().getValue().toString().equals(view.info().dimension())) return;
		ghosts.draw(context,view,nearby(context.camera().getPos()),clearance,clip,done,repair);
	}

	List<List<Cell>> nearby(net.minecraft.util.math.Vec3d eye) {
		int cx=(int)Math.floor(eye.x/16),cz=(int)Math.floor(eye.z/16);
		List<List<Cell>> nearby=new ArrayList<>();
		for (int x=cx-3;x<=cx+3;x++) for (int z=cz-3;z<=cz+3;z++) {
			var group=chunks.get(ChunkPos.toLong(x,z));
			if (group!=null) nearby.add(group);
		}
		return nearby;
	}
}
