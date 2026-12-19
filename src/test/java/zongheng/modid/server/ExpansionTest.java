package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import net.minecraft.nbt.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;
import zongheng.modid.Transit;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExpansionTest {
	@BeforeAll static void start() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	@Test void receiptMustMatchActualReloadSource(@TempDir Path dir) throws Exception {
		var player=new NbtCompound();
		player.putString("zongheng:transaction","new");
		NbtIo.writeCompressed(player,dir.resolve("player.dat"));
		var data=new NbtCompound();
		var level=new NbtCompound();
		level.put("Data",data);
		var old=player.copy();
		old.putString("zongheng:transaction","old");
		data.put("Player",old);
		NbtIo.writeCompressed(level,dir.resolve("level.dat"));
		assertTrue(InventoryOps.confirmed(dir.resolve("player.dat"),false,"new"));
		assertFalse(InventoryOps.confirmed(dir.resolve("level.dat"),true,"new"));
		assertTrue(InventoryOps.confirmed(dir.resolve("level.dat"),true,"old"));
		assertFalse(InventoryOps.confirmed(dir.resolve("missing"),false,"new"));
	}

	@Test void unspentSuppliesBelongToEachContributor() {
		var a=UUID.randomUUID();
		var b=UUID.randomUUID();
		var p=new Project();
		p.owner=a;
		p.stage=Stage.READY;
		p.ledger.give(a,"ice",10);
		p.ledger.give(b,"ice",12);
		p.ledger.spend(Map.of("ice",7));
		var refunds=new HashMap<UUID,Map<String,Integer>>();
		p.ledger.withdraw(a,refunds);
		p.ledger.withdraw(a,refunds);
		assertEquals(Map.of("ice",3),refunds.get(a));
		assertEquals(Map.of("ice",12),p.ledger.stock());
		assertEquals(3,p.ledger.missing("ice",22));
		assertEquals(19,p.ledger.net(null).get("ice"));
		assertEquals(12,p.ledger.net(b).get("ice"));
	}

	@Test void automaticWaitSurvivesTwoLoads(@TempDir Path dir) {
		var store=new Store(dir);
		var p=new Project();
		p.stage=Stage.PAUSED;
		p.recover=true;
		p.plan=new Plan(List.of(),List.of(),List.of(),List.of(),List.of());
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		store.save();
		var reloaded=new Store(dir);
		reloaded.save();
		assertTrue(new Store(dir).data.projects.get(p.id).recover);
	}

	@Test void pendingRetirementSurvivesDraftCancellation(@TempDir Path dir) {
		var store=new Store(dir);
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.stage=Stage.CANCELLED;
		p.draft=new Draft("old","default",5,List.of(),Map.of(),Map.of());
		p.registered.put("own","stamp");
		p.pendingRegistration.put("maybe","digest");
		store.archive(p);
		store.save();
		var copy=new Store(dir);
		var pending=copy.data.withdrawals.get(p.id);
		assertEquals(p.registered,pending.registered);
		assertEquals(p.pendingRegistration,pending.pendingRegistration);
		assertTrue(copy.data.projects.isEmpty());
	}

	@Test void privatePresetCanReleaseQuotaButReferencesStayUsable(@TempDir Path dir) {
		var store=new Store(dir);
		var library=new LibraryService(store,new Config());
		var v=new Store.Library();
		v.owner=UUID.randomUUID();
		store.data.presets.put(v.id,v);
		assertThrows(IllegalArgumentException.class,()->library.shelve(v.id,UUID.randomUUID(),true));
		var p=new Project();
		p.draft=new Draft("line",v.id,5,List.of(),Map.of(),Map.of());
		store.data.projects.put(p.id,p);
		assertThrows(IllegalArgumentException.class,()->library.shelve(v.id,v.owner,true));
		store.data.projects.clear();
		library.shelve(v.id,v.owner,true);
		assertTrue(new Store(dir).data.presets.get(v.id).shelved);
		library.shelve(v.id,v.owner,false);
		assertFalse(v.shelved);
	}

	private Line line(String name,int x1,int x2,int z,int width,Stage stage) {
		var a=new BlockPos(x1,70,z);
		var b=new BlockPos(x2,70,z);
		var d=new Draft(name,"default",width,List.of(new Point(a,true,true,""),new Point(b,true,true,"")),Map.of(),Map.of());
		var summary=new Summary(name,"owner","world",d,1,stage,true,false,"","",0,1);
		return new Line(summary,List.of(a,b),Map.of(a.asLong(),"A",b.asLong(),"B"),List.of(),List.of(),0,List.of(),"");
	}

	@Test void transferOnlyBetweenOperatingAccessibleStations() {
		var a=line("西城快线",0,80,0,0,Stage.OPEN);
		var b=line("东岸冰道",80,160,6,5,Stage.OPEN);
		var trip=Transit.route(List.of(a,b),a.path().get(0),b.path().get(1),false);
		assertEquals(1,trip.transfers());
		assertEquals(166,trip.distance());
		assertFalse(trip.steps().isEmpty());
		var paused=line("东岸冰道",80,160,6,5,Stage.PAUSED);
		assertNull(Transit.route(List.of(a,paused),a.path().get(0),b.path().get(1),true));
		var closed=new Line(b.info(),b.path(),b.cities(),List.of(),List.of(b.path().get(0)),1,List.of(),"");
		assertNull(Transit.route(List.of(a,closed),a.path().get(0),b.path().get(1),false));
	}

	@Test void catalogDoesNotPublishPrivateDraftOrCrossDimensions() {
		var list=new ArrayList<Project>();
		var user=UUID.randomUUID();
		for(int i=0;i<27;i++) {
			var p=new Project();
			p.owner=UUID.randomUUID();
			p.stage=Stage.OPEN;
			p.dimension=i==24?"nether":"world";
			list.add(p);
		}
		var old=list.remove(0);
		var draft=new Project();
		draft.id=old.id;
		draft.dimension="world";
		draft.owner=old.owner;
		draft.operating=old;
		list.add(0,draft);
		assertEquals(old,Catalog.page(list,user,false,"world",0,"").projects().get(0));
		var second=Catalog.page(list,user,false,"world",1,"");
		assertFalse(second.more());
		assertEquals(10,second.projects().size());
		assertTrue(second.projects().stream().noneMatch(p->p.dimension.equals("nether")));
		var live=Catalog.page(list,user,false,null,0,list.get(25).id);
		assertTrue(live.more());
		assertSame(list.get(25),live.projects().get(20));
		assertEquals(7,Catalog.page(list,user,false,null,1,"").projects().size());
	}

	@Test void routingCanPreferDistanceOrTransferCount() {
		var a=line("西",0,80,0,0,Stage.OPEN);
		var b=line("东",80,160,0,5,Stage.OPEN);
		var start=a.path().get(0);
		var end=b.path().get(1);
		var local=line("直达",0,160,0,5,Stage.OPEN);
		var longWay=new Line(local.info(),List.of(start,start.south(40),end.south(40),end),
			local.cities(),List.of(),List.of(),0,List.of(),"");
		var lines=List.of(a,b,longWay);
		var fast=Transit.route(lines,start,end,false);
		assertEquals(160,fast.distance());
		assertEquals(1,fast.transfers());
		var easy=Transit.route(lines,start,end,true);
		assertEquals(240,easy.distance());
		assertEquals(0,easy.transfers());
	}

	@Test void stationAliasesAndHeightChangesSurviveMapSimplification() {
		var p=new Project();
		var a=new BlockPos(1,70,5);
		var b=a.east(256);
		var up=b.up().east();
		p.draft=new Draft("long","default",0,List.of(new Point(a,true,true,""),new Point(b,true,true,"")),Map.of(),Map.of());
		p.crew.cities.put(b.asLong(),"东港");
		var points=new ArrayList<BlockPos>();
		for(int i=0;i<257;i++) points.add(a.east(i));
		points.add(up);
		points.add(up.east());
		p.plan=new Plan(List.of(),List.of(),List.of(),points,List.of(),List.of(a.east(44)));
		p.owner=UUID.randomUUID();
		var line=Catalog.line(p,p.owner);
		assertEquals(List.of(a,a.east(44),b,up,up.east()),line.path());
		assertEquals("东港",line.cities().get(b.asLong()));
	}

	@Test void compressedMapKeepsBranchStartsAfterReload(@TempDir Path dir) {
		var p=new Project();
		var joint=new BlockPos(40,70,42);
		var a=joint.west(10);
		var b=joint.east(14);
		var c=joint.south(17);
		p.draft=new Draft("分岔","default",0,List.of(new Point(a,false,true,""),new Point(joint,false,true,"车场"),
			new Point(b,true,true,""),new Point(joint,false,true,"",true),new Point(c,true,true,"")),Map.of(),Map.of());
		var points=new ArrayList<BlockPos>();
		for (int i=0;i<=24;i++) points.add(a.east(i));
		for (int i=0;i<=17;i++) points.add(joint.south(i));
		p.plan=new Plan(List.of(),List.of(),List.of(),points,List.of(),List.of(joint));
		p.owner=UUID.randomUUID();
		var store=new Store(dir);
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		store.save();
		var loaded=new Store(dir).data.projects.get(p.id);
		assertEquals(p.draft,loaded.draft);
		assertEquals(Set.of(25),loaded.draft.centerBreaks());
		var line=Catalog.line(loaded,p.owner);
		assertEquals(List.of(a,joint,b,joint,c),line.path());
		assertEquals(Set.of(3),line.pathBreaks());
		assertEquals(line,Catalog.line(loaded,p.owner));
	}

	@Test void upgradeChecksOldArchivesWithoutReopeningPlans(@TempDir Path dir) {
		var store=new Store(dir);
		var p=new Project();
		p.owner=UUID.randomUUID();
		p.stage=Stage.REJECTED;
		p.draft=new Draft("old","default",0,List.of(),Map.of(),Map.of());
		p.registered.put("old:road","fingerprint");
		store.archive(p);
		// Simulate the 1.4 index. The only surviving ownership record is in the archive.
		store.data.withdrawals.clear();
		store.data.checkedArchives=false;
		store.save();
		var upgraded=new Store(dir);
		for(int i=0;i<4;i++) upgraded.migrateOne(Runnable::run);
		assertTrue(upgraded.data.checkedArchives);
		assertEquals(p.registered,upgraded.data.withdrawals.get(p.id).registered);
		assertTrue(upgraded.data.projects.isEmpty());
		upgraded.data.withdrawals.clear();
		upgraded.save();
		var next=new Store(dir);
		for(int i=0;i<4;i++) next.migrateOne(Runnable::run);
		assertTrue(next.data.withdrawals.isEmpty());
	}
}
