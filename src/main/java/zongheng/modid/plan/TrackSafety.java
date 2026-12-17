package zongheng.modid.plan;

import net.minecraft.block.*;
import net.minecraft.block.enums.RailShape;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.EmptyBlockView;
import zongheng.modid.Model.Cell;
import zongheng.modid.template.Material;

import java.util.*;

/** Runs on the assembled layout, so a seam may supply power from the neighbouring piece. */
public final class TrackSafety {
	private TrackSafety() {}

	public static Direction uphill(BlockState state) {
		if (!(state.getBlock() instanceof AbstractRailBlock rail)) return null;
		return switch (state.get(rail.getShapeProperty())) {
			case ASCENDING_NORTH -> Direction.NORTH;
			case ASCENDING_EAST -> Direction.EAST;
			case ASCENDING_SOUTH -> Direction.SOUTH;
			case ASCENDING_WEST -> Direction.WEST;
			default -> null;
		};
	}

	private static BlockState at(Layout layout,BlockPos pos) {
		Cell c=layout.targets.get(pos);
		return c==null ? Blocks.AIR.getDefaultState() : c.state();
	}

	private static Direction attached(BlockState lever) {
		return switch (lever.get(Properties.BLOCK_FACE)) {
			case WALL -> lever.get(Properties.HORIZONTAL_FACING).getOpposite();
			case CEILING -> Direction.UP;
			case FLOOR -> Direction.DOWN;
		};
	}

	// A powered rail receives direct signals or a strong signal through a conductor.
	// A remote source or the POWERED flag saved on the rail is not a power path.
	static boolean direct(Layout l,BlockPos p) {
		for (Direction dir:Direction.values()) {
			BlockPos q=p.offset(dir);
			BlockState s=at(l,q);
			if (s.isOf(Blocks.REDSTONE_BLOCK) || s.isOf(Blocks.LEVER) && s.get(Properties.POWERED)) return true;
			if ((s.isOf(Blocks.REDSTONE_TORCH) || s.isOf(Blocks.REDSTONE_WALL_TORCH)) && s.get(Properties.LIT)) return true;
			if (!s.isSolidBlock(EmptyBlockView.INSTANCE,q)) continue;
			for (Direction d:Direction.values()) {
				BlockState source=at(l,q.offset(d));
				if (source.isOf(Blocks.LEVER) && source.get(Properties.POWERED) && attached(source)==d.getOpposite()) return true;
				if (d==Direction.DOWN && (source.isOf(Blocks.REDSTONE_TORCH) || source.isOf(Blocks.REDSTONE_WALL_TORCH))
						&& source.get(Properties.LIT)) return true;
			}
		}
		return false;
	}

	public static boolean onAxis(BlockState state,Direction d) {
		if (!state.isOf(Blocks.POWERED_RAIL)) return false;
		Direction up=uphill(state);
		return up==null ? (state.get(Properties.STRAIGHT_RAIL_SHAPE)==RailShape.EAST_WEST)==(d.getAxis()==Direction.Axis.X)
				: up.getAxis()==d.getAxis();
	}

	static void inspect(Layout l,int width) {
		if (width!=0) return;
		Set<BlockPos> reached=new HashSet<>();
		Deque<BlockPos> queue=new ArrayDeque<>();
		List<Cell> traction=new ArrayList<>();
		for (Cell c:l.targets.values()) {
			BlockState s=c.state();
			if (!(s.getBlock() instanceof AbstractRailBlock)) continue;
			BlockPos p=c.pos();
			if (!Material.supportsRail(at(l,p.down()))) l.error(p,"轨基顶面无法支撑铁轨，请更换完整轨基 · "+c.source());
			Direction up=uphill(s);
			if (up!=null && !Material.supportsRail(at(l,p.offset(up)))) l.error(p,"坡轨上端缺少承托方块 · "+c.source());
			if (!s.isOf(Blocks.POWERED_RAIL)) continue;
			boolean controlledRail=l.controlledRails.contains(p.asLong());
			if (!controlledRail) traction.add(c);
			if (direct(l,p) && reached.add(p)) queue.add(p);
		}
		// Breadth first, limited to vanilla's eight adjacent powered rails.
		for (int distance=1;distance<=8 && !queue.isEmpty();distance++) {
			for (int count=queue.size();count>0;count--) {
				BlockPos p=queue.removeFirst();
				BlockState s=at(l,p);
				for (Direction d:Direction.Type.HORIZONTAL) {
					if (!onAxis(s,d)) continue;
					BlockPos first=p.offset(d);
					if (uphill(s)==d) first=first.up();
					for (int drop=0;drop<=1;drop++) {
						BlockPos q=first.down(drop);
						BlockState next=at(l,q);
						if (!onAxis(next,d) || (uphill(next)==d.getOpposite())!=(drop==1)) continue;
						if (reached.add(q)) queue.addLast(q);
						break;
					}
				}
			}
		}
		for (Cell c:traction) if (!reached.contains(c.pos())) {
			boolean circuit=false;
			for (Direction d:Direction.values()) {
				BlockState nearby=at(l,c.pos().offset(d));
				if (nearby.isOf(Blocks.REDSTONE_WIRE) || nearby.isOf(Blocks.REPEATER) || nearby.isOf(Blocks.COMPARATOR)) circuit=true;
			}
			if (circuit) l.warn(c.pos(),"需在现场确认受控电源 · "+c.source());
			else l.error(c.pos(),"牵引段动力铁轨无可达电源，请检查拉杆、供电距离和接缝 · "+c.source());
		}
	}
}
