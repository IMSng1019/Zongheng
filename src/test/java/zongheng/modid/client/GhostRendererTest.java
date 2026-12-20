package zongheng.modid.client;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.template.Template;
import zongheng.modid.template.Templates;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GhostRendererTest {
	private static List<Template> templates;

	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
		templates=Templates.defaults();
	}

	private static Point point(int x,int z,String name) {
		return new Point(new BlockPos(x,64,z),false,true,name);
	}

	private static View route(boolean junction,int width) {
		var start=point(-80,0,"");
		var center=point(0,0,junction?"南湖":"");
		var end=junction?point(40,0,""):point(0,40,"");
		var draft=new Draft("测试线","default",width,List.of(start,center,end),Map.of(),Map.of());
		var plan=RoutePlanner.plan(draft,templates,(x,z)->63,200000);
		var info=new Summary("test","","minecraft:overworld",draft,1,Stage.DRAFT,true,false,"","",0,plan.cells().size());
		return new View(info,plan,null,Map.of(),Map.of(),Map.of(),Map.of(),Set.of(),Set.of(),Set.of(),Set.of(),0,0,List.of());
	}

	@Test void entireBendFitsInsideEightChunkViewDistance() {
		for (int width:new int[]{0,5,7}) checkRoute(false,width);
	}

	@Test void entireJunctionFitsInsideEightChunkViewDistance() {
		for (int width:new int[]{0,5,7}) checkRoute(true,width);
	}

	private static void checkRoute(boolean junction,int width) {
		var view=route(junction,width);
		var plan=view.plan();
		assertFalse(plan.issues().stream().anyMatch(Issue::blocking),plan.issues()::toString);
		var eye=new Vec3d(-78,68,1);
		var scene=new Blueprint(view);
		var visible=scene.nearby(eye,8).stream().flatMap(s->s.cells.stream()).collect(java.util.stream.Collectors.toSet());
		var center=plan.cells().stream().filter(c->!c.state().isAir() && c.pos().isWithinDistance(new BlockPos(0,64,0),15)).toList();
		assertFalse(center.isEmpty());
		assertEquals(center.size(),center.stream().filter(visible::contains).count());
		assertTrue(scene.nearby(eye,2).stream().flatMap(s->s.cells.stream()).noneMatch(center::contains));
	}

	@Test void differentBlocksAndWrongFacingShareTheYellowWarning() {
		var state=Blocks.OBSERVER.getDefaultState().with(Properties.FACING,Direction.NORTH);
		var cell=new Cell(BlockPos.ORIGIN,state,"设备",false,false);
		assertEquals(GhostRenderer.CONFLICT,GhostRenderer.color(cell,Blocks.STONE.getDefaultState()));
		assertEquals(GhostRenderer.CONFLICT,GhostRenderer.color(cell,state.with(Properties.FACING,Direction.SOUTH)));
		assertEquals(GhostRenderer.CONFLICT,GhostRenderer.color(cell,state.with(Properties.POWERED,true)));
		assertEquals(Blueprint.KEEP,GhostRenderer.color(cell,state));
		assertEquals(ToolScreen.TEAL,GhostRenderer.color(cell,Blocks.AIR.getDefaultState()));
	}

	@Test void clearanceAndUnderwaterPiersKeepTheirSpecialRules() {
		var clear=new Cell(BlockPos.ORIGIN,Blocks.AIR.getDefaultState(),"净空",false,false);
		assertEquals(Blueprint.EMPTY,GhostRenderer.color(clear,Blocks.CAVE_AIR.getDefaultState()));
		assertEquals(GhostRenderer.CONFLICT,GhostRenderer.color(clear,Blocks.STONE.getDefaultState()));
		var pier=new Cell(BlockPos.ORIGIN,Blocks.STONE.getDefaultState(),"桥墩",true,true);
		assertEquals(Blueprint.AUTO,GhostRenderer.color(pier,Blocks.WATER.getDefaultState()));
		assertEquals(GhostRenderer.CONFLICT,GhostRenderer.color(pier,Blocks.DIRT.getDefaultState()));
	}

	@Test void adjacentYellowOverlaysHideTheirContactFaceAcrossChunks() {
		var at=new BlockPos(-1,64,15);
		var buffer=new BufferBuilder(1024);
		buffer.begin(VertexFormat.DrawMode.QUADS,VertexFormats.POSITION_COLOR);
		GhostRenderer.highlight(new MatrixStack(),buffer,new Vec3d(3,68,18),LongSet.of(at.asLong(),at.east().asLong()));
		var data=buffer.end();
		try {
			// From above and southeast, only two tops, two south faces and one east face are visible.
			assertEquals(5*4,data.getParameters().vertexCount());
		} finally {
			data.release();
			buffer.close();
		}
	}
}
