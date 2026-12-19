package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class EditorNavigationTest {
	@Test void rulerShowsRunSignedHeightAndGradientAndKeepsCompletedMeasurements() {
		var start=new BlockPos(-10,70,-10);
		var end=start.add(3,-2,4);
		var span=new Rulers.Span(start,end);
		assertEquals(5,span.run());
		assertEquals(-2,span.rise());
		assertEquals("1∶2.50",span.slope());
		assertEquals("垂直",new Rulers.Span(start,start.down()).slope());
		assertEquals("水平",new Rulers.Span(start,start.west()).slope());
		var rulers=new Rulers();
		rulers.active=true;
		rulers.click(start);
		rulers.click(start);
		assertEquals(0,rulers.size());
		rulers.click(end);
		rulers.click(start);
		rulers.back();
		rulers.cancel();
		assertEquals(1,rulers.size());
		assertFalse(rulers.active);
		rulers.back();
		assertEquals(0,rulers.size());
	}

	@Test void bookmarksRestorePivotProjectionClipAndDoNotShareSlots(@TempDir Path folder) {
		var file=folder.resolve("views.dat");
		var marks=new ViewBookmarks(file,s->fail(s));
		var cam=new MapCamera();
		var clip=new Clip();
		cam.layout(420,230);
		cam.focus(new BlockPos(90,-38,100));
		cam.align(2,-1);
		cam.projection(true);
		cam.pin(new BlockPos(94,-32,102));
		clip.cutAt(-15);
		clip.min[0]=80;
		clip.max[1]=60;
		marks.save(0,"隧道北口",cam,clip);
		var original=marks.get(0);
		cam.unpin();
		cam.pan(26,55);
		clip.reset();
		marks.save(8,"支线",cam,clip);
		marks.rename(8,"支线出口");
		var reopened=new ViewBookmarks(file,s->fail(s));
		assertEquals(original,reopened.get(0));
		assertTrue(original.camera().perspective());
		assertEquals(-15,original.clip().roof());
		assertEquals("支线出口",reopened.get(8).name());
		assertNull(reopened.get(8).camera().pivot());
		reopened.remove(0);
		assertNull(new ViewBookmarks(file,s->fail(s)).get(0));
		assertEquals("支线出口",reopened.get(8).name());
	}

	@Test void alignedAxisReversesFromTheSameScreenPositionInEitherPane() {
		var compass=new ViewCompass();
		var cam=new MapCamera();
		for (int left:new int[]{0,320}) for (int axis=0;axis<3;axis++) for (int sign:new int[]{1,-1}) {
			cam.layout(left,320,200);
			cam.align(axis,sign);
			cam.finishTransition();
			compass.layout(cam,30);
			var tip=compass.hit(left+320-29,57);
			assertNotNull(tip);
			assertEquals(axis,tip.axis());
			assertEquals(-sign,ViewCompass.direction(tip));
		}
	}
}
