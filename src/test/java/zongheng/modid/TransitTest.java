package zongheng.modid;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TransitTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Line line(String name,List<BlockPos> path,Set<Integer> breaks,List<BlockPos> joints) {
		var points=new java.util.ArrayList<Point>();
		for(int i=0;i<path.size();i++) points.add(new Point(path.get(i),false,true,"",breaks.contains(i)));
		var draft=new Draft(name,"default",0,points,Map.of(),Map.of());
		var info=new Summary(name,"测试","minecraft:overworld",draft,1,Stage.OPEN,true,false,"","",0,0);
		return new Line(info,path,Map.of(),joints,List.of(),0,List.of(),"",breaks);
	}

	@Test void travelBetweenBranchesUsesOnlyConstructedSegments() {
		var west=new BlockPos(0,65,0);
		var east=west.east(60);
		var terminal=east.south(50).west(44);
		var branch=west.north(30);
		var spur=east.north(25);
		var trunk=line("干线",List.of(west.west(20),west,east,east.south(50),terminal,
			west,branch,east,spur),Set.of(5,7),List.of(west,east));
		var branchTrip=Transit.route(List.of(trunk),terminal,branch,false);
		assertEquals(44+50+60+30,branchTrip.distance());
		assertEquals(0,branchTrip.transfers());
		assertEquals(30+60+25,Transit.route(List.of(trunk),branch,spur,true).distance());
		assertNull(Transit.route(List.of(trunk),terminal.west(),spur,false));

		var next=line("延伸",List.of(terminal,terminal.west(10)),Set.of(),List.of());
		var transfer=Transit.route(List.of(trunk,next),terminal.west(10),branch,false);
		assertEquals(10+branchTrip.distance(),transfer.distance());
		assertEquals(1,transfer.transfers());
	}
}
