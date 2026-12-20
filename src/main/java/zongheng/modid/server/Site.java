package zongheng.modid.server;

import net.minecraft.block.*;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.*;
import net.minecraft.util.math.*;
import net.minecraft.world.Heightmap;
import zongheng.modid.Model.*;
import zongheng.modid.plan.Terrain;
import zongheng.modid.plan.TrackSafety;
import zongheng.modid.template.Material;

import java.util.*;
import java.util.function.Predicate;

final class Site implements Terrain {
	private static final ChunkTicketType<ChunkPos> VISIT=ChunkTicketType.create("zongheng",Comparator.comparingLong(ChunkPos::toLong),60);
	final ServerWorld world;
	final ServerPlayerEntity actor;
	final Project p;
	final Config config;
	final Collection<Project> projects;
	final Map<Long,Integer> surface = new HashMap<>();
	final Map<Long,Set<Direction>> joins = new HashMap<>();
	final Map<Project,Set<BlockPos>> intersections=new IdentityHashMap<>();
	final List<BlockPos> columns = new ArrayList<>();
	final Set<Long> flooded=new HashSet<>();
	final Map<Long,BitSet> solids = new HashMap<>();
	final List<SharedJunctions.Reservation> reserved = new ArrayList<>();
	final double west, east, north, south;
	final int top;
	int level;
	final List<BlockPos> probes=new ArrayList<>();
	Set<Long> explored=Set.of();
	final Set<Long> seen;
	private final Set<Long> timedOut=new HashSet<>();
	private int optionalStart=Integer.MAX_VALUE;
	private final Set<Long> keep=new HashSet<>(), blocked=new HashSet<>(), unknown=new HashSet<>(), underwater=new HashSet<>();
	private final List<Issue> problems=new ArrayList<>();
	private final Map<Long,String> filterLabels=new HashMap<>();
	private Map<String,Integer> need;
	private long survey=1;
	private boolean routing;
	String collision;
	int i, wait;
	boolean conflict, unsafe, auto;
	private boolean changed;
	final int floor;

	Site(ServerPlayerEntity actor,Project p,Config config,Collection<Project> projects) {
		this.world=actor.getServerWorld();
		this.actor=actor;
		this.p=p;
		this.config=config;
		this.projects=projects;
		this.floor=world.getBottomY();
		top=world.getTopY();
		var border=world.getWorldBorder();
		west=border.getBoundWest();
		east=border.getBoundEast();
		north=border.getBoundNorth();
		south=border.getBoundSouth();
		seen=new HashSet<>(p.surveyed);
	}

	public boolean wet(int x,int z) { return flooded.contains(BlockPos.asLong(x,0,z)); }
	public boolean solid(BlockPos pos) {
		var bits=solids.get(BlockPos.asLong(pos.getX(),0,pos.getZ()));
		return bits!=null && pos.getY()>=floor && bits.get(pos.getY()-floor);
	}

	private boolean forbidden(BlockPos pos) {
		if (pos.getY()<floor || pos.getY()>=top || pos.getX()<west || pos.getX()>=east ||
				pos.getZ()<north || pos.getZ()>=south) return true;
		for (var box:config.protectedAreas) if (box.contains(p.dimension,pos)) return true;
		return false;
	}

	public boolean blocked(BlockPos pos) {
		if (forbidden(pos)) return true;
		for (var r:reserved) if (r.cells().containsKey(pos.asLong())) return true;
		return false;
	}

	@Override public Predicate<Cell> blockedCells(Plan candidate) {
		var checks=reserved.stream().map(r->r.blocked(candidate)).toList();
		return cell->{
			if (forbidden(cell.pos())) return true;
			for (var check:checks) if (check.test(cell)) return true;
			return false;
		};
	}

	public int bottom() { return floor; }
	public int ground(int x,int z) { return surface.getOrDefault(BlockPos.asLong(x,0,z),UNKNOWN); }
	public Set<Direction> connections(BlockPos pos,int width) {
		return joins.getOrDefault(pos.asLong(),Set.of());
	}

	void route() {
		routing=true;
		List<Point> points=p.draft.points();
		for (int n=1;n<points.size();n++) {
			if (points.get(n).branchStart()) continue;
			var a=points.get(n-1);
			BlockPos from=a.pos(), to=points.get(n).pos();
			int y=(Math.abs(to.getX()-from.getX())>=Math.abs(to.getZ()-from.getZ()))==a.xFirst()?to.getY():from.getY();
			var corner=a.xFirst()?new BlockPos(to.getX(),y,from.getZ()):new BlockPos(from.getX(),y,to.getZ());
			if (same(from,corner)) corner=from;
			if (same(to,corner)) corner=to;
			boolean last=n==points.size()-1 || points.get(n+1).branchStart();
			line(from,corner,n==1,last && same(corner,to));
			line(corner,to,n==1 && same(from,corner),last);
		}
		if (auto) widen(points);
		for (Project other:projects) {
			if (other.active() && !other.id.equals(p.id) && other.dimension.equals(p.dimension))
				reserved.add(new SharedJunctions.Reservation(other.index(),other.draft,other.plan,compatible(other)));
			if (!compatible(other)) continue;
			List<BlockPos> centers=other.plan.centers();
			var breaks=other.draft.centerBreaks();
			for (int n=1;n<centers.size();n++) {
				if (breaks.contains(n)) continue;
				BlockPos a=centers.get(n-1),b=centers.get(n);
				if (a.getY()!=b.getY() || a.getManhattanDistance(b)!=1) continue;
				Direction dir=Direction.fromVector(b.getX()-a.getX(),0,b.getZ()-a.getZ());
				joins.computeIfAbsent(a.asLong(),k->EnumSet.noneOf(Direction.class)).add(dir);
				joins.computeIfAbsent(b.asLong(),k->EnumSet.noneOf(Direction.class)).add(dir.getOpposite());
			}
		}
	}

	// The request's original corridor always comes first. Include the other
	// elbow and parallel detours for automatic comparison on the same snapshot.
	private void widen(List<Point> points) {
		optionalStart=columns.size();
		int length=0;
		for(int n=1;n<points.size();n++) if (!points.get(n).branchStart())
			length+=points.get(n-1).pos().getManhattanDistance(points.get(n).pos());
		int radius=length>3000?8:16;
		if(columns.size()>260000) throw new IllegalArgumentException("智能选线采样超限，请分段规划");
		var sampled=new HashSet<Long>();
		for(var pos:columns) sampled.add(pos.asLong());
		for(int n=1;n<points.size();n++) {
			if(points.get(n).branchStart()) continue;
			var a=points.get(n-1).pos();
			var b=points.get(n).pos();
			for(boolean xFirst:new boolean[]{true,false}) {
				int y=(Math.abs(b.getX()-a.getX())>=Math.abs(b.getZ()-a.getZ()))==xFirst?b.getY():a.getY();
				var corner=xFirst?new BlockPos(b.getX(),y,a.getZ()):new BlockPos(a.getX(),y,b.getZ());
				if(same(a,corner)) corner=a;
				if(same(b,corner)) corner=b;
				widen(a,corner,radius,sampled);
				widen(corner,b,radius,sampled);
				if(columns.size()>=260000) return;
			}
		}
	}

	private void widen(BlockPos a,BlockPos b,int radius,Set<Long> sampled) {
		int dx=Integer.compare(b.getX(),a.getX()), dz=Integer.compare(b.getZ(),a.getZ());
		int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		if(length==0) return;
		for(int n=-radius;n<=length+radius;n++) {
			int y=a.getY()+(int)Math.round((b.getY()-a.getY())*Math.max(0,Math.min(1,(double)n/length)));
			for(int d=-radius;d<=radius;d++) {
				if(columns.size()>=260000) return;
				var pos=new BlockPos(a.getX()+dx*n-dz*d,y,a.getZ()+dz*n+dx*d);
				if(sampled.add(pos.asLong())) columns.add(pos);
			}
		}
	}

	private boolean compatible(Project other) {
		return SharedJunctions.compatible(other,p);
	}

	private static boolean same(BlockPos a,BlockPos b) {
		return a.getX()==b.getX() && a.getZ()==b.getZ();
	}

	private void line(BlockPos a,BlockPos b,boolean first,boolean last) {
		int dx=Integer.compare(b.getX(),a.getX()), dz=Integer.compare(b.getZ(),a.getZ());
		int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		if (length==0) return;
		// Square off the corridor at each join. Stopping both legs at the
		// centerline leaves the outer quadrant of a bridge footing unsurveyed.
		int margin=5;
		for (int n=first?-128:-margin;n<=length+(last?128:margin);n++) {
			if (n>=0 && n<=length && a.getY()==b.getY()) probes.add(a.add(dx*n,0,dz*n));
			int y=a.getY()+(int)Math.round((b.getY()-a.getY())*Math.max(0,Math.min(1,(double)n/length)));
			int radius=(first && Math.abs(n)<=margin || last && Math.abs(n-length)<=margin)?32:margin;
			for (int d=-radius;d<=radius;d++) columns.add(new BlockPos(a.getX()+dx*n-dz*d,y,a.getZ()+dz*n+dx*d));
		}
	}

	static boolean loaded(ServerWorld w,BlockPos pos) {
		return w.getChunkManager().isChunkLoaded(pos.getX()>>4,pos.getZ()>>4);
	}

	// Only request chunks already witnessed by a participant. Never force an unseen area.
	static void request(ServerWorld w,BlockPos pos) {
		var chunk=new ChunkPos(pos);
		w.getChunkManager().addTicket(VISIT,chunk,2,chunk);
	}

	private int available(BlockPos pos,boolean optional) {
		var chunk=new ChunkPos(pos);
		if (explored.contains(chunk.toLong()) || actor.getChunkFilter().isWithinDistance(chunk) && loaded(world,pos)) seen.add(chunk.toLong());
		if (!seen.contains(chunk.toLong())) return 0;
		if (loaded(world,pos)) { wait=0; return 1; }
		// Never hold the server survey queue for speculative detours. Record a
		// timeout once per chunk, but notice immediately if it later loads.
		if (optional || timedOut.contains(chunk.toLong())) return 0;
		if (wait++<60) { request(world,pos); return -1; }
		timedOut.add(chunk.toLong());
		wait=0;
		return 0;
	}

	boolean capture(int budget) {
		while (i<columns.size() && budget>0) {
			BlockPos pos=columns.get(i);
			long key=BlockPos.asLong(pos.getX(),0,pos.getZ());
			int state=available(pos,i>=optionalStart);
			if (state<0) return false;
			if (level==0) budget--;
			if (state>0 && !surface.containsKey(key)) {
				int y=world.getTopY(Heightmap.Type.OCEAN_FLOOR,pos.getX(),pos.getZ())-1;
				surface.put(key,y<floor?VOID:y);
				if (y>=floor && !world.getFluidState(pos.withY(y+1)).isEmpty()) flooded.add(key);
				if (y>=floor && world.getBlockState(pos.withY(y)).isSolidBlock(world,pos.withY(y)))
					solids.computeIfAbsent(key,k->new BitSet()).set(y-floor);
			}
			// Sample the passage and, below an overhang, continue down to the
			// first solid support. Keep the work resumable within the tick budget.
			if (state>0) {
				int upper=Math.min(surface.get(key), Math.min(top-1,pos.getY()+8));
				if (level==0) level=upper-floor+1;
				while (level>0) {
					if (budget--<=0) return false;
					BlockPos probe=pos.withY(level+floor-1);
					if (world.getBlockState(probe).isSolidBlock(world,probe)) {
						solids.computeIfAbsent(key,k->new BitSet()).set(level-1);
						if (probe.getY()<=pos.getY()-6) break;
					}
					level--;
				}
			}
			// Same columns and observed surface produce the same mark across planning strategies.
			survey=31*survey+key;
			survey=31*survey+surface.getOrDefault(key,UNKNOWN);
			survey=31*survey+Objects.hashCode(solids.get(key));
			survey=31*survey+(flooded.contains(key)?1:0);
			level=0;
			i++;
		}
		while (i>=columns.size() && i<columns.size()+probes.size() && budget>0) {
			BlockPos center=probes.get(i++-columns.size());
			budget-=32;
			if (!joins.containsKey(center.asLong())) discover(center);
		}
		return i==columns.size()+probes.size();
	}

	// Recognize only exposed, straight legacy approaches with both lanes or a
	// full-width bounded ice surface. No scan for underground infrastructure.
	private void discover(BlockPos center) {
		for (Direction dir:List.of(Direction.NORTH,Direction.EAST)) {
			if (!row(center,dir)) continue;
			for (Direction side:List.of(dir,dir.getOpposite())) {
				if (row(center.offset(side),dir) && row(center.offset(side,2),dir))
					joins.computeIfAbsent(center.asLong(),k->EnumSet.noneOf(Direction.class)).add(side);
			}
		}
	}

	private boolean row(BlockPos origin,Direction dir) {
		Direction side=dir.rotateYClockwise();
		int width=p.draft.width(), radius=width==0?1:width/2+1;
		for (int n=-radius;n<=radius;n++) {
			if (width==0 && n==0) continue;
			BlockPos pos=origin.offset(side,n);
			if (!seen.contains(new ChunkPos(pos).toLong()) || !loaded(world,pos)) return false;
			if (world.getTopY(Heightmap.Type.WORLD_SURFACE,pos.getX(),pos.getZ())>pos.getY()+2) return false;
			var state=world.getBlockState(pos);
			if (width==0) {
				if (!(state.getBlock() instanceof AbstractRailBlock rail)) return false;
				var shape=state.get(rail.getShapeProperty());
				if (shape!=(dir==Direction.NORTH?net.minecraft.block.enums.RailShape.NORTH_SOUTH:net.minecraft.block.enums.RailShape.EAST_WEST)) return false;
			} else if (Math.abs(n)==radius) {
				if (world.getBlockState(pos.up()).isAir()) return false;
			} else if (!(state.isOf(Blocks.BLUE_ICE) || state.isOf(Blocks.ICE) || state.isOf(Blocks.PACKED_ICE))) return false;
		}
		return true;
	}

	static String id(Item item) { return Registries.ITEM.getId(item).toString(); }
	static void cost(Map<String,Integer> bill, BlockState state) {
		if (state.isAir()) return;
		int count=Material.count(state);
		if (count>0) bill.merge(id(Material.item(state)),count,Integer::sum);
		Material.extra(state).forEach((item,n)->bill.merge(id(item),n,Integer::sum));
	}

	static final Map<String,Integer> KIT=Map.of("minecraft:name_tag",23);

	static boolean matches(Cell c, BlockState existing) {
		return existing==c.state() || c.state().isAir() && existing.isAir();
	}

	static boolean replaceable(Cell c,BlockState old) {
		return old.isAir() || c.pier() && !c.state().isAir() && old.isOf(Blocks.WATER);
	}

	static boolean permit(Config cfg, ServerWorld world, ServerPlayerEntity player, String dimension, BlockPos pos) {
		if (world.isOutOfHeightLimit(pos) || !world.getWorldBorder().contains(pos) || !world.canPlayerModifyAt(player,pos)
				|| !player.canModifyAt(world,pos) || !player.getAbilities().allowModifyWorld) return false;
		for (var box:cfg.protectedAreas) if (box.contains(dimension,pos)) return false;
		return Claims.allow(world,player,pos);
	}

	private void problem(BlockPos pos,String reason) {
		if (problems.size()<256) problems.add(new Issue(pos,reason,true));
	}

	void begin() {
		i=0;
		if (p.draft!=null && (routing || !p.plan.centers().isEmpty()) && p.plan.issues().stream().noneMatch(Issue::blocking)) {
			try {
				RoadGeometry.requirePassage(p);
			} catch (IllegalArgumentException broken) {
				unsafe=true;
				problem(p.plan.centers().isEmpty()?BlockPos.ORIGIN:p.plan.centers().get(0),"静态通行检查 · "+broken.getMessage());
			}
		}
		for (Project other:projects) {
			if (!compatible(other) || p.plan.junctions().isEmpty()) continue;
			intersections.put(other,SharedJunctions.intersections(other.draft,other.plan,p.plan));
		}
		need=p.ledger.consumed();
		for (Filter f:p.plan.filters()) {
			long key=f.pos().asLong();
			filterLabels.put(key,f.label());
			if (!f.label().equals(p.filled.get(key))) KIT.forEach((item,n)->need.merge(item,n,Integer::sum));
		}
	}

	boolean changed() { return changed; }

	private void publish() {
		changed=!keep.equals(p.keep) || !blocked.equals(p.blocked) || !unknown.equals(p.unknown)
			|| !underwater.equals(p.underwater) || !problems.equals(p.problems);
		if (p.before==null) p.previous=p.need;
		p.need=need;
		p.keep=keep;
		p.blocked=blocked;
		p.unknown=unknown;
		p.underwater=underwater;
		p.problems=problems;
		p.surveyed=seen;
		p.survey=survey;
	}

	boolean check(int budget) {
		List<Cell> cells=p.plan.cells();
		int total=cells.size()+p.plan.supports().size();
		while (i<total && budget-->0) {
			Cell cell=i<cells.size()?cells.get(i):null;
			BlockPos pos=cell==null?p.plan.supports().get(i-cells.size()):cell.pos();
			long key=pos.asLong();
			int available=available(pos,false);
			if (available<0) return false;
			int index=i++;
			if (!permit(config,world,actor,p.dimension,pos)) {
				conflict=true;
				blocked.add(key);
				problem(pos,"超出边界或施工权限不足，请改线");
			}
			if (available==0) {
				if (unknown.isEmpty()) problem(pos,"待勘察，请到沿线再复核");
				unknown.add(key);
				if (cell!=null && index>=p.cursor) cost(need,cell.state());
				continue;
			}
			BlockState old=world.getBlockState(pos);
			if (!routing) survey=31*survey+key+Block.getRawIdFromState(old);
			if (cell!=null && p.stage==Stage.OPEN && p.audit.owners.containsKey(key)) {
				if (Audit.check(world,p,cell,pos)==Audit.Result.OK) {
					if (!old.isAir()) keep.add(key);
				} else {
					blocked.add(key);
					problem(pos,"共用路口异常，请由接入工程复核维修");
				}
				continue;
			}
			if (cell!=null && index<p.cursor && cell.state().getBlock() instanceof AbstractRailBlock) {
				Direction high=TrackSafety.uphill(cell.state());
				if (!cell.state().canPlaceAt(world,pos) || high!=null && !Block.hasTopRim(world,pos.offset(high))) {
					unsafe=true;
					blocked.add(key);
					problem(pos,"轨基已失去支撑，修复前不能通车");
				} else if (p.stage==Stage.LOADED && old.isOf(Blocks.POWERED_RAIL)
						&& !p.plan.controlledRails().contains(key) && Traction.check(world,pos,old)!=Traction.ON) {
					unsafe=true;
					blocked.add(key);
					problem(pos,"牵引段动力铁轨未通电，请检查电源和轨道接缝");
				}
			}
			if (cell!=null && cell.pier() && old.isOf(Blocks.WATER)) underwater.add(key);
			if (cell==null) {
				if (!old.isSolidBlock(world,pos)) {
					unsafe=true;
					problem(pos,"基础失去支撑，请调整桥梁并重审");
					blocked.add(key);
				}
				continue;
			}
			for (Project other:projects) {
				if (!other.active() || other.id.equals(p.id) || !other.dimension.equals(p.dimension) || other.removed.contains(key)) continue;
				Cell occupied=other.index().get(key);
				if (occupied==null) continue;
				if (compatible(other) && (matches(cell,old) && occupied.state()==cell.state()
					|| SharedJunctions.covers(intersections.getOrDefault(other,Set.of()),p.draft.width(),occupied))) continue;
				conflict=true;
				blocked.add(key);
				if (collision==null) collision="工程占地或净空重叠 "+pos.toShortString()+"，请调整线路或使用兼容接口";
				problem(pos,"工程占地或净空重叠，请调整线路或使用兼容接口");
			}
			String label=filterLabels.get(key);
			if (label!=null) {
				boolean recorded=label.equals(p.filled.get(key));
				var hopper=world.getBlockEntity(pos) instanceof HopperBlockEntity h?h:null;
				if (recorded ? hopper==null || !Construction.working(hopper,label) : hopper!=null && !hopper.isEmpty()) {
					blocked.add(key);
					problem(pos,recorded?"已记账识别漏斗与装填记录不符，请核对现场":"识别漏斗内有物品，保留现场，请人工核对");
					continue;
				}
			}
			if (Construction.reusable(world,p,cell,old) || index<p.cursor && Construction.intact(world,p,cell,old)) {
				if (!old.isAir()) keep.add(key);
			} else {
				if (index>=p.cursor && !p.pending.contains(key)) cost(need,cell.state());
				if (index<p.cursor || !replaceable(cell,old) || p.pending.contains(key)) {
					blocked.add(key);
					problem(pos,index<p.cursor || p.pending.contains(key)?"已记账位置变化，手动恢复后复核":"请手动清除此处，含容器须自行处理");
				}
			}
		}
		if (i<total) return false;
		publish();
		return true;
	}

}
