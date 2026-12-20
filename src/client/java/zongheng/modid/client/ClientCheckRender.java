package zongheng.modid.client;

import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.Cell;
import zongheng.modid.Zongheng;

import java.util.ArrayList;
import java.util.Arrays;

/** Development-only render submission benchmark. Does not include buffer swap or wait for the GPU. */
final class ClientCheckRender extends ToolScreen {
	private enum Mode { STATIC, PAN, ROTATE, STATUS, FAR, FAR_ROTATE }
	private static final int WARMUP=40, SAMPLES=120;
	private final long[] surface=new long[SAMPLES], scene=new long[SAMPLES];
	private final MapCamera cam=new MapCamera();
	private final Clip clip=new Clip();
	private final Blueprint near,far;
	// Keep section boundaries independent of the randomized player spawn.
	private final BlockPos center=new BlockPos(-1,-60,-1);
	private int mode, frame;

	ClientCheckRender() {
		super("纵横 · 逐格渲染测试");
		near=platform(28);
		far=platform(68);
	}

	private Blueprint platform(int radius) {
		var cells=new ArrayList<Cell>();
		for (int z=-radius;z<radius;z++) for (int x=-radius;x<radius;x++) {
			var p=center.add(x,0,z);
			cells.add(new Cell(p,Blocks.STONE.getDefaultState(),"路基",false,false));
			if (x%4==0) cells.add(new Cell(p.up(),Blocks.RAIL.getDefaultState(),"铁轨",false,false));
		}
		return new Blueprint(cells);
	}

	boolean finished() { return mode==Mode.values().length; }

	@Override void draw() {
		if (finished()) return;
		Mode current=Mode.values()[mode];
		var plan=current==Mode.FAR || current==Mode.FAR_ROTATE?far:near;
		cam.focus(center);
		cam.orbit=true;
		cam.zoom=plan==far?2.5/3:5;
		cam.layout(mapW,mapH);
		if (current==Mode.PAN) cam.pan(40*Math.sin(frame*.04),0);
		if (current==Mode.ROTATE || current==Mode.FAR_ROTATE) cam.rotate(2,0);
		mx=mapW/2;
		my=HEADER+mapH/2;
		g.enableScissor(0,HEADER,mapW,HEADER+mapH);
		g.draw();
		long start=System.nanoTime();
		terrain.render(this,cam,clip);
		g.draw();
		long middle=System.nanoTime();
		plan.render(this,cam,current!=Mode.STATUS,clip,false);
		g.draw();
		long end=System.nanoTime();
		g.disableScissor();
		if (frame>=WARMUP) {
			surface[frame-WARMUP]=middle-start;
			scene[frame-WARMUP]=end-middle;
		}
		if (++frame==WARMUP+SAMPLES) {
			Zongheng.LOGGER.info("ZONGHENG_RENDER {} {}x{} cells={} n={} surface_us={} scene_us={} (median/p95/max)",
				current,mapW,mapH,plan.size(),SAMPLES,stats(surface),stats(scene));
			frame=0;
			mode++;
		}
	}

	private static String stats(long[] samples) {
		Arrays.sort(samples);
		return samples[SAMPLES/2]/1000+"/"+samples[SAMPLES*95/100]/1000+"/"+samples[SAMPLES-1]/1000;
	}
}
