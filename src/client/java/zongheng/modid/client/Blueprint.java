package zongheng.modid.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockRenderType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.server.network.ChunkFilter;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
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
	private final View view;
	private boolean repair;
	static final class Section {
		final BlockPos origin;
		final List<Cell> cells=new ArrayList<>();
		int solids;
		private final BitSet opaque=new BitSet();

		Section(BlockPos origin) { this.origin=origin; }

		private static int index(BlockPos p) {
			return (p.getY()&15)<<8 | (p.getZ()&15)<<4 | (p.getX()&15);
		}
	}
	private final Map<BlockPos,Section> sections=new LinkedHashMap<>();
	private List<BlockPos> bounds=List.of();
	private final Set<BlockPos> anchors=new HashSet<>();
	private final Set<BlockPos> done=new HashSet<>();
	private final List<BlockPos> markers=new ArrayList<>();
	private Map<BlockPos,Integer> differences=Map.of();
	private Map<BlockPos,Cell> replaced=Map.of();
	private record Pick(MapCamera.View camera,Clip.Range range,double x,double y,boolean model,int cursor) {}

	// Both panes share the route, spatial index and world state. Only projected
	// visibility, depth ordering and mouse hits depend on which pane is drawing.
	private static final class Visibility {
		final List<Section> activeSections=new ArrayList<>();
		final Map<BlockPos,Integer> counts=new HashMap<>();
		final List<Cell> visible=new ArrayList<>();
		boolean sampled,playing,sorted,model;
		int solids;
		MapCamera.View last;
		Clip.Range lastRange;
		Pick lastPick;
		List<Cell> lastHits;
	}

	private final Visibility[] frames={new Visibility(),new Visibility(),new Visibility(),new Visibility()};
	private Visibility frame=frames[0];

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
		if (!repair) for (int i=0;i<Math.min(cells.size(),view.info().completed());i++) done.add(cells.get(i).pos());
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
			var origin=new BlockPos(p.getX()&~15,p.getY()&~15,p.getZ()&~15);
			var section=sections.computeIfAbsent(origin,Section::new);
			section.cells.add(c);
			if (!c.state().isAir()) section.solids++;
			if (c.state().isOpaqueFullCube(EmptyBlockView.INSTANCE,p)
					&& (view==null || !view.unknown().contains(p.asLong()))) section.opaque.set(Section.index(p));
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

	private boolean covered(Section section,BlockPos.Mutable p,Clip clip) {
		if (!clip.contains(p)) return false;
		int index=Section.index(p);
		p.set(p.getX()&~15,p.getY()&~15,p.getZ()&~15);
		if (!section.origin.equals(p)) section=sections.get(p);
		return section!=null && section.opaque.get(index);
	}

	// Orthographic views share one set of visible directions. In perspective the
	// directions differ across a section, so only cull fully enclosed solids.
	private boolean hidden(Section section,BlockPos p,BlockPos.Mutable scratch,MapCamera cam,Clip clip) {
		if (!section.opaque.get(Section.index(p))) return false;
		if (view!=null && view.blocked().contains(p.asLong())) return false;
		if (cam.perspective()) {
			if (cam.depth(p)+2>cam.nearestDepth()) return false;
			for (int sign=-1;sign<=1;sign+=2)
				if (!covered(section,scratch.set(p).move(0,sign,0),clip)
						|| !covered(section,scratch.set(p).move(sign,0,0),clip)
						|| !covered(section,scratch.set(p).move(0,0,sign),clip)) return false;
			return true;
		}
		return (cam.facingY()==0 || covered(section,scratch.set(p).move(0,cam.facingY(),0),clip))
			&& (cam.facingX()==0 || covered(section,scratch.set(p).move(cam.facingX(),0,0),clip))
			&& (cam.facingZ()==0 || covered(section,scratch.set(p).move(0,0,cam.facingZ()),clip));
	}

	List<Cell> collect(MapCamera cam,int width,int height,Clip clip,boolean clearance,boolean playback) {
		prepare(cam,width,height,clip,clearance,playback,true);
		return ordered(cam);
	}

	private void prepare(MapCamera cam,int width,int height,Clip clip,boolean clearance,boolean playback,boolean model) {
		frame=frames[cam.slot];
		var key=cam.view(clip.ceiling(),clearance);
		if (key.equals(frame.last) && clip.key().equals(frame.lastRange) && frame.playing==playback && frame.model==model) return;
		frame.model=model;
		frame.playing=playback;
		frame.lastPick=null;
		frame.last=key;
		frame.lastRange=clip.key();
		frame.solids=0;
		frame.visible.clear();
		frame.activeSections.clear();
		frame.counts.clear();
		// Future placements must not hide blocks in earlier frames of the construction preview.
		boolean cull=(cam.blockScale() || model && cam.modelScale()) && !frame.playing;
		var scratch=new BlockPos.Mutable();
		for (var section:sections.values()) {
			if (!clip.intersects(section.origin) || !cam.section(section.origin,cam.left()+width*.5,cam.top()+height*.5,width*.5,height*.5)) continue;
			int before=frame.solids;
			for (Cell cell:section.cells) {
				if(!accepted(cell,clip,clearance) || !cam.visibleCell(cell.pos())) continue;
				int x=cam.px(cell.pos())-cam.left(),y=cam.py(cell.pos());
				double d=cam.scaleAt(cell.pos())*1.45;
				if(x>-d && x<width+d && y>cam.top()-d && y<cam.top()+height+d) {
					if (cull && hidden(section,cell.pos(),scratch,cam,clip)) continue;
					frame.visible.add(cell);
					if (!cell.state().isAir()) frame.solids++;
				}
			}
			if (frame.solids>before) frame.activeSections.add(section);
		}
		frame.sampled=!cam.blockScale() && !(model && showModels(cam)) && frame.visible.size()>6800;
		frame.sorted=frame.sampled;
		if (frame.sampled) {
			int grid=Math.max(2,(int)Math.ceil(Math.sqrt((long)width*height/5800.0)));
			// A dense screen-space grid avoids boxed maps and per-cell allocation at world scale.
			int cols=(width+grid-1)/grid+2;
			Cell[] bins=new Cell[cols*((height+grid-1)/grid+2)];
			int[] totals=new int[bins.length], ranks=new int[bins.length];
			for (var c:frame.visible) {
				int col=Math.max(0,Math.min(cols-1,1+Math.floorDiv(cam.px(c.pos())-cam.left(),grid)));
				int row=Math.max(0,Math.min(bins.length/cols-1,1+Math.floorDiv(cam.py(c.pos())-cam.top(),grid)));
				int bin=row*cols+col;
				var prev=bins[bin];
				int rank=priority(c);
				if (prev==null || rank>ranks[bin] || rank==ranks[bin] && cam.depth(c.pos())>cam.depth(prev.pos())) {
					bins[bin]=c;
					ranks[bin]=rank;
				}
				totals[bin]++;
			}
			frame.visible.clear();
			for (int i=0;i<bins.length;i++) {
				Cell winner=bins[i];
				if (winner==null) continue;
				frame.visible.add(winner);
				frame.counts.put(winner.pos(),totals[i]);
			}
			frame.visible.sort(Comparator.comparingInt(this::priority));
		}
	}

	private List<Cell> ordered(MapCamera cam) {
		if (!frame.sorted) {
			frame.visible.sort(Comparator.comparingDouble(c->cam.depth(c.pos())));
			frame.sorted=true;
		}
		return frame.visible;
	}

	private boolean useModel(Cell c,boolean detailed) {
		return detailed && c.state().getRenderType()!=BlockRenderType.INVISIBLE &&
			(view==null || !view.unknown().contains(c.pos().asLong()));
	}

	static int modelLimit(MapCamera cam) { return cam.orbit ? 8192*cam.detailDistance : 4096; }

	private boolean showModels(MapCamera cam) {
		return cam.modelScale() && frames[cam.slot].solids<=modelLimit(cam);
	}

	List<Section> activeSections() { return frame.activeSections; }

	List<Cell> staticModels(Section section,MapCamera cam,Clip clip) {
		var models=new ArrayList<Cell>();
		var scratch=new BlockPos.Mutable();
		for (Cell c:section.cells) {
			var state=c.state();
			if (state.getRenderType()!=BlockRenderType.MODEL || state.hasBlockEntity()
					|| !cam.visibleCell(c.pos()) || !clip.contains(c.pos()) || !useModel(c,true)
					|| hidden(section,c.pos(),scratch,cam,clip)) continue;
			// Translucent layers still need the current depth order.
			var layer=RenderLayers.getBlockLayer(state);
			if (layer==RenderLayer.getSolid() || layer==RenderLayer.getCutout() || layer==RenderLayer.getCutoutMipped()) models.add(c);
		}
		return models;
	}

	List<Cell> pick(MapCamera cam,double x,double y,Clip clip,boolean clearance,boolean model,BuildPlayback preview) {
		var frame=frames[cam.slot];
		boolean detailed=model && showModels(cam);
		var query=new Pick(cam.view(clip.ceiling(),clearance),clip.key(),x,y,detailed,
			preview!=null && preview.active()?preview.cursor():-1);
		if (query.equals(frame.lastPick)) return frame.lastHits;
		record Hit(Cell cell,double distance) {}
		List<Hit> hits=new ArrayList<>();
		var column=cam.orbit?null:cam.ground(x,y,0);
		// Trace the camera ray through actual outline shapes without consulting world terrain.
		for(var section:sections.values()) {
			var origin=section.origin;
			if (!clip.intersects(origin) || !cam.section(origin,x,y,0,0)) continue;
			double depth=cam.depth(origin);
			double front=Math.min(depth+36,cam.nearestDepth());
			if (front<=depth-36) continue;
			var start=cam.ray(x,y,front);
			var end=cam.ray(x,y,depth-36);
			double along=(front-depth+36)/start.distanceTo(end);
			for(Cell c:section.cells) {
				if (!accepted(c,clip,clearance) || preview!=null && !preview.includes(c)) continue;
				var p=c.pos();
				if (column!=null && (column.getX()!=p.getX() || column.getZ()!=p.getZ())) continue;
				double limit=2*cam.scaleAt(p)+1;
				if (!cam.visibleCell(p) || Math.abs(cam.px(p)-x)>limit || Math.abs(cam.py(p)-y)>limit) continue;
				var shape=useModel(c,detailed)?c.state().getOutlineShape(EmptyBlockView.INSTANCE,p):null;
				var hit=shape==null || shape.isEmpty()?new Box(p).raycast(start,end).orElse(null):shape.raycast(start,end,p);
				if(hit instanceof net.minecraft.util.hit.BlockHitResult block)
					hits.add(new Hit(c,front-start.distanceTo(block.getPos())*along));
				else if(hit instanceof net.minecraft.util.math.Vec3d point)
					hits.add(new Hit(c,front-start.distanceTo(point)*along));
			}
		}
		frame.lastHits=hits.stream().sorted(Comparator.comparingDouble(Hit::distance).reversed()).map(Hit::cell).toList();
		frame.lastPick=query;
		return frame.lastHits;
	}

	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance) {
		render(screen,cam,model,clip,clearance,false);
	}

	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance,boolean stale) {
		render(screen,cam,model,clip,clearance,stale,null);
	}

	@SuppressWarnings("deprecation")
	void render(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean clearance,boolean stale,BuildPlayback preview) {
		prepare(cam,cam.width(),cam.height(),clip,clearance,preview!=null && preview.active(),model && !stale);
		hover=null;
		screen.g.getMatrices().push();
		if (cam.perspective()) screen.g.getMatrices().translate(0,0,2);
		screen.g.draw(()->drawVisible(screen,cam,model,clip,stale,preview));
		screen.g.getMatrices().pop();
		if (stale) return;
		if ((cam.blockScale() || model && showModels(cam)) && cam.inside(screen.mx,screen.my) && !screen.modal()) {
			var hits=pick(cam,screen.mx,screen.my,clip,clearance,model,preview);
			if (!hits.isEmpty()) hover=hits.get(0);
		}
		if (hover!=null) {
			screen.hint=description(hover);
			if (frame.sampled) screen.hint+=" · 此处 "+frame.counts.getOrDefault(hover.pos(),1)+" 格";
		}
		screen.g.getMatrices().push();
		screen.g.getMatrices().translate(0,0,320);
		if (cam.blockScale() && hover!=null) cam.frame(screen.g,hover.pos(),hover.pos(),true,WHITE);
		if (!frame.playing) {
			for (var p:markers) if (clip.contains(p) && cam.visible(p)) {
				if (cam.blockScale()) cam.frame(screen.g,p,p,true,RED);
				else screen.g.drawBorder(cam.px(p)-4,cam.py(p)-4,9,9,RED);
			}
			if (model && showModels(cam) && view!=null && !view.blocked().isEmpty()) {
				for (var c:frame.visible) if (view.blocked().contains(c.pos().asLong()))
					cam.frame(screen.g,c.pos(),c.pos(),true,RED);
			}
		}
		if (frame.sampled) screen.text("缩略显示 · 放大查看方块",cam.left()+7,cam.top()+26,MUTED);
		else if (model && cam.blockScale() && frame.solids>modelLimit(cam)) screen.text("逐格状态 · 放大查看模型",cam.left()+7,cam.top()+26,MUTED);
		screen.g.getMatrices().pop();
	}

	int voxelColor(Cell cell,boolean stale) {
		int color=stale?0x85495155:color(cell);
		return cell.state().isAir() && color!=RED ? (color&0xffffff)|0x57000000 : color;
	}

	private void drawVisible(ToolScreen screen,MapCamera cam,boolean model,Clip clip,boolean stale,BuildPlayback preview) {
		DrawContext g = screen.g;
		boolean underMouse=cam.inside(screen.mx,screen.my);
		boolean detailed = !stale && model && showModels(cam);
		// Cap the retained status buffer at 6 MiB (12 position/color vertices per cell).
		if (!detailed && !frame.playing && cam.blockScale() && frame.visible.size()<=32768) {
			screen.blockMeshes.forView(cam).status(g,this,cam,frame.last,ordered(cam),stale);
			return;
		}
		var manager = MinecraftClient.getInstance().getBlockRenderManager();
		var immediate=detailed && !frame.playing ? screen.blockMeshes.forView(cam).render(g,this,cam,frame.last,clip,frame.visible) : ordered(cam);
		boolean deferred=detailed && cam.perspective();
		for (Cell cell : immediate) {
			if (preview!=null && !preview.includes(cell)) continue;
			BlockPos p = cell.pos();
			if (underMouse && !cam.blockScale() && !detailed) {
				double r=Math.max(2,cam.scaleAt(p)*.61);
				if (Math.abs(cam.px(p)-screen.mx)<r && Math.abs(cam.py(p)-screen.my)<r) hover=cell;
			}
			if (frame.sampled && priority(cell)>=8 && !stale) {
				g.fill(cam.px(p)-2,cam.py(p)-2,cam.px(p)+3,cam.py(p)+3,color(cell));
			} else if (useModel(cell,detailed)) {
				if (deferred) continue;
				g.getMatrices().push();
				// Match section lighting. The GUI depth compression must not stretch normals.
				cam.transform(g.getMatrices().peek().getPositionMatrix(),p,false);
				manager.renderBlockAsEntity(cell.state(), g.getMatrices(), g.getVertexConsumers(),
					LightmapTextureManager.MAX_LIGHT_COORDINATE, OverlayTexture.DEFAULT_UV);
				g.getMatrices().pop();
			} else {
				cam.voxel(g,p,voxelColor(cell,stale));
			}
		}
		if (deferred && !immediate.isEmpty()) cam.immediate(g,()->{
			for (Cell cell:immediate) {
				if (!useModel(cell,true) || preview!=null && !preview.includes(cell)) continue;
				g.getMatrices().push();
				cam.modelPosition(g.getMatrices().peek().getPositionMatrix(),cell.pos());
				manager.renderBlockAsEntity(cell.state(),g.getMatrices(),g.getVertexConsumers(),
					LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
				g.getMatrices().pop();
			}
		});
	}

	static Integer surfaceHeight(BlockPos p) {
		var world=MinecraftClient.getInstance().world;
		if (world==null || !world.getChunkManager().isChunkLoaded(p.getX()>>4,p.getZ()>>4)) return null;
		int top=world.getTopY(Heightmap.Type.WORLD_SURFACE,p.getX(),p.getZ())-1;
		return top<world.getBottomY()?null:top;
	}

	long removalUntil;

	void project(WorldRenderContext context,boolean clearance,Clip clip) {
		if (view==null || context.consumers()==null || removalUntil!=0 && System.nanoTime()>=removalUntil
				|| !context.world().getRegistryKey().getValue().toString().equals(view.info().dimension())) {
			ZonghengClient.PROJECTION.close();
			return;
		}
		int distance=MinecraftClient.getInstance().options.getClampedViewDistance();
		ZonghengClient.PROJECTION.draw(context,view,nearby(context.camera().getPos(),distance),clearance,clip,done,repair,removalUntil!=0);
	}

	private ChunkPos lastCenter;
	private int lastDistance;
	private List<Section> lastNearby;

	List<Section> nearby(Vec3d eye,int distance) {
		var center=new ChunkPos(BlockPos.ofFloored(eye));
		if (center.equals(lastCenter) && distance==lastDistance) return lastNearby;
		var range=ChunkFilter.cylindrical(center,distance);
		List<Section> nearby=new ArrayList<>();
		for (var section:sections.values()) {
			var p=section.origin;
			if (range.isWithinDistanceExcludingEdge(p.getX()>>4,p.getZ()>>4)) nearby.add(section);
		}
		lastCenter=center;
		lastDistance=distance;
		return lastNearby=List.copyOf(nearby);
	}
}
