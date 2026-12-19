package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RetrofitPanelTest {
	private Point p(int n) { return new Point(new BlockPos(n,64,0),false,true,""); }

	@Test void retrofitKeepsSeamsAndExternalPresetsWhileInsertingInside() {
		var d=new RouteDraft();
		d.points.addAll(List.of(p(0),p(20),p(40),p(60),p(80)));
		d.choices.put("@segment.3","later");
		var layers=new RouteLayers(d,new Clip());
		var camera=new MapCamera();
		camera.layout(0,500,400);
		layers.enterRetrofit(camera,1,3);
		var before=d.snapshot();
		d.points.set(1,p(21));
		assertThrows(IllegalArgumentException.class,()->layers.validate(before,d.snapshot()));
		d.points.set(1,p(20));
		d.points.set(3,p(58));
		assertThrows(IllegalArgumentException.class,()->layers.validate(before,d.snapshot()));
		d.points.set(3,p(60));
		d.insert(p(30).pos(),2);
		layers.validate(before,d.snapshot());
		layers.changed();
		assertTrue(layers.isolated());
		d.choices.remove("@segment.4");
		assertThrows(IllegalArgumentException.class,()->layers.validate(before,d.snapshot()));
		layers.leaveLocal();
		assertDoesNotThrow(()->layers.validate(before,d.snapshot()));
	}

	@Test void comparisonIgnoresGapBetweenMainAndBranchAndPreservesLocalView() {
		var draft=new Draft("主稿","default",5,List.of(p(0),p(40),new Point(p(0).pos(),false,true,"",true),
			new Point(new BlockPos(0,64,6),false,true,"")),Map.of(),Map.of());
		assertEquals(46,DesignPanel.length(draft));
		var summary=new Summary("id","甲","world",draft,2,Stage.DRAFT,false,false,"","",0,1);
		var plan=new Plan(List.of(),List.of(),List.of(),List.of(),List.of());
		var view=new View(summary,plan,null,Map.of(),Map.of(),Map.of(),Map.of(),Set.of(),Set.of(),Set.of(),Set.of(),0,0,List.of());
		assertFalse(DesignPanel.editable(summary,view));
		var board=new Design(Map.of(),"乙","token",true,500,List.of());
		var team=new Team(List.of(),List.of(),Map.of(),List.of(),false,null,Map.of(),"",board,null);
		var merged=ViewUpdates.withTeam(view,team);
		assertSame(plan,merged.plan());
		assertSame(summary,merged.info());
		assertTrue(DesignPanel.editable(summary,merged));
	}
}
