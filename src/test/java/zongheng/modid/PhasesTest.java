package zongheng.modid;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PhasesTest {
	private Point at(int x,int z,boolean start) {
		return new Point(new BlockPos(x,64,z),false,true,"",start);
	}

	private final Draft d=new Draft("分期","default",5,List.of(at(0,0,false),at(40,0,false),at(80,0,false),
		at(40,0,true),at(40,40,false)),Map.of("@segment.1","b","@segment.3","c","@label.1","支线"),
		Map.of(at(40,0,false).pos().asLong(),"中站"));

	@Test void firstStageReservesOnlyIncludedLegsAndFinalIsOriginal() {
		var phases=new Phases(d,List.of(2,3,5));
		var first=phases.stage(0);
		assertEquals(2,first.points().size());
		assertEquals(Set.of("default"),first.presets());
		assertFalse(first.choices().containsKey("@label.1"));
		assertEquals(Set.of("default","b"),phases.stage(1).presets());
		assertEquals(d,phases.stage(2));
		assertEquals(1,phases.index(phases.stage(1)));
		assertEquals(-1,phases.index(new Draft("其他","default",5,List.of(),Map.of(),Map.of())));
	}

	@Test void cannotSplitAtOrphanedBranchOrSkipFinalPoint() {
		for (var ends:List.of(List.of(1,5),List.of(2,4,5),List.of(2,2,5),List.of(3,2,5),List.of(2,3),List.<Integer>of()))
			assertThrows(IllegalArgumentException.class,()->new Phases(d,ends));
	}

	@Test void customNamesMustReferToARealStrand() {
		for(String key:List.of("@label.2","@color.-1","@label.00")) {
			var invalid=new Draft(d.title(),d.preset(),d.width(),d.points(),Map.of(key,"invalid"),Map.of());
			assertThrows(IllegalArgumentException.class,invalid::presets);
		}
	}
}
