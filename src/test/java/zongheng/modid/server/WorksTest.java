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

	@Test void filtersAndCosts() {
		var hopper=new HopperBlockEntity(BlockPos.ORIGIN,Blocks.HOPPER.getDefaultState());
		Construction.kit(hopper,"南湖右转");
		assertEquals(2,hopper.getStack(0).getCount());
		assertFalse(Construction.settled(hopper,"南湖右转"));
		hopper.getStack(0).decrement(1);
		assertTrue(Construction.settled(hopper,"南湖右转"));
		assertEquals(21,hopper.count(Items.STONE_BUTTON));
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
}
