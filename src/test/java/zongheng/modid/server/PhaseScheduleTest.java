package zongheng.modid.server;

import org.junit.jupiter.api.Test;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PhaseScheduleTest {
	private final Project p=new Project();

	@Test void retirementCannotRestartTheFirstPhaseAndTerminationSurvivesCancel() {
		p.draft=new Draft("线路","default",5,List.of(0,20,40).stream()
			.map(x->new Point(new BlockPos(x,64,0),false,true,"")).toList(),Map.of(),Map.of());
		PhaseSchedule.configure(p,"2");
		p.stage=Stage.RETIRED;
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.validate(p,p.phases.stage(0)));
		p.stage=Stage.DRAFT;
		p.operating=new Project();
		p.operating.phases=p.phases;
		PhaseSchedule.configure(p,"clear");
		assertNull(p.operating.phases);
	}

	@Test void eachExtensionWaitsForThePreviousOpening() {
		p.draft=new Draft("线路","default",0,List.of(0,20,40,60).stream()
			.map(x->new Point(new BlockPos(x,64,0),false,true,"")).toList(),Map.of(),Map.of());
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.configure(p,"1 2"));
		PhaseSchedule.configure(p,"2 3");
		var full=p.draft;
		var first=p.phases.stage(0);
		var second=p.phases.stage(1);
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.validate(p,second));
		PhaseSchedule.validate(p,first);
		p.draft=first;
		p.stage=Stage.READY;
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.validate(p,second));
		p.stage=Stage.OPEN;
		PhaseSchedule.validate(p,second);
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.validate(p,full));
		assertThrows(IllegalArgumentException.class,()->PhaseSchedule.configure(p,"2"));
		PhaseSchedule.configure(p,"clear");
		assertNull(p.phases);
		assertEquals(first,p.draft);
	}
}
