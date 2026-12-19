package zongheng.modid.client;

import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceMeshTest {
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
