package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Templates;

import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ReplySizeTest {
	private static Draft line(int length) {
		var at=new BlockPos(1800050,72,532922);
		return new Draft("长线","default",0,List.of(new Point(at,false,true,""),
			new Point(at.south(length),false,true,"")),Map.of(),Map.of());
	}

	@Test void longRouteRepliesSeparateCurrentHistoricalAndMaterialData() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.ownerName="Alpha";
		p.dimension="minecraft:overworld";
		p.version=2;
		p.beforeVersion=1;
		p.before=line(8192);
		p.draft=line(8180);
		p.plan=Construction.ordered(RoutePlanner.plan(p.draft,Templates.defaults(),(x,z)->70,180000));
		assertTrue(p.plan.cells().size()>85000);
		for (var c:p.plan.cells()) Site.cost(p.need,c.state());
		int preview=measure(p,Action.PREVIEW);
		int materials=measure(p,Action.GIVE);
		assertTrue(materials*100<preview);
	}

	// Only assert payload shape and size ratios. Wall times depend on the test machine.
	private int measure(Project p,Action action) {
		var snapshots=new ArrayList<Long>();
		var encoding=new ArrayList<Long>();
		int bytes=0;
		for (int i=0;i<7;i++) {
			long start=System.nanoTime();
			var view=p.view(p.owner,false,action==Action.GIVE);
			var reply=new Reply(action,"",false,List.of(p.info(p.owner)),List.of(),view,Map.of(),Map.of(),List.of(),1);
			long built=System.nanoTime();
			assertTrue(view.beforeCells().isEmpty());
			assertEquals(action==Action.GIVE,view.plan()==null);
			byte[] data=CompletableFuture.supplyAsync(()->Wire.compress(reply)).join();
			long encoded=System.nanoTime();
			if (i>=2) {
				snapshots.add((built-start)/1000);
				encoding.add((encoded-built)/1000);
			}
			bytes=data.length;
		}
		Collections.sort(snapshots);
		Collections.sort(encoding);
		System.out.printf("%s cells=%d bytes=%d snapshot_us=%d encode_us=%d%n",action,p.plan.cells().size(),
			bytes,snapshots.get(2),encoding.get(2));
		return bytes;
	}
}
