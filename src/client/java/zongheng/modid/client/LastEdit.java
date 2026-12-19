package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Draft;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import zongheng.modid.client.RoutePattern.Turn;

/** Retain the original selection for parameter changes. Repeat instead captures the new selection. */
final class LastEdit {
	private final RouteDraft base=new RouteDraft();
	private final Set<BlockPos> locks;
	final boolean duplicate;
	private final RouteTools.Move motion;
	private boolean array,turn;
	private BlockPos pivot;
	Draft result;
	BlockPos delta;

	private LastEdit(RouteDraft d,boolean duplicate,Set<BlockPos> locks,RouteTools.Move motion) {
		base.applyPreview(d);
		this.locks=Set.copyOf(locks);
		this.duplicate=duplicate;
		this.motion=motion;
	}

	static LastEdit capture(RouteDraft d,boolean duplicate,Set<BlockPos> locks) {
		return new LastEdit(d,duplicate,locks,null);
	}

	static LastEdit drag(RouteTools.Move motion) {
		var d=new RouteDraft();
		d.load(motion.base());
		d.select(motion.index(),motion.segment());
		return new LastEdit(d,false,motion.locks(),motion);
	}

	static LastEdit pattern(RouteDraft edit,Turn turn,BlockPos pivot,Set<BlockPos> locks) {
		var last=capture(edit,false,locks);
		last.pivot=pivot;
		last.array=turn==null;
		last.turn=turn!=null;
		if (turn!=null) last.delta=new BlockPos(switch(turn) {
			case RIGHT -> 1;
			case LEFT -> -1;
			case MIRROR_X -> 2;
			case MIRROR_Z -> 3;
		},0,0);
		return last;
	}

	LastEdit repeat(RouteDraft edit,Set<BlockPos> locks) {
		var again=capture(edit,duplicate,locks);
		again.array=array;
		again.turn=turn;
		again.pivot=pivot;
		return again;
	}

	String title() {
		if (array) return "阵列 · 间距 新增条数";
		if (turn) return "1 顺转，-1 逆转，2 沿 X 镜像，3 沿 Z 镜像";
		return "调整上次"+(duplicate?"复制":"移动")+" · ΔX ΔY ΔZ";
	}

	String value() {
		if (array) return delta.getX()+" "+delta.getY();
		if (turn) return Integer.toString(delta.getX());
		return delta.toShortString();
	}

	BlockPos parse(String input) {
		String[] fields=input.strip().split("[ ,，\\s]+");
		if (fields.length!=(array?2:turn?1:3)) throw new IllegalArgumentException("参数数量不符");
		return new BlockPos(Integer.parseInt(fields[0]),turn?0:Integer.parseInt(fields[1]),
			array || turn?0:Integer.parseInt(fields[2]));
	}

	RouteDraft apply(BlockPos by,Predicate<BlockPos> valid,IntPredicate editable) {
		if (base.size()==0) throw new IllegalArgumentException("请先选择路段或控制点");
		for (int i=0;i<base.points.size();i++) if ((base.includes(i) || base.segment && i==base.selected+1) && !editable.test(i))
			throw new IllegalArgumentException("请先显示并解锁选区");
		if (array) return RoutePattern.array(base,by.getX(),by.getY(),locks,valid);
		if (turn) {
			Turn t=switch (by.getX()) {
				case 1 -> Turn.RIGHT;
				case -1 -> Turn.LEFT;
				case 2 -> Turn.MIRROR_X;
				case 3 -> Turn.MIRROR_Z;
				default -> throw new IllegalArgumentException("请输入 1、-1、2 或 3");
			};
			return RoutePattern.turn(base,t,pivot,locks,valid);
		}
		if (by.equals(BlockPos.ORIGIN)) throw new IllegalArgumentException("请输入非零偏移，撤销请用 Ctrl+Z");
		var d=new RouteDraft();
		d.applyPreview(base);
		if (motion==null) {
			var tool=new TransformTool();
			tool.begin(d,duplicate,0,0,locks,valid,editable);
			tool.absolute(by);
			tool.commit(d);
		} else {
			var axis=motion.axis();
			if (axis==RouteTools.Axis.PLANE?by.getY()!=0:!by.equals(RouteTools.vector(axis,RouteTools.component(by,axis))))
				throw new IllegalArgumentException("请保持原操作的轴向约束");
			var next=motion.apply(by,valid);
			int index=motion.indexAfter(next);
			if (!next.points().get(index).pos().equals(base.points.get(motion.index()).pos().add(by)))
				throw new IllegalArgumentException("将越过相邻控制点");
			d.load(next);
			d.select(index,motion.segment());
		}
		return d;
	}
}
