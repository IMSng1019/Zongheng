package zongheng.modid.client;

import net.minecraft.block.AbstractRailBlock;
import zongheng.modid.Model.Cell;
import zongheng.modid.Model.View;
import zongheng.modid.template.Material;

import java.util.IdentityHashMap;
import java.util.List;

/** Preview the server's exact placement order without sending construction commands. */
final class BuildPlayback {
	private static final int DURATION=400;
	private List<Cell> cells=List.of();
	private IdentityHashMap<Cell,Integer> order;
	private int frame, cursor;
	private boolean running;
	private int speed=1;

	boolean active() { return order!=null; }
	int cursor() { return cursor; }

	void start(View view) {
		cells=view.plan().cells();
		if (cells.isEmpty()) return;
		order=new IdentityHashMap<>(cells.size());
		for (int i=0;i<cells.size();i++) order.put(cells.get(i),i);
		frame=cursor=0;
		speed=1;
		running=true;
	}

	void stop() {
		running=false;
		cells=List.of();
		order=null;
		frame=cursor=0;
	}

	void tick() {
		if (running) seek(frame+speed);
	}

	private void seek(int next) {
		frame=Math.min(DURATION,Math.max(0,next));
		cursor=(int)Math.ceil((double)cells.size()*frame/DURATION);
		if (frame==DURATION) running=false;
	}

	boolean includes(Cell cell) {
		return !active() || order.getOrDefault(cell,Integer.MAX_VALUE)<cursor;
	}

	String status() {
		if (cursor==cells.size()) return "预演完成";
		Cell cell=cells.get(cursor);
		var state=cell.state();
		String stage=state.isAir()?"净空检查":state.getBlock() instanceof AbstractRailBlock?"铺轨":
				Material.machine(state) || state.hasBlockEntity()?"设备与接线":cell.pier()?"桥墩":"基础与主体";
		return stage+" · "+cursor+" / "+cells.size();
	}

	void rows(Editor screen) {
		screen.label(status(),ToolScreen.GOLD);
		screen.progress(cursor,cells.size());
		screen.pair(cursor==cells.size()?"重播":running?"暂停":"继续",()->{
			if (cursor==cells.size()) seek(0);
			running=!running;
		},"速度 ×"+speed,()->speed=speed>=8?1:speed*2);
		screen.pair("后退 10%",()->seek(frame-DURATION/10),"前进 10%",()->seek(frame+DURATION/10));
		screen.pair("定位当前格",()->screen.locate(cells.get(Math.min(cursor,cells.size()-1)).pos()),"退出预演",this::stop);
		screen.paragraph("按方案顺序演示，含已保留位置。不会实际施工、消耗材料或驱动红石。",ToolScreen.MUTED);
	}
}
