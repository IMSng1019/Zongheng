package zongheng.modid.server;

import net.minecraft.block.*;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.*;
import net.minecraft.util.math.*;
import net.minecraft.world.Heightmap;
import zongheng.modid.Model.*;
import zongheng.modid.plan.Terrain;
import zongheng.modid.plan.TrackSafety;
import net.minecraft.state.property.Properties;
import zongheng.modid.template.Material;

import java.util.*;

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
	final List<Map<Long,Cell>> reserved = new ArrayList<>();
	final double west, east, north, south;
	final int top;
	int level;
	final List<BlockPos> probes=new ArrayList<>();
	Set<Long> explored=Set.of();
	final Set<Long> seen;
	int i, wait;
	boolean conflict, unsafe;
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
		seen=p.surveyed;
	}

	public boolean wet(int x,int z) { return flooded.contains(BlockPos.asLong(x,0,z)); }
	public boolean solid(BlockPos pos) {
		var bits=solids.get(BlockPos.asLong(pos.getX(),0,pos.getZ()));
		return bits!=null && pos.getY()>=floor && bits.get(pos.getY()-floor);
	}

	public boolean blocked(BlockPos pos) {
		if (pos.getY()<floor || pos.getY()>=top || pos.getX()<west || pos.getX()>=east ||
				pos.getZ()<north || pos.getZ()>=south) return true;
		for (var box:config.protectedAreas) if (box.contains(p.dimension,pos)) return true;
		for (var index:reserved) if (index.containsKey(pos.asLong())) return true;
		return false;
	}

	public int bottom() { return floor; }
	public int ground(int x,int z) { return surface.getOrDefault(BlockPos.asLong(x,0,z),UNKNOWN); }
	public Set<Direction> connections(BlockPos pos,int width) {
		return joins.getOrDefault(pos.asLong(),Set.of());
	}

	void route() {
		List<Point> points=p.draft.points();
		for (int n=1;n<points.size();n++) {
			var a=points.get(n-1);
			BlockPos from=a.pos(), to=points.get(n).pos();
			int y=(Math.abs(to.getX()-from.getX())>=Math.abs(to.getZ()-from.getZ()))==a.xFirst()?to.getY():from.getY();
			var corner=a.xFirst()?new BlockPos(to.getX(),y,from.getZ()):new BlockPos(from.getX(),y,to.getZ());
			if (same(from,corner)) corner=from;
			if (same(to,corner)) corner=to;
			line(from,corner,n==1,n==points.size()-1 && same(corner,to));
			line(corner,to,n==1 && same(from,corner),n==points.size()-1);
		}
		for (Project other:projects) {
			if (other.active() && !other.id.equals(p.id) && other.dimension.equals(p.dimension)) reserved.add(other.index());
			if (!compatible(other)) continue;
			List<BlockPos> centers=other.plan.centers();
			for (int n=1;n<centers.size();n++) {
				BlockPos a=centers.get(n-1),b=centers.get(n);
				if (a.getY()!=b.getY() || a.getManhattanDistance(b)!=1) continue;
				Direction dir=Direction.fromVector(b.getX()-a.getX(),0,b.getZ()-a.getZ());
				joins.computeIfAbsent(a.asLong(),k->EnumSet.noneOf(Direction.class)).add(dir);
				joins.computeIfAbsent(b.asLong(),k->EnumSet.noneOf(Direction.class)).add(dir.getOpposite());
			}
		}
	}

	private boolean compatible(Project other) {
		return other.stage==Stage.OPEN && !other.id.equals(p.id) && p.draft.width()==other.draft.width()
			&& other.dimension.equals(p.dimension);
	}

	private static boolean same(BlockPos a,BlockPos b) {
		return a.getX()==b.getX() && a.getZ()==b.getZ();
	}

	private void line(BlockPos a,BlockPos b,boolean first,boolean last) {
		int dx=Integer.compare(b.getX(),a.getX()), dz=Integer.compare(b.getZ(),a.getZ());
		int length=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
		if (length==0) return;
		for (int n=first?-128:0;n<=length+(last?128:0);n++) {
			if (n>=0 && n<=length && a.getY()==b.getY()) probes.add(a.add(dx*n,0,dz*n));
			int y=a.getY()+(int)Math.round((b.getY()-a.getY())*Math.max(0,Math.min(1,(double)n/length)));
			int radius=(first && Math.abs(n)<=5 || last && Math.abs(n-length)<=5)?32:5;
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

	private int available(BlockPos pos) {
		var chunk=new ChunkPos(pos);
		if (explored.contains(chunk.toLong()) || actor.getChunkFilter().isWithinDistance(chunk) && loaded(world,pos)) seen.add(chunk.toLong());
		if (!seen.contains(chunk.toLong())) return 0;
		if (loaded(world,pos)) { wait=0; return 1; }
		if (wait++<60) { request(world,pos); return -1; }
		wait=0;
		return 0;
	}

	boolean capture(int budget) {
		while (i<columns.size() && budget>0) {
			BlockPos pos=columns.get(i);
			long key=BlockPos.asLong(pos.getX(),0,pos.getZ());
			int state=available(pos);
			if (state<0) return false;
			if (level==0) budget--;
			if (state>0 && !surface.containsKey(key)) {
				int y=world.getTopY(Heightmap.Type.OCEAN_FLOOR,pos.getX(),pos.getZ())-1;
				surface.put(key,y<floor?VOID:y);
				if (y>=floor && !world.getFluidState(pos.withY(y+1)).isEmpty()) flooded.add(key);
				if (y>=floor && world.getBlockState(pos.withY(y)).isSolidBlock(world,pos.withY(y)))
					solids.computeIfAbsent(key,k->new BitSet()).set(y-floor);
			}
			// Only sample actual blocks near the future passage, never export block identities.
			if (state>0) {
				int upper=Math.min(surface.get(key), Math.min(top-1,pos.getY()+8));
				if (level==0) level=Math.max(floor,pos.getY()-6)-floor+1;
				while (level+floor-1<=upper) {
					if (budget--<=0) return false;
					BlockPos probe=pos.withY(level+floor-1);
					if (world.getBlockState(probe).isSolidBlock(world,probe))
						solids.computeIfAbsent(key,k->new BitSet()).set(level-1);
					level++;
				}
			}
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
		if (p.problems.size()<256) p.problems.add(new Issue(pos,reason,true));
	}

	void begin() {
		i=0;
		for (Project other:projects) {
			if (!compatible(other) || p.plan.junctions().isEmpty()) continue;
			var along=new HashSet<>(other.plan.centers());
			for (BlockPos joint:p.plan.junctions()) {
				int range=p.draft.width()==0?12:p.draft.width()/2+1;
				if (other.plan.junctions().stream().anyMatch(a->a.getSquaredDistance(joint)<(range+13)*(range+13))) continue;
				if (other.draft.points().stream().anyMatch(a->a.station() && a.pos().getSquaredDistance(joint)<32*32)) continue;
				for (Direction d:List.of(Direction.SOUTH,Direction.EAST)) {
					boolean straight=true;
					for (int n=-range;n<=range;n++) if (!along.contains(joint.offset(d,n))) { straight=false; break; }
					if (straight) intersections.computeIfAbsent(other,k->new HashSet<>()).add(joint);
				}
			}
		}
		p.keep=new HashSet<>();
		p.blocked=new HashSet<>();
		p.unknown=new HashSet<>();
		p.underwater.clear();
		p.problems=new ArrayList<>();
		if (p.before==null) p.previous=p.need;
		p.need=p.ledger.consumed();
		for (Filter f:p.plan.filters()) if (!p.filled.containsKey(f.pos().asLong()))
			KIT.forEach((item,n)->p.need.merge(item,n,Integer::sum));
	}

	// Do not trust POWERED saved in a projection or forced into the world. Follow
	// the two possible directions on this rail, including slope transitions.
	private boolean supplied(BlockPos p,BlockState actual) {
		if (!actual.get(Properties.POWERED)) return false;
		if (world.isReceivingRedstonePower(p)) return true;
		for (Direction d:Direction.Type.HORIZONTAL) {
			if (!TrackSafety.onAxis(actual,d)) continue;
			BlockPos at=p;
			BlockState state=actual;
			for (int step=0;step<8;step++) {
				BlockPos next=at.offset(d);
				if (TrackSafety.uphill(state)==d) next=next.up();
				if (!loaded(world,next)) break;
				state=world.getBlockState(next);
				if (!TrackSafety.onAxis(state,d) || TrackSafety.uphill(state)==d.getOpposite()) {
					next=next.down();
					state=world.getBlockState(next);
					if (!TrackSafety.onAxis(state,d) || TrackSafety.uphill(state)!=d.getOpposite()) break;
				}
				if (!state.get(Properties.POWERED)) break;
				if (world.isReceivingRedstonePower(next)) return true;
				at=next;
			}
		}
		return false;
	}

	boolean check(int budget) {
		List<Cell> cells=p.plan.cells();
		int total=cells.size()+p.plan.supports().size();
		while (i<total && budget-->0) {
			Cell cell=i<cells.size()?cells.get(i):null;
			BlockPos pos=cell==null?p.plan.supports().get(i-cells.size()):cell.pos();
			long key=pos.asLong();
			int available=available(pos);
			if (available<0) return false;
			int index=i++;
			if (!permit(config,world,actor,p.dimension,pos)) {
				conflict=true;
				p.blocked.add(key);
				problem(pos,"超出边界或施工权限不足，请改线");
			}
			if (available==0) {
				if (p.unknown.isEmpty()) problem(pos,"待勘察，请到沿线再复核");
				p.unknown.add(key);
				if (cell!=null && index>=p.cursor) cost(p.need,cell.state());
				continue;
			}
			BlockState old=world.getBlockState(pos);
			if (cell!=null && index<p.cursor && cell.state().getBlock() instanceof AbstractRailBlock) {
				Direction high=TrackSafety.uphill(cell.state());
				if (!cell.state().canPlaceAt(world,pos) || high!=null && !Block.hasTopRim(world,pos.offset(high))) {
					unsafe=true;
					p.blocked.add(key);
					problem(pos,"轨基已失去支撑，修复前不能通车");
				} else if (p.stage==Stage.LOADED && old.isOf(Blocks.POWERED_RAIL)
						&& !p.plan.controlledRails().contains(key) && !supplied(pos,old)) {
					unsafe=true;
					p.blocked.add(key);
					problem(pos,"牵引段动力铁轨未通电，请检查电源和轨道接缝");
				}
			}
			if (cell!=null && cell.pier() && old.isOf(Blocks.WATER)) p.underwater.add(key);
			if (cell==null) {
				if (!old.isSolidBlock(world,pos)) {
					unsafe=true;
					problem(pos,"基础失去支撑，请调整桥梁并重审");
					p.blocked.add(key);
				}
				continue;
			}
			for (Project other:projects) {
				if (!other.active() || other.id.equals(p.id) || !other.dimension.equals(p.dimension) || other.removed.contains(key)) continue;
				Cell occupied=other.index().get(key);
				if (occupied==null) continue;
				if (compatible(other) && (matches(cell,old) && occupied.state()==cell.state()
					|| !occupied.pier() && !Material.machine(occupied.state()) && joinAt(other,pos))) continue;
				conflict=true;
				p.blocked.add(key);
				problem(pos,"工程占地或净空重叠，请调整线路或使用兼容接口");
			}
			if (matches(cell,old) || index<p.cursor && Construction.intact(world,p,cell,old)) {
				if (!old.isAir()) p.keep.add(key);
			} else {
				if (index>=p.cursor && !p.pending.contains(key)) cost(p.need,cell.state());
				if (index<p.cursor || !replaceable(cell,old) || p.pending.contains(key)) {
					p.blocked.add(key);
					problem(pos,index<p.cursor || p.pending.contains(key)?"已记账位置变化，手动恢复后复核":"请手动清除此处，含容器须自行处理");
				}
			}
		}
		return i>=total;
	}

	boolean joinAt(Project other,BlockPos pos) {
		int range=p.draft.width()==0?12:p.draft.width()/2+1;
		for (BlockPos a:intersections.getOrDefault(other,Set.of())) {
			if (Math.abs(a.getX()-pos.getX())<=range && Math.abs(a.getZ()-pos.getZ())<=range &&
					pos.getY()>=a.getY()-2 && pos.getY()<=a.getY()+3) return true;
		}
		return false;
	}
}
