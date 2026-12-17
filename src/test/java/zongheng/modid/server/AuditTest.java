package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static zongheng.modid.server.Audit.Result.*;

class AuditTest {
	private static final BlockPos TRACK = new BlockPos(18, 75, -3);
	private static final long KEY = TRACK.asLong();

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Project line() {
		var p = new Project();
		p.stage = Stage.OPEN;
		p.version = 3;
		p.plan = new Plan(List.of(new Cell(TRACK, Blocks.POWERED_RAIL.getDefaultState(), "牵引", false, false)),
				List.of(), List.of(), List.of(), List.of());
		return p;
	}

	private static void pass(Project p, int tick, Audit.Result sample) {
		p.audit.sample(p, KEY, sample, tick);
		p.audit.commit(p);
	}

	@Test void transientOrUnloadedPowerLossDoesNotCutService() {
		var p = line();
		pass(p, 0, POWER);
		pass(p, 19, POWER);
		assertTrue(p.faults.isEmpty());
		assertFalse(Atp.issues(p, 1).get(0).blocking());
		pass(p, 20, OK);
		assertTrue(Atp.issues(p, 1).isEmpty());
		pass(p, 50, POWER);
		pass(p, 70, UNKNOWN);
		pass(p, 120, POWER);
		assertTrue(p.faults.isEmpty());
		pass(p, 140, POWER);
		assertEquals(Set.of(KEY), p.faults);
		pass(p, 180, UNKNOWN);
		assertEquals(Set.of(KEY), p.faults);
		assertTrue(Atp.status(p).contains("覆盖 0/1"));
		pass(p, 200, OK);
		assertTrue(p.faults.isEmpty());
	}

	@Test void reloadRetainsLastCompletePassOnly(@TempDir Path path) {
		var p = line();
		var store = new Store(path);
		store.data.projects.put(p.id, p);
		store.write(p.file(), p.plan);
		pass(p, 0, POWER);
		pass(p, 20, POWER);
		p.audit.sample(p, KEY, OK, 40);
		store.save();
		var loaded = new Store(path).data.projects.get(p.id);
		var issue = Atp.issues(loaded, 1).get(0);
		assertEquals(TRACK, issue.pos());
		assertTrue(issue.reason().contains("断电"));
		assertTrue(issue.blocking());
		pass(loaded, 0, OK);
		assertTrue(Atp.issues(loaded, 1).isEmpty());
	}

	@Test void draftRefersToOperatingVersionAndKeepsManualProgress() {
		var p = line();
		var draft = new Project();
		assertThrows(IllegalArgumentException.class, () -> Atp.request(draft));
		draft.operating = p;
		p.nextAudit = 500;
		Atp.request(draft);
		assertEquals(0, p.nextAudit);
		assertTrue(Atp.status(draft).contains("已排队"));
		p.monitor = 1;
		Atp.request(draft);
		assertEquals(1, p.monitor);
		pass(p, 0, STRUCTURE);
		assertTrue(Atp.issues(draft, 0).isEmpty());
		assertTrue(Atp.issues(draft, 1).get(0).reason().contains("运营 v3"));
		pass(p, 20, POWER);
		assertEquals(Set.of(KEY), p.faults);
		assertTrue(Atp.issues(draft, 1).get(0).blocking());
		assertTrue(draft.faults.isEmpty());
	}
}
