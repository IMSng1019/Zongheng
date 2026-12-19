package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Point;

import java.util.*;
import java.util.function.Predicate;

/** Grid-preserving transformations. All variants stage the complete result before publication. */
final class RoutePattern {
	private RoutePattern() {}

	enum Turn {
		RIGHT("顺转 90°"), LEFT("逆转 90°"), MIRROR_X("沿 X 镜像"), MIRROR_Z("沿 Z 镜像");
		final String label;
		Turn(String name) { label=name; }
		boolean rotate() { return this==RIGHT || this==LEFT; }

		BlockPos around(BlockPos p,BlockPos origin) {
			int x=p.getX()-origin.getX(),z=p.getZ()-origin.getZ();
			return switch (this) {
				case RIGHT -> new BlockPos(origin.getX()-z,p.getY(),origin.getZ()+x);
				case LEFT -> new BlockPos(origin.getX()+z,p.getY(),origin.getZ()-x);
				case MIRROR_X -> new BlockPos(p.getX(),p.getY(),origin.getZ()-z);
				case MIRROR_Z -> new BlockPos(origin.getX()-x,p.getY(),p.getZ());
			};
		}
	}

	static RouteDraft turn(RouteDraft original,Turn turn,BlockPos pivot,Set<BlockPos> locks,Predicate<BlockPos> valid) {
		if (original.size()==0) throw new IllegalArgumentException("请先选择路段或多个控制点");
		var work=new RouteDraft();
		work.applyPreview(original);
		var moved=new BitSet();
		for (int i=0;i<work.points.size();i++)
			if (original.includes(i) || original.segment && i==original.selected+1) moved.set(i);
		if (pivot==null) pivot=original.points.get(moved.nextSetBit(0)).pos();
		boolean changed=false;
		for (int i=moved.nextSetBit(0);i>=0;i=moved.nextSetBit(i+1)) {
			Point p=original.points.get(i);
			BlockPos q=turn.around(p.pos(),pivot);
			if (!q.equals(p.pos())) {
				if (!valid.test(q)) throw new IllegalArgumentException("变换超出世界边界");
				if (locks.contains(p.pos()) || original.shared(i) || !p.junction().isEmpty())
					throw new IllegalArgumentException("请保留共用路口的位置，或将它设为旋转中心");
				changed=true;
			}
			boolean swap=turn.rotate() && moved.get(i+1) && !original.end(i);
			work.points.set(i,new Point(q,p.station(),p.xFirst()^swap,p.junction(),p.branchStart()));
		}
		if (!changed) throw new IllegalArgumentException("变换未改变位置，请另选中心或选区");
		// A named surveyed crossing can be inside a span without a handle.
		RouteDraft.protectJunctions(original.points,work.points,locks);
		work.checkGeometry(original.points);
		work.snapshot().validateBranches();
		return work;
	}

	private static BlockPos normal(BlockPos a,BlockPos b) {
		return new BlockPos(Integer.signum(a.getZ()-b.getZ()),0,Integer.signum(b.getX()-a.getX()));
	}

	// Materialize legacy L bends so the gap stays constant on both sides of each corner.
	private record Profile(List<Point> points,List<String> presets,List<BlockPos> normals) {
		static Profile read(RouteDraft.Copy copy) {
			var points=new ArrayList<Point>();
			var presets=new ArrayList<String>();
			var normals=new ArrayList<BlockPos>();
			for (int i=0;i<copy.points().size()-1;i++) {
				var a=copy.points().get(i);
				var b=copy.points().get(i+1);
				if (!a.junction().isEmpty() || !b.junction().isEmpty() || !copy.names().isEmpty())
					throw new IllegalArgumentException("请避开已命名的路口再创建平行线");
				points.add(a);
				presets.add(copy.presets().get(i));
				var bend=RouteCanvas.bend(a,b,false);
				if (!bend.equals(a.pos())) {
					points.add(new Point(bend,false,!a.xFirst(),""));
					presets.add(copy.presets().get(i));
					normals.add(normal(a.pos(),bend));
				}
				normals.add(normal(bend,b.pos()));
			}
			points.add(copy.points().get(copy.points().size()-1));
			return new Profile(points,presets,normals);
		}

		RouteDraft.Copy shifted(int width,int gap,boolean reverse) {
			var result=new ArrayList<Point>();
			for (int i=0;i<points.size();i++) {
				var p=points.get(i);
				var a=normals.get(Math.max(0,i-1));
				var b=normals.get(Math.min(i,normals.size()-1));
				BlockPos dir=a.equals(b)?a:a.add(b);
				if (dir.equals(BlockPos.ORIGIN)) throw new IllegalArgumentException("无法偏移折返或垂直线路");
				var pos=p.pos().add(dir.getX()*gap,0,dir.getZ()*gap);
				if (i>0 && !normal(result.get(i-1).pos(),pos).equals(a))
					throw new IllegalArgumentException("偏移会越过内侧拐点，请减小间距或反向");
				result.add(new Point(pos,p.station(),p.xFirst(),""));
			}
			var styles=new ArrayList<>(presets);
			if (reverse) {
				Collections.reverse(result);
				Collections.reverse(styles);
			}
			return new RouteDraft.Copy(width,result,styles,Map.of());
		}
	}

	/** Each new alignment connects to the previous one by a short common spine. */
	static RouteDraft array(RouteDraft original,int gap,int count,Set<BlockPos> locks,Predicate<BlockPos> valid) {
		if (count<1 || count>32 || gap==0 || Math.abs((long)gap)>32000)
			throw new IllegalArgumentException("间距应为 ±1 至 32000 格，新增 1 至 32 条");
		var profile=Profile.read(original.copy());
		if (original.points.size()+(profile.points.size()+1)*count>256)
			throw new IllegalArgumentException("阵列将超过 256 个控制点，请缩小选区或减少数量");
		IllegalArgumentException reason=null;
		for (boolean reverse:new boolean[]{false,true}) {
			var work=new RouteDraft();
			work.load(original.snapshot());
			try {
				var entry=profile.points.get(reverse?profile.points.size()-1:0);
				if (entry.station()) throw new IllegalArgumentException("车站不能作为接线点，请在站外插点");
				var anchor=entry.pos();
				for (int n=1;n<=count;n++) {
					var shifted=profile.shifted(original.gauge,n*gap,reverse);
					var start=shifted.points().get(0).pos();
					work.points.add(new Point(anchor,false,true,"",true));
					work.paste(shifted,start,valid);
					anchor=start;
				}
				RouteDraft.protectJunctions(original.points,work.points,locks);
				work.selectBranch(work.points.size()-1);
				return work;
			} catch (IllegalArgumentException rejected) { reason=rejected; }
		}
		throw reason;
	}
}
