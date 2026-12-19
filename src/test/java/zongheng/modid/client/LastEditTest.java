package zongheng.modid.client;

import org.junit.jupiter.api.Test;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LastEditTest {
	@Test void adjustRotationOrArrayUsesOriginalSelection() {
		var d=new RouteDraft();
		d.points.add(new Point(BlockPos.ORIGIN,false,true,""));
		d.points.add(new Point(BlockPos.ORIGIN.east(20),false,true,""));
		d.select(0,true);
		var last=LastEdit.pattern(d,RoutePattern.Turn.RIGHT,null,Set.of());
		var right=last.apply(new BlockPos(1,0,0),p->true,i->true);
		var left=last.apply(new BlockPos(-1,0,0),p->true,i->true);
		assertEquals(BlockPos.ORIGIN.south(20),right.points.get(1).pos());
		assertEquals(BlockPos.ORIGIN.north(20),left.points.get(1).pos());
		var array=LastEdit.pattern(d,null,null,Set.of());
		assertEquals(2,array.apply(new BlockPos(10,2,0),p->true,i->true).points.stream().filter(Point::branchStart).count());
		assertEquals(2,d.points.size());
	}
	@Test void adjustmentReplacesTheOffsetAndUndoReturnsToOriginal() {
		var d=new RouteDraft();
		d.points.add(new Point(BlockPos.ORIGIN,false,true,""));
		d.points.add(new Point(BlockPos.ORIGIN.east(10),false,true,""));
		d.select(0,true);
		var before=d.snapshot();
		d.remember(before);
		var last=LastEdit.capture(d,false,Set.of());
		var next=last.apply(new BlockPos(0,0,12),p->true,i->true);
		d.applyPreview(next);
		d.changed(before);
		d.applyPreview(last.apply(new BlockPos(0,0,16),p->true,i->true));
		assertEquals(16,d.points.get(1).pos().getZ());
		d.restore(false);
		assertEquals(before,d.snapshot());
		d.restore(true);
		assertEquals(16,d.points.get(1).pos().getZ());
		assertThrows(IllegalArgumentException.class,()->last.apply(new BlockPos(0,0,1),p->true,i->i==0));
	}
}
