package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.*;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SalvageTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private Cell stone(BlockPos at) { return new Cell(at,Blocks.STONE.getDefaultState(),"路基",false,false); }
	private Plan plan(List<Cell> cells,List<BlockPos> feet) {
		return new Plan(cells,List.of(),List.of(),List.of(),feet);
	}

	@Test void neverTreatsIntermediateDraftAsFormerOperatingLine() {
		var p=new Project();
		p.version=6;
		p.beforeVersion=5;
		assertThrows(IllegalArgumentException.class,()->Decommission.source(p));
		p.stage=Stage.OPEN;
		assertThrows(IllegalArgumentException.class,()->Decommission.source(p));
		p.supersededVersion=2;
		assertEquals(2,Decommission.source(p));
		p.operating=new Project();
		assertThrows(IllegalArgumentException.class,()->Decommission.source(p));
		p.operating=null;
		p.stage=Stage.RETIRED;
		assertEquals(6,Decommission.source(p));
	}

	@Test void removedCandidatesProtectNewLineAndOtherReservations() {
		var at=BlockPos.ORIGIN;
		var cell=stone(at);
		var clearance=new Cell(at.east(),Blocks.AIR.getDefaultState(),"净空",false,false);
		var foot=at.east(2);
		var p=new Project();
		p.dimension="minecraft:overworld";
		p.version=8;
		p.stage=Stage.OPEN;
		p.plan=plan(List.of(clearance),List.of(foot));
		var prior=plan(List.of(cell,stone(at.east()),stone(foot),stone(at.up()),clearance),List.of());
		var index=Decommission.index(p.id,5,prior,p.plan);
		assertEquals(List.of(stone(at.up()),cell),index.candidates());
		assertTrue(index.matches(p,5));
		assertFalse(index.matches(p,4));
		assertFalse(Decommission.reservation(p,List.of(),foot).isEmpty());
		var other=new Project();
		other.dimension=p.dimension;
		other.stage=Stage.READY;
		other.plan=plan(List.of(cell),List.of(at.up()));
		assertFalse(Decommission.reservation(p,List.of(other),at).isEmpty());
		assertFalse(Decommission.reservation(p,List.of(other),at.up()).isEmpty());
		other.stage=Stage.RETIRED;
		assertEquals("",Decommission.reservation(p,List.of(other),at));
		p.stage=Stage.RETIRED;
		assertFalse(index.matches(p,5));
	}

	@Test void blockedOrGoneEntriesNeverQualifyForOverlay() {
		var cell=stone(BlockPos.ORIGIN);
		assertTrue(Decommission.equipment(new Cell(cell.pos(),Blocks.CHEST.getDefaultState(),"箱",false,false)));
		assertTrue(Decommission.equipment(new Cell(cell.pos(),Blocks.PISTON.getDefaultState(),"道岔",false,false)));
		assertTrue(Decommission.equipment(new Cell(cell.pos(),cell.state(),"桥墩",false,true)));
		assertFalse(Decommission.equipment(cell));
		var page=new RemovalPage(5,0,3,128,List.of(new Removal(cell,"",true),
			new Removal(cell,"共用",false),new Removal(cell,"",false)));
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.plan=plan(List.of(cell),List.of());
		var sparse=View.removals(p.info(p.owner),page);
		var back=Wire.JSON.fromJson(Wire.JSON.toJson(sparse),View.class);
		assertEquals(page,back.removal());
		assertNull(back.plan());
		assertEquals(1,back.removal().entries().stream().filter(Removal::matching).count());
	}
}
