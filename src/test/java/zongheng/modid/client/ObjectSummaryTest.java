package zongheng.modid.client;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.SlabType;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ObjectSummaryTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static BlockPos p(int x,int z) { return new BlockPos(x,64,z); }
	private static Point point(int x,int z) { return new Point(p(x,z),false,true,""); }

	private View view(List<Cell> cells,List<Filter> filters,Map<String,Integer> bill,Set<Long> keep) {
		var draft=new Draft("试验","default",0,List.of(point(0,0),point(4,0),new Point(p(0,0),false,true,"",true),
			point(0,4)),Map.of(),Map.of());
		var centers=new ArrayList<BlockPos>();
		for (int j=0;j<=4;j++) centers.add(p(j,0));
		for (int j=0;j<=4;j++) centers.add(p(0,j));
		var plan=new Plan(cells,List.of(),filters,centers,List.of());
		var info=new Summary("test","","",draft,1,Stage.BUILDING,true,false,"","",2,cells.size());
		return new View(info,plan,null,Map.of(),bill,Map.of(),Map.of(),keep,Set.of(p(2,0).asLong()),
			Set.of(p(0,4).asLong()),Set.of(),0,0,List.of());
	}

	@Test void placementAnchorOverridesProximityAndFallbackUsesMeasuredCenters() {
		var stone=Blocks.STONE.getDefaultState();
		var cells=List.of(
			new Cell(p(2,0),stone,"桥梁 · 旋转90° · "+p(0,3).toShortString()+" · 截面2–5",false,true),
			new Cell(p(3,0),stone,"旧隧道",false,false),
			new Cell(p(0,4),Blocks.AIR.getDefaultState(),"净空",false,false));
		var result=ObjectSummary.build(view(cells,List.of(),Map.of("minecraft:stone",2),Set.of()));
		var main=result.lines().get(0);
		var spur=result.lines().get(1);
		assertEquals("隧道",main.structures().get(0).kind());
		assertEquals("桥梁",spur.structures().get(0).kind());
		assertEquals(2,spur.structures().get(0).leg());
		assertEquals(p(0,3),spur.structures().get(0).position());
		assertEquals(1,main.complete());
		assertEquals(1,spur.complete());
		assertEquals(2,spur.total());
		assertEquals(1,spur.blocked());
		assertEquals(1,spur.unknown());
		assertEquals(1,main.cost());
		assertEquals(1,spur.cost());
		assertEquals(0,result.unassigned());
	}

	@Test void perItemSharesReconcileWithAuthoritativeBillAndExcludeRetainedCells() {
		var stone=Blocks.STONE.getDefaultState();
		var slab=Blocks.SMOOTH_STONE_SLAB.getDefaultState().with(Properties.SLAB_TYPE,SlabType.DOUBLE);
		var cells=List.of(
			new Cell(p(3,0),stone,"直道",false,false),
			new Cell(p(0,4),stone,"直道",false,false),
			new Cell(p(4,0),slab,"直道",false,false),
			new Cell(p(0,3),slab,"直道",false,false));
		var bill=Map.of("minecraft:stone",1,"minecraft:smooth_stone_slab",3,"minecraft:name_tag",23,"minecraft:paper",5);
		var result=ObjectSummary.build(view(cells,List.of(new Filter(p(0,2),"路口")),bill,Set.of(p(3,0).asLong())));
		var main=result.lines().get(0);
		var spur=result.lines().get(1);
		assertFalse(main.items().containsKey("minecraft:stone"));
		assertEquals(1,spur.items().get("minecraft:stone"));
		assertEquals(23,spur.items().get("minecraft:name_tag"));
		assertEquals(3,main.items().get("minecraft:smooth_stone_slab")+spur.items().get("minecraft:smooth_stone_slab"));
		assertEquals(5,result.unassigned());
		assertEquals(32,result.unassigned()+main.cost()+spur.cost());
	}
}
