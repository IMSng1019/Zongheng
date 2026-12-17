package zongheng.modid.plan;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.*;
import zongheng.modid.Model.*;
import zongheng.modid.template.*;

import java.io.ByteArrayOutputStream;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PlannerInspectionTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}
	static Point p(int z,int y) { return new Point(new BlockPos(0,y,z),false,true,""); }
	static Plan route(List<Template> set,int length,int rise,Map<String,String> choices) {
		return RoutePlanner.plan(new Draft("check","set",0,List.of(p(0,64),p(length-1,64+rise)),choices,Map.of()),
			set,(x,z)->62,50000);
	}
	static NbtList xyz(int x,int y,int z) {
		var a=new NbtList();
		for (int n : new int[]{x,y,z}) a.add(NbtInt.of(n));
		return a;
	}
	static void add(NbtList blocks,int x,int y,int z,int state) {
		NbtCompound b=new NbtCompound();
		b.put("pos",xyz(x,y,z));
		b.putInt("state",state);
		blocks.add(b);
	}
	static byte[] rail(int length,boolean powerRail,boolean remoteSource) throws Exception {
		var root=new NbtCompound();
		root.put("size",xyz(8,2,length));
		var pal=new NbtList();
		for (String name:List.of("minecraft:stone",powerRail?"minecraft:powered_rail":"minecraft:rail","minecraft:redstone_block")) {
			var tag=new NbtCompound();
			tag.putString("Name",name);
			pal.add(tag);
		}
		root.put("palette",pal);
		var b=new NbtList();
		for (int z=0;z<length;z++) {
			for (int x=0;x<8;x++) add(b,x,0,z,remoteSource && x==7?2:0);
			for (int x:new int[]{1,3}) add(b,x,1,z,1);
		}
		root.put("blocks",b);
		var bytes=new ByteArrayOutputStream();
		NbtIo.writeCompressed(root,bytes);
		return bytes.toByteArray();
	}
	static void accepted(Plan p) {
		assertTrue(p.issues().stream().noneMatch(Issue::blocking),p.issues().toString());
	}
	@Test void fullPoweredStraightMustRejectMissingPower() throws Exception {
		var pieces=Templates.read(Map.of("track.nbt",rail(8,true,false)),List.of());
		var plan=route(pieces,8,0,Map.of());
		assertEquals(16,plan.cells().stream().filter(c->c.state().isOf(Blocks.POWERED_RAIL)).count());
		assertTrue(plan.issues().stream().anyMatch(Issue::blocking),"accepted 16 unpowered powered rails "+plan.issues());
	}
	@Test void shortFillCannotCountDisconnectedRedstoneDecoration() throws Exception {
		var pieces=Templates.read(Map.of("track.nbt",rail(8,true,true)),List.of());
		var plan=route(pieces,3,0,Map.of());
		assertEquals(6,plan.cells().stream().filter(c->c.state().isOf(Blocks.POWERED_RAIL)).count());
		assertEquals(3,plan.cells().stream().filter(c->c.state().isOf(Blocks.REDSTONE_BLOCK) && Math.abs(c.pos().getX())==5).count());
		assertTrue(plan.issues().stream().anyMatch(Issue::blocking),"accepted 6 unpowered rails, closest redstone at least 4 blocks away "+plan.issues());
	}
	@Test void lockedEightAndThreeHaveAValidFourByThreeSolution() throws Exception {
		var pieces=Templates.read(Map.of("a.nbt",rail(8,false,false),"b.nbt",rail(3,false,false)),
			List.of("lock 0","kind 1 FILLER 0","lock 1"));
		assertEquals(Kind.FILLER,pieces.get(1).kind());
		assertTrue(pieces.stream().allMatch(t->t.problem().isBlank()));
		accepted(route(pieces,12,0,Map.of()));
	}
	@Test void automaticChoiceMustTryFittingSlopeFromSameSet() {
		var pieces=Templates.defaults();
		accepted(route(pieces,11,5,Map.of("SLOPE","k=0.5斜坡")));
		accepted(route(pieces,11,5,Map.of()));
	}
	@Test void protectedThreeBlockFillerIsEnoughForEightPlusSix() throws Exception {
		var pieces=Templates.read(Map.of("a.nbt",rail(8,false,false),"b.nbt",rail(3,false,false)),
			List.of("lock 0","kind 1 FILLER 0","lock 1"));
		accepted(route(pieces,14,0,Map.of()));
	}

	@Test void localBridgeLockCannotBeSplitByVerticalExtension() throws Exception {
		Map<String,byte[]> source=new LinkedHashMap<>();
		for (String file:List.of("直线 桥1.litematic","直线.litematic")) {
			try (var in=getClass().getResourceAsStream("/data/zongheng/templates/"+file)) {
				assertNotNull(in);
				source.put(file,in.readAllBytes());
			}
		}
		var pieces=Templates.read(source,List.of("lock 0 2 2 3 4 4 4"));
		var bridge=pieces.get(0);
		assertEquals(Kind.BRIDGE,bridge.kind());
		assertFalse(bridge.permits(net.minecraft.util.math.Direction.Axis.Y,3,15));
		Draft d=new Draft("锁区","set",0,List.of(p(-4,64),p(17,64)),Map.of(),Map.of());
		Plan plan=RoutePlanner.plan(d,pieces,(x,z)->z<0||z>=13?62:40,50000);
		long added=plan.cells().stream().filter(c->c.derived() && c.pier() && c.pos().getY()>=44 && c.pos().getY()<52).count();
		assertTrue(plan.issues().stream().anyMatch(Issue::blocking)||added==0,"stretched across forbidden y2/y3 boundary, "+added+" cells added, "+plan.issues());
	}

	@Test void ordinaryRailOnContinuousFoundationIsAccepted() throws Exception {
		// Unaltered coverage control for the actual supplier path.
		accepted(route(Templates.read(Map.of("track.nbt",rail(9,false,false)),List.of()),9,0,Map.of()));
	}

	@Test void slopeRenameDoesNotChangeComputedPitch() throws Exception {
		String name="k=0.25斜坡.litematic";
		try(var in=getClass().getResourceAsStream("/data/zongheng/templates/"+name)) {
			var files=Map.of(name,in.readAllBytes());
			var original=Templates.read(files,List.of()).get(0);
			var renamed=Templates.read(files,List.of("name 0 东郊缓坡")).get(0);
			assertEquals(original.blocks(),renamed.blocks());
			assertEquals(original.ports(),renamed.ports());
			assertEquals(new Profile(new Piece(original,0)).pitch,new Profile(new Piece(renamed,0)).pitch);
		}
	}

	@Test void lengthSearchCensus() throws Exception {
		var pieces=Templates.read(Map.of("a.nbt",rail(8,false,false),"b.nbt",rail(3,false,false)),
			List.of("lock 0","kind 1 FILLER 0","lock 1"));
		List<Integer> rejected=new ArrayList<>(),unexpected=new ArrayList<>();
		int possible=0;
		for(int n=2;n<=64;n++) {
			boolean fits=false;
			for(int i=0;8*i<=n;i++) if((n-8*i)%3==0) fits=true;
			if(fits) possible++;
			boolean accepted=route(pieces,n,0,Map.of()).issues().stream().noneMatch(Issue::blocking);
			if(fits&&!accepted) rejected.add(n);
			if(accepted&&!fits) unexpected.add(n);
		}
		assertTrue(rejected.isEmpty()&&unexpected.isEmpty(),"solvable="+possible+" missed="+rejected.size()+" missing="+rejected+" impossible accepted="+unexpected);
	}
}
