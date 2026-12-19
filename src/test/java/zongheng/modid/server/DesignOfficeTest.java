package zongheng.modid.server;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DesignOfficeTest {
	private final UUID owner=UUID.randomUUID(),guest=UUID.randomUUID(),other=UUID.randomUUID();

	private Project project() {
		var p=new Project();
		p.owner=owner;
		p.ownerName="发起人";
		p.version=3;
		p.draft=new Draft("设计","default",5,List.of(new Point(BlockPos.ORIGIN,false,true,""),
			new Point(BlockPos.ORIGIN.east(9),false,true,"")),Map.of(),Map.of());
		p.plan=new Plan(List.of(),List.of(),List.of(),List.of(),List.of());
		return p;
	}

	private Project preview(Project p) {
		var trial=project();
		trial.id=p.id;
		trial.need=Map.of("a",33,"b",4);
		trial.draft=new Draft("北线","default",5,List.of(new Point(BlockPos.ORIGIN,false,true,""),
			new Point(BlockPos.ORIGIN.east(24),false,true,"")),Map.of(),Map.of());
		return trial;
	}

	@Test void onlyDesignersMayTakeAndOnlyHolderCanSaveWithCurrentToken() {
		var p=project();
		var d=p.design;
		p.invites.add(other);
		assertThrows(IllegalArgumentException.class,()->d.grant(p,guest,other,"设计"));
		assertThrows(IllegalArgumentException.class,()->d.manage(p,other,"take",1));
		d.grant(p,owner,guest,"设计");
		d.grant(p,owner,other,"协作");
		assertTrue(p.canSee(guest,false));
		assertFalse(p.crew.supervisor(p,guest));
		d.manage(p,guest,"take",100);
		var token=d.snapshot(p,guest,101).lease();
		assertFalse(token.isBlank());
		assertTrue(d.snapshot(p,other,101).lease().isEmpty());
		assertThrows(IllegalArgumentException.class,()->d.manage(p,other,"take",102));
		assertThrows(IllegalArgumentException.class,()->d.manage(p,owner,"take",102));
		assertThrows(IllegalArgumentException.class,()->d.manage(p,other,"release "+token,102));
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,owner,"",103));
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,other,token,103));
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,guest,"wrong",103));
		d.requireWrite(p,guest,token,104);
		d.manage(p,guest,"take",200);
		d.requireWrite(p,guest,token,DesignOffice.LEASE_MILLIS+110);
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,guest,token,DesignOffice.LEASE_MILLIS+200));
		d.manage(p,guest,"take",DesignOffice.LEASE_MILLIS+201);
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,guest,token,DesignOffice.LEASE_MILLIS+202));
		d.manage(p,owner,"revoke "+guest,DesignOffice.LEASE_MILLIS+203);
		assertFalse(p.canSee(guest,false));
		d.requireWrite(p,owner,"",DesignOffice.LEASE_MILLIS+204);
	}

	@Test void branchesAreImmutablePrivateAndIndependentOfApproval() {
		var p=project();
		var d=p.design;
		var original=p.draft;
		var candidate=preview(p);
		d.grant(p,owner,guest,"绘图者");
		d.manage(p,guest,"take",0);
		var token=d.snapshot(p,guest,1).lease();
		d.saveScheme(p,guest,"备选",token,candidate,2);
		assertEquals(original,p.draft);
		assertEquals(3,p.version);
		assertTrue(p.need.isEmpty());
		var scheme=d.snapshot(p,guest,3).schemes().get(0);
		assertEquals(37,scheme.materials());
		assertEquals(candidate.draft,scheme.draft());
		assertEquals("绘图者",scheme.author());
		assertThrows(IllegalArgumentException.class,()->d.saveScheme(p,guest,"备选",token,candidate,3));
		assertThrows(IllegalArgumentException.class,()->d.saveScheme(p,guest," ",token,candidate,3));
		assertThrows(IllegalArgumentException.class,()->d.manage(p,guest,"delete "+scheme.id(),4));
		candidate.version=1;
		assertThrows(IllegalArgumentException.class,()->d.saveScheme(p,guest,"过期",token,candidate,5));
		d.manage(p,owner,"release "+token,6);
		assertThrows(IllegalArgumentException.class,()->d.requireWrite(p,guest,token,7));
		var next=project();
		next.stage=Stage.REVIEW;
		next.design.inherit(next,p);
		assertNull(next.design.snapshot(next,guest));
		assertNull(next.view(other,true,false).team().design());
		assertEquals(scheme,next.design.snapshot(next,owner).schemes().get(0));
		assertThrows(IllegalArgumentException.class,()->next.design.grant(next,owner,other,"协作"));
		next.stage=Stage.OPEN;
		assertTrue(next.canSee(guest,false));
		assertFalse(next.canGive(guest));
		assertNull(next.view(guest).team());
		assertThrows(IllegalArgumentException.class,()->next.design.manage(next,guest,"take",10));
		next.design.manage(next,owner,"delete "+scheme.id(),11);
		assertTrue(next.design.snapshot(next,owner).schemes().isEmpty());
		assertEquals(1,p.design.snapshot(p,owner).schemes().size());
	}

	@Test void reloadKeepsDraftAccessAndSchemesButDropsLocks(@TempDir Path dir) {
		var store=new Store(dir);
		var p=project();
		p.design.grant(p,owner,guest,"设计");
		p.design.saveScheme(p,owner,"桥梁方案","",preview(p),100);
		p.design.manage(p,guest,"take",System.currentTimeMillis());
		assertTrue(p.view(guest).team().design().mine());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		store.save();
		var q=new Store(dir).data.projects.get(p.id);
		var board=q.view(guest).team().design();
		assertTrue(q.canSee(guest,false));
		assertEquals(1,board.schemes().size());
		assertFalse(board.mine());
		assertTrue(board.holder().isEmpty());
		assertFalse(Wire.JSON.toJson(q.view(guest).team()).contains(owner.toString()));
		assertThrows(IllegalArgumentException.class,()->q.design.requireWrite(q,guest,"",1));
		var legacy=Wire.JSON.fromJson("{}",Project.class);
		assertNotNull(legacy.design);
	}

	@Test void branchIdsAndDesignDetailsStayPrivateWithPhaseSchedules() {
		var p=project();
		p.stage=Stage.OPEN;
		p.phases=new Phases(new Draft("计划","default",5,List.of(new Point(BlockPos.ORIGIN,false,true,""),
			new Point(BlockPos.ORIGIN.east(9),false,true,""),new Point(BlockPos.ORIGIN.east(20),false,true,"")),Map.of(),Map.of()),List.of(2,3));
		p.invites.add(other);
		assertNull(p.view(other).team().phases());
		assertNull(p.view(other).team().design());
		// A review covers the submitted prefix only. Future phases stay private even for an OP.
		assertNull(p.view(other,true,false).team().phases());
		assertNotNull(p.view(owner).team().phases());
	}
}
