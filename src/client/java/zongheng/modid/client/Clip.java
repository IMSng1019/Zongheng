package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import java.util.Arrays;

final class Clip {
	final int[] min=new int[3], max=new int[3];
	Clip() { reset(); }

	void reset() {
		Arrays.fill(min,Integer.MIN_VALUE);
		Arrays.fill(max,Integer.MAX_VALUE);
	}

	record Range(int left,int bottom,int north,int right,int top,int south) {}
	Range key() { return new Range(min[0],min[1],min[2],max[0],max[1],max[2]); }

	boolean contains(BlockPos p) {
		return p.getX()>=min[0] && p.getX()<=max[0] && p.getY()>=min[1]
			&& p.getY()<=max[1] && p.getZ()>=min[2] && p.getZ()<=max[2];
	}

	boolean intersects(BlockPos p) {
		return p.getX()+15>=min[0] && p.getX()<=max[0] && p.getY()+15>=min[1]
			&& p.getY()<=max[1] && p.getZ()+15>=min[2] && p.getZ()<=max[2];
	}

	void rows(ToolScreen screen) {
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
