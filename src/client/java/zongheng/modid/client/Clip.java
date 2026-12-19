package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import java.util.Arrays;
import java.util.Set;

final class Clip {
	final int[] min=new int[3], max=new int[3];
	private int roof=Integer.MAX_VALUE;
	private Mask mask;
	Clip() { reset(); }

	boolean cutaway() { return roof!=Integer.MAX_VALUE; }
	int ceiling() { return Math.min(max[1],roof); }
	void cutAt(int level) { roof=level; }
	void reveal(BlockPos p) {
		if (cutaway() && p.getY()>roof) roof=p.getY();
		if (!contains(p)) {
			var level=roof;
			reset();
			roof=level;
		}
	}

	void reset() {
		roof=Integer.MAX_VALUE;
		Arrays.fill(min,Integer.MIN_VALUE);
		Arrays.fill(max,Integer.MAX_VALUE);
	}

	record State(int left,int bottom,int north,int right,int top,int south,int roof) {}
	State snapshot() { return new State(min[0],min[1],min[2],max[0],max[1],max[2],roof); }

	void restore(State s) {
		min[0]=s.left; min[1]=s.bottom; min[2]=s.north;
		max[0]=s.right; max[1]=s.top; max[2]=s.south;
		roof=s.roof;
	}

	// Each change of model visibility needs a distinct cache key, without hashing the cells each frame.
	private static final class Mask {
		final Set<BlockPos> hidden;
		Mask(Set<BlockPos> hidden) { this.hidden=hidden; }
	}
	void hide(Set<BlockPos> hidden) { mask=hidden.isEmpty()?null:new Mask(hidden); }

	record Range(int left,int bottom,int north,int right,int top,int south,Mask mask) {}
	Range key() { return new Range(min[0],min[1],min[2],max[0],ceiling(),max[2],mask); }

	boolean contains(BlockPos p) {
		return p.getX()>=min[0] && p.getX()<=max[0] && p.getY()>=min[1]
			&& p.getY()<=ceiling() && p.getZ()>=min[2] && p.getZ()<=max[2]
			&& (mask==null || !mask.hidden.contains(p));
	}

	boolean intersects(BlockPos p) {
		return p.getX()+15>=min[0] && p.getX()<=max[0] && p.getY()+15>=min[1]
			&& p.getY()<=ceiling() && p.getZ()+15>=min[2] && p.getZ()<=max[2];
	}

	void rows(ToolScreen screen) {
		if (cutaway()) {
			screen.row("透视顶层 Y "+roof,()->screen.input("查看这一层及以下的规划",""+roof,s->{
				int y=Integer.parseInt(s);
				if (y < -2048 || y>2047) throw new IllegalArgumentException("顶层超出坐标范围");
				roof=y;
			}));
			screen.pair("降低 1 格",()->roof=Math.max(-2048,roof-1),"升高 1 格",()->roof=Math.min(2047,roof+1));
		}
		for(int i=0;i<3;i++) {
			int a=i;
			String axis="XYZ".substring(i,i+1);
			String span=min[a]==Integer.MIN_VALUE && max[a]==Integer.MAX_VALUE?"全部":min[a]==max[a]?""+min[a]:min[a]+" "+max[a];
			screen.row(axis+" 剖面 · "+span,()->screen.input(axis+" 层或下限 上限 · 留空重置",
				span.equals("全部")?"":span, input->{
					if (input.isEmpty()) {
						min[a]=Integer.MIN_VALUE;
						max[a]=Integer.MAX_VALUE;
						return;
					}
					var fields=input.split("[ ,，]+");
					if (fields.length<1 || fields.length>2) throw new IllegalArgumentException("请输入一个或两个整数");
					int lo=Integer.parseInt(fields[0]), hi=Integer.parseInt(fields[fields.length-1]);
					min[a]=Math.min(lo,hi);
					max[a]=Math.max(lo,hi);
				}));
		}
		screen.row("清除全部剖面",this::reset);
	}
}
