package zongheng.modid.client;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceMeshTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	@Test void aLoadedLowerNeighborExposesTheWallButNeverTheBuriedBlock() {
		var wall=SurfaceView.Column.scan(67,-64,y->Blocks.BRICKS.getDefaultState());
		var ground=SurfaceView.Column.scan(63,-64,y->Blocks.GRASS_BLOCK.getDefaultState());
		var unknown=SurfaceView.Column.UNKNOWN;
		assertEquals(67,wall.lowest(unknown,unknown,unknown,unknown));
		assertEquals(64,wall.lowest(unknown,ground,unknown,unknown));
		assertEquals(63,ground.lowest(wall,wall,wall,wall));
	}

	@Test void foliageAndGrassRevealTheSurfaceButWaterAndRoofsStopTheScan() {
		var tree=SurfaceView.Column.scan(67,-64,y->switch(y) {
			case 67,66 -> Blocks.OAK_LEAVES.getDefaultState();
			case 65 -> Blocks.AIR.getDefaultState();
			case 64 -> Blocks.SHORT_GRASS.getDefaultState();
			case 63 -> Blocks.GRASS_BLOCK.getDefaultState();
			default -> throw new AssertionError("underground read at "+y);
		});
		assertEquals(63,tree.cover());
		for (var barrier:new net.minecraft.block.Block[]{Blocks.STONE,Blocks.WATER,Blocks.STONE_SLAB,Blocks.GLASS}) {
			var roof=SurfaceView.Column.scan(62,-64,y->{
				assertEquals(62,y);
				return barrier.getDefaultState();
			});
			assertEquals(62,roof.cover());
		}
	}

	@Test void onlyNormalDetailViewsUseTexturedTerrain() {
		var cam=new MapCamera();
		cam.layout(285,198);
		var clip=new Clip();
		cam.zoom=4.9;
		assertFalse(SurfaceMesh.detailed(cam,clip));
		cam.zoom=5;
		assertTrue(SurfaceMesh.detailed(cam,clip));
		cam.orbit=true;
		cam.zoom=2.5;
		assertTrue(SurfaceMesh.detailed(cam,clip));
		assertEquals(1,cam.surfaceStride());
		cam.projection(true);
		assertTrue(SurfaceMesh.detailed(cam,clip));
		cam.zoom=2.5/3;
		assertTrue(SurfaceMesh.detailed(cam,clip));
		// At subpixel scales, keep navigation and the grid usable at overview precision.
		assertFalse(cam.blockScale());
		assertTrue(cam.gridStep()>1);
		cam.zoom=Math.nextDown(2.5/3);
		assertFalse(SurfaceMesh.detailed(cam,clip));
		cam.zoom=2.5;
		clip.cutAt(60);
		assertFalse(SurfaceMesh.detailed(cam,clip));
	}

	@Test void adjacentEqualTilesMergeWithoutCrossingGapsHeightsOrColors() {
		var buffer=new BufferBuilder(256);
		buffer.begin(VertexFormat.DrawMode.QUADS,VertexFormats.POSITION_COLOR);
		var row=new SurfaceMesh.Row(buffer,1);
		row.add(-3,67,1,ToolScreen.GOLD);
		row.add(-2,67,1,ToolScreen.GOLD);
		row.add(0,67,1,ToolScreen.GOLD);
		row.add(1,66,1,ToolScreen.GOLD);
		row.add(2,66,1,ToolScreen.TEAL);
		row.add(3,66,2,ToolScreen.TEAL);
		row.finish();
		row.finish();
		var data=buffer.end();
		try {
			assertEquals(5*4,data.getParameters().vertexCount());
			assertEquals(-1,data.getVertexBuffer().getFloat(0),.001);
		} finally {
			data.release();
			buffer.close();
		}
	}

	@Test void reuseRequiresTheSameSamplingGridAndCoverageOfTheNewView() {
		var cam=new MapCamera();
		cam.layout(285,198);
		cam.x=-.25;
		cam.zoom=5;
		var clip=new Clip();
		var area=SurfaceMesh.Area.around(cam,clip);
		assertTrue(area.covers(cam,clip));
		cam.pan(10,0);
		assertTrue(area.covers(cam,clip));
		cam.pan(600,0);
		assertFalse(area.covers(cam,clip));
		cam.pan(-610,0);
		clip.cutAt(62);
		assertFalse(area.covers(cam,clip));
		clip.reset();
		cam.zoom=.1;
		assertFalse(area.covers(cam,clip));
		assertTrue(SurfaceMesh.Area.around(cam,clip).covers(cam,clip));
	}
}
