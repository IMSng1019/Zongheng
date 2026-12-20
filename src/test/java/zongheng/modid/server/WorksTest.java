package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorksTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	@Test void survivalLedgerIsConservedAcrossRecovery(@TempDir Path path) {
		Store store=new Store(path);
		Project p=new Project();
		UUID a=UUID.randomUUID(),b=UUID.randomUUID();
		p.owner=a;
		p.version=2;
		p.stage=Stage.PAUSED;
		p.cursor=1;
		p.filled.put(200L,"南湖直行");
		var pos=new BlockPos(-153,64,600);
		var cell=new Cell(pos,Blocks.POWERED_RAIL.getDefaultState(),"直线",false,false);
		p.plan=new Plan(List.of(cell),List.of(),List.of(),List.of(pos),List.of());
		store.write(p.file(),p.plan);
		store.data.projects.put(p.id,p);
		p.ledger.give(a,"stone",30);
		p.ledger.spend(Map.of("stone",20));
		p.ledger.give(b,"stone",13);
		assertEquals(0,p.ledger.missing("stone",43));
		assertThrows(IllegalStateException.class,()->p.ledger.spend(Map.of("stone",24)));
		store.save();
		Store read=new Store(path);
		Project q=read.data.projects.get(p.id);
		assertEquals(p.plan,q.plan);
		assertEquals(p.cursor,q.cursor);
		assertEquals(p.filled,q.filled);
		q.ledger.spend(Map.of("stone",5));
		q.ledger.settle(read.data.refunds);
		q.ledger.settle(read.data.refunds);
		assertEquals(5,read.data.refunds.get(a).get("stone"));
		assertEquals(13,read.data.refunds.get(b).get("stone"));
	}

	@Test void ownerCannotContributeBeforeConfirmation() {
		var p=new Project();
		p.owner=UUID.randomUUID();
		UUID guest=UUID.randomUUID();
		p.invites.add(guest);
		p.version=2;
		assertThrows(IllegalArgumentException.class,()->p.requireVersion(1));
		for (var stage:Stage.values()) {
			p.stage=stage;
			assertEquals(stage==Stage.READY || stage==Stage.PAUSED,p.canGive(guest));
			assertEquals(p.canGive(guest),p.canGive(p.owner));
			assertFalse(p.canGive(UUID.randomUUID()));
		}
	}

	@Test void onlyOperatorsPublishTheirOwnPresetsImmediately(@TempDir Path path) {
		var store=new Store(path);
		var library=new LibraryService(store,new Config());
		var preset=new Store.Library();
		preset.owner=UUID.randomUUID();
		store.data.presets.put(preset.id,preset);
		var request=new Request(Action.PUBLISH,preset.id,0,null,"",null,null);
		assertThrows(IllegalArgumentException.class,()->library.publish(request,UUID.randomUUID(),true));
		library.publish(request,preset.owner,false);
		assertTrue(preset.pending && !preset.published);
		library.publish(new Request(Action.DENY,preset.id,0,null,"",null,null),UUID.randomUUID(),true);
		library.publish(request,preset.owner,true);
		var saved=new Store(path).data.presets.get(preset.id);
		assertTrue(saved.published && !saved.pending,"OP 发布自己的预设不应等待审批");
	}

	@Test void filtersAndCosts() {
		var hopper=new HopperBlockEntity(BlockPos.ORIGIN,Blocks.HOPPER.getDefaultState());
		Construction.kit(hopper,"南湖右转");
		assertEquals(2,hopper.getStack(0).getCount());
		assertFalse(Construction.settled(hopper,"南湖右转"));
		hopper.getStack(0).decrement(1);
		assertTrue(Construction.settled(hopper,"南湖右转"));
		assertEquals(0,hopper.count(Items.STONE_BUTTON));
		assertEquals(22,hopper.count(Items.NAME_TAG));
		assertEquals(23,Site.KIT.get("minecraft:name_tag"));
		for(int i=1;i<5;i++) {
			assertEquals("占位符",hopper.getStack(i).getName().getString());
			assertEquals(i==1?6:5,hopper.getStack(i).getCount());
		}
		hopper.getStack(4).decrement(1);
		assertFalse(Construction.settled(hopper,"南湖右转"));
		Map<String,Integer> bill=new HashMap<>();
		for (int i=0;i<44-8+12-5;i++) Site.cost(bill,Blocks.STONE_BRICKS.getDefaultState());
		assertEquals(43,bill.get("minecraft:stone_bricks"));
	}

	@Test void splitPacketsRoundTrip() {
		byte[] blob=new byte[110000];
		new Random(8).nextBytes(blob);
		Request request=new Request(Action.UPLOAD,"",1,null,"铁路",Map.of("直线.nbt",blob),List.of());
		List<Request> decoded=new ArrayList<>();
		Wire.Inbox inbox=new Wire.Inbox();
		Wire.send(request,buf->{
			try { inbox.receive(buf,Request.class,decoded::add); }
			finally { buf.release(); }
		});
		assertEquals(1,decoded.size());
		assertArrayEquals(blob,decoded.get(0).files().get("直线.nbt"));
	}

	@Test void rejectWrappedCoordinates() {
		for (var pos:List.of(new BlockPos(0,4160,0),new BlockPos(67108864,64,0))) {
			assertThrows(IllegalArgumentException.class,()->Wire.JSON.toJson(pos));
		}
	}

	@Test void journalOnlyReplaysNewerConsumption(@TempDir Path dir) {
		var store=new Store(dir);
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.stage=Stage.BUILDING;
		p.version=1;
		var a=BlockPos.ORIGIN;
		var b=a.east();
		p.plan=new Plan(List.of(new Cell(a,Blocks.STONE.getDefaultState(),"基础",false,false),
			new Cell(b,Blocks.STONE.getDefaultState(),"基础",false,false)),List.of(),List.of(),List.of(),List.of());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		p.ledger.give(p.owner,"minecraft:stone",2);
		store.save();
		p.ledger.spend(Map.of("minecraft:stone",1));
		p.cursor=1;
		p.prepared.add(b.asLong());
		store.progress(p);
		var recovered=new Store(dir);
		var copy=recovered.data.projects.get(p.id);
		assertEquals(1,copy.cursor);
		assertEquals(Set.of(b.asLong()),copy.prepared);
		assertEquals(Map.of("minecraft:stone",1),copy.ledger.consumed());
		copy.prepared.clear();
		copy.ledger.settle(recovered.data.refunds);
		recovered.save();
		var second=new Store(dir);
		assertTrue(second.data.projects.get(p.id).prepared.isEmpty());
		assertEquals(Map.of("minecraft:stone",1),second.data.refunds.get(p.owner));
	}

	@Test void freeCheckpointSkipsOnlyItsOwnCharges(@TempDir Path path) {
		var store=new Store(path);
		var p=sample(store);
		var cost=Map.of("minecraft:blue_ice",1);
		p.ledger.give(p.owner,"minecraft:blue_ice",2);
		store.save();
		p.ledger.spend(cost);
		p.freeBatch=true;
		p.prepared.add(BlockPos.ORIGIN.asLong());
		store.progress(p);
		var recovered=new Store(path);
		var restored=recovered.data.projects.get(p.id);
		assertTrue(restored.freeBatch);
		Construction.charge(restored,restored.plan.cells().get(0));
		assertEquals(cost,restored.ledger.consumed());
		restored.ledger.settle(recovered.data.refunds);
		assertEquals(Map.of(p.owner,cost),recovered.data.refunds);
	}

	private Project sample(Store store) {
		Project p=new Project();
		p.owner=UUID.randomUUID();
		p.version=2;
		p.draft=new Draft("冰线","default",5,List.of(),Map.of(),Map.of());
		p.plan=new Plan(List.of(new Cell(BlockPos.ORIGIN,Blocks.BLUE_ICE.getDefaultState(),"冰",false,false)),
			List.of(),List.of(),List.of(),List.of());
		p.stage=Stage.READY;
		p.before=p.draft;
		p.beforeVersion=1;
		store.data.projects.put(p.id,p);
		store.write(p.id+"-1.plan",p.plan);
		store.write(p.file(),p.plan);
		return p;
	}

	@Test void previewsOmitHistoricalCells(@TempDir Path dir) {
		var p=sample(new Store(dir));
		var view=p.view(p.owner);
		assertEquals(1,view.beforeVersion());
		assertTrue(view.beforeCells().isEmpty());
	}

	@Test void repliesSurviveLaterInventoryChanges(@TempDir Path dir) {
		var p=sample(new Store(dir));
		p.need.put("blue_ice",10);
		var snapshot=p.view(p.owner);
		p.need.clear();
		assertEquals(10,snapshot.need().get("blue_ice"));
	}

	@Test void restartDoesNotReadPreviousPlans(@TempDir Path dir) throws Exception {
		var store=new Store(dir);
		var p=sample(store);
		store.save();
		java.nio.file.Files.writeString(dir.resolve(p.id+"-1.plan"),"damaged historical file");
		var copy=new Store(dir).data.projects.get(p.id);
		assertEquals(p.plan,copy.plan);
		assertEquals(1,copy.beforeVersion);
	}

	@Test void cancelledProjectsLeaveActiveIndex(@TempDir Path dir) {
		var store=new Store(dir);
		var p=sample(store);
		p.stage=Stage.CANCELLED;
		store.save();
		assertTrue(new Store(dir).data.projects.isEmpty());
	}

	@Test void currentVisitorsCannotReadEarlierReviewDrafts(@TempDir Path dir) {
		var p=sample(new Store(dir));
		p.beforeSubmitted=true;
		p.stage=Stage.OPEN;
		var visitor=UUID.randomUUID();
		assertTrue(p.canSee(visitor,false));
		assertNotNull(p.view(visitor,true,false).before());
		assertNull(p.view(visitor).before());
		assertEquals(0,p.view(visitor).beforeVersion());
	}

	@Test void archiveOfCancelledRevisionDoesNotTrackLiveLine(@TempDir Path dir) {
		var store=new Store(dir);
		var p=sample(store);
		p.stage=Stage.CANCELLED;
		p.operating=new Project();
		p.operating.stage=Stage.OPEN;
		store.archive(p);
		assertNotNull(p.operating);
		var copy=store.archived(store.find(p.id,p.version));
		assertNull(copy.operating);
		assertEquals(p.plan,copy.view(p.owner).plan());
	}

	@Test void privateArchiveAndRefundRemainAvailableToOwnerOnly(@TempDir Path dir) {
		var store=new Store(dir);
		var p=sample(store);
		p.stage=Stage.CANCELLED;
		p.ledger.give(p.owner,"ice",10);
		p.ledger.settle(store.data.refunds);
		store.save();
		var loaded=new Store(dir);
		assertTrue(loaded.page(UUID.randomUUID(),true,0).isEmpty());
		assertEquals(p.id,loaded.page(p.owner,false,0).get(0).id());
		assertTrue(loaded.page(p.owner,false,1).isEmpty());
		assertEquals(10,loaded.data.refunds.get(p.owner).get("ice"));
	}

	@Test void giveDoesNotReencodeGeometry(@TempDir Path dir) {
		var p=sample(new Store(dir));
		p.ledger.give(p.owner,"ice",2);
		var delta=p.view(p.owner,false,true);
		assertEquals(2,delta.given().get("ice"));
		assertNull(delta.plan());
		assertNull(delta.keep());
		assertTrue(delta.beforeCells().isEmpty());
	}
}
