package zongheng.modid.server;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import zongheng.modid.Model.*;
import zongheng.modid.plan.AutoPlanner;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.Terrain;
import zongheng.modid.template.Templates;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class SharedJunctionsTest {
	private static final BlockPos JOINT=new BlockPos(0,64,0);

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	private static Project project(int width,BlockPos from,BlockPos to,Terrain terrain) {
		var p=new Project();
		p.dimension="minecraft:overworld";
		p.owner=UUID.randomUUID();
		p.draft=new Draft("线路","default",width,List.of(new Point(from,false,true,""),new Point(to,false,true,"")),
			Map.of(),width==0?Map.of(JOINT.asLong(),"湖畔"):Map.of());
		p.plan=RoutePlanner.plan(p.draft,Templates.defaults(),terrain,180000);
		p.stage=Stage.OPEN;
		p.version=1;
		assertTrue(p.plan.issues().stream().noneMatch(Issue::blocking),p.plan.issues().toString());
		return p;
	}

	private static Project main(int width) {
		return project(width,JOINT.west(40),JOINT.east(40),(x,z)->63);
	}

	private static Terrain against(Project host,boolean compatible) {
		var road=new SharedJunctions.Reservation(host.index(),host.draft,host.plan,compatible);
		return new Terrain() {
			@Override public int ground(int x,int z) { return 63; }
			@Override public Set<Direction> connections(BlockPos at,int width) {
				if (!host.plan.centers().contains(at)) return Set.of();
				if (at.getX()==40) return Set.of(Direction.WEST);
				if (at.getX()==-40) return Set.of(Direction.EAST);
				return Set.of(Direction.EAST,Direction.WEST);
			}
			@Override public boolean blocked(BlockPos p) { return host.index().containsKey(p.asLong()); }
			@Override public Predicate<Cell> blockedCells(Plan candidate) { return road.blocked(candidate); }
		};
	}

	@Test void endReuseAndJunctionWorkWithoutAllowingRetracingOrUnapprovedLand() {
		for (int width:new int[]{0,5,7}) {
			var host=main(width);
			var terrain=against(host,true);
			var side=project(width,JOINT.north(30),JOINT,terrain);
			var end=project(width,JOINT.east(40),JOINT.east(80),terrain);
			for (var project:List.of(side,end)) {
				var templates=Map.of("default",Templates.defaults());
				assertFalse(AutoPlanner.search(project.draft,templates,terrain,180000,8192).isEmpty());
				assertThrows(IllegalArgumentException.class,()->AutoPlanner.search(project.draft,templates,against(host,false),180000,8192));
			}
			assertTrue(host.plan.cells().stream().anyMatch(terrain.blockedCells(host.plan)));
			var stone=new Cell(JOINT,Blocks.STONE.getDefaultState(),"桥脚",false,true);
			var hopper=new Cell(JOINT,Blocks.HOPPER.getDefaultState(),"设备",false,false);
			assertFalse(SharedJunctions.covers(Set.of(JOINT),width,stone));
			assertFalse(SharedJunctions.covers(Set.of(JOINT),width,hopper));
		}
	}

	@Test void onlyTheOperatingVersionOwnsTheOpeningAndRetirementReleasesIt(@TempDir Path dir) {
		for (int width:new int[]{5,7}) {
			var host=main(width);
			var side=project(width,JOINT.north(30),JOINT,against(host,true));
			var roads=List.of(host,side);
			var openings=side.plan.cells().stream().filter(c->c.state().isAir()).map(c->c.pos().asLong())
				.filter(k->host.index().containsKey(k) && !host.index().get(k).state().isAir()).toList();
			assertFalse(openings.isEmpty());
			side.stage=Stage.REVIEW;
			SharedJunctions.refresh(roads);
			assertTrue(host.audit.held.isEmpty());
			side.stage=Stage.READY;
			SharedJunctions.refresh(roads);
			assertTrue(host.audit.held.containsAll(openings));
			assertTrue(host.audit.owners.isEmpty());
			side.stage=Stage.OPEN;
			SharedJunctions.refresh(roads);
			for (long key:openings) assertSame(side,host.audit.owners.get(key));
			var store=new Store(dir.resolve("width"+width));
			for (var p:roads) {
				store.data.projects.put(p.id,p);
				store.write(p.file(),p.plan);
			}
			store.save();
			var recovered=new Store(store.dir).data.projects;
			var live=recovered.get(host.id);
			var operator=recovered.get(side.id);
			SharedJunctions.refresh(recovered.values());
			for (long key:openings) assertSame(operator,live.audit.owners.get(key));
			var replacement=main(width);
			replacement.id=operator.id;
			replacement.operating=operator;
			replacement.stage=Stage.DRAFT;
			recovered.put(operator.id,replacement);
			SharedJunctions.refresh(recovered.values());
			for (long key:openings) assertSame(operator,live.audit.owners.get(key));
			replacement.operating=null;
			replacement.stage=Stage.OPEN;
			SharedJunctions.refresh(recovered.values());
			assertTrue(live.audit.owners.isEmpty());
			side.stage=Stage.RETIRED;
			SharedJunctions.refresh(roads);
			assertTrue(host.audit.owners.isEmpty() && host.audit.held.isEmpty());
		}
	}
}
