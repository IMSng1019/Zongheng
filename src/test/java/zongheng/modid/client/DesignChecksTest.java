package zongheng.modid.client;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DesignChecksTest {
	private final RouteDraft edit=new RouteDraft();
	private final Clip clip=new Clip();
	private final DesignChecks checks=new DesignChecks(edit,new RouteLayers(edit,clip),clip);

	private BlockPos p(int x,int y) { return new BlockPos(x,64+y,0); }
	private void slope() {
		edit.insert(p(0,0),0);
		edit.insert(p(12,5),1);
		edit.choices.put("SLOPE","k=0.25斜坡");
	}

	private View view(List<Issue> issues,int need,boolean unknown) {
		var summary=new Summary("demo","","",edit.snapshot(),1,Stage.DRAFT,true,false,"","",0,0);
		var plan=new Plan(List.of(),issues,List.of(),List.of(),List.of());
		return new View(summary,plan,null,Map.of(),Map.of("minecraft:stone",need),Map.of(),Map.of(),Set.of(),Set.of(),
			unknown?Set.of(10L):Set.of(),Set.of(),0,0,List.of());
	}

	@Test void minimumRunIsLocalAndSuggestionsNeverMutateUntilApplied() {
		slope();
		var before=edit.snapshot();
		var issue=DesignChecks.inspect(before,null).get(0);
		assertEquals(20,issue.need());
		assertEquals(8,issue.shortage());
		var options=DesignChecks.repairs(before,issue,Set.of(),x->true);
		assertEquals(5,options.size());
		assertEquals(p(20,5),options.get(0).result().points.get(1).pos());
		assertEquals(p(12,3),options.get(1).result().points.get(1).pos());
		assertFalse(options.get(4).result().choices.containsKey("SLOPE"));
		assertEquals(before,edit.snapshot());
		for (var option:options) assertTrue(DesignChecks.inspect(option.result().snapshot(),null).isEmpty());
	}

	@Test void surveyCanRequireMoreRoomThanStraightLineMathAndInvalidatesOnEdit() {
		slope();
		var issue=new Issue(p(4,0),"高差 5 格须 20 格坡道，还差 12 格，请移动控制点",true);
		var response=view(List.of(issue),300,false);
		var seen=DesignChecks.inspect(edit.snapshot(),response).get(0);
		assertEquals(0,seen.leg());
		assertEquals(12,seen.shortage());
		assertEquals(12,DesignChecks.repairs(edit.snapshot(),seen,Set.of(),x->true).get(0).result().points.get(1).pos().getX()-12);
		edit.move(1,p(21,5),x->true);
		assertTrue(DesignChecks.inspect(edit.snapshot(),response).isEmpty());
	}

	@Test void repairsRespectWorldLimitsStationAndJunctionLocks() {
		slope();
		var before=edit.snapshot();
		var issue=DesignChecks.inspect(before,null).get(0);
		var options=DesignChecks.repairs(before,issue,Set.of(p(12,5)),x->x.getX()>=0 && x.getY()==64);
		assertEquals(1,options.size());
		assertTrue(options.get(0).label().contains("自动"));
		edit.points.set(1,new Point(p(12,5),true,true,""));
		for (var option:DesignChecks.repairs(edit.snapshot(),issue,Set.of(),x->true))
			assertEquals(p(12,5),option.result().points.get(1).pos());
	}

	@Test void turnStationCanMoveToNeighborButTerrainNeedsManualReview() {
		edit.insert(p(0,0),0);
		edit.insert(p(32,0),1);
		edit.insert(p(32,0).south(48),2);
		edit.points.set(1,new Point(p(32,0),true,true,""));
		var issue=DesignChecks.inspect(edit.snapshot(),null).get(0);
		var options=DesignChecks.repairs(edit.snapshot(),issue,Set.of(),x->true);
		assertEquals(2,options.size());
		assertFalse(options.get(0).result().points.get(1).station());
		assertTrue(options.get(1).result().points.get(2).station());
		var response=view(List.of(new Issue(p(0,0),"请人工清理",true)),50,false);
		var manual=DesignChecks.inspect(edit.snapshot(),response).get(0);
		assertTrue(DesignChecks.repairs(edit.snapshot(),manual,Set.of(),x->true).isEmpty());
	}

	@Test void budgetOnlyExtrapolatesFromCompleteSurveyAndSeparatesActualDelta() {
		edit.insert(p(0,0),0);
		edit.insert(p(10,0),1);
		checks.refresh(view(List.of(),100,false));
		assertTrue(checks.status().contains("100 件"));
		edit.move(1,p(12,0),x->true);
		checks.refresh(null);
		assertTrue(checks.status().contains("按长度估 +20 件"));
		checks.refresh(view(List.of(),115,false));
		assertTrue(checks.status().contains("+15"));
		var unknown=view(List.of(),125,true);
		checks.observe(unknown);
		checks.refresh(unknown);
		assertTrue(checks.status().contains("暂计"));
		edit.move(1,p(15,0),x->true);
		checks.refresh(null);
		assertTrue(checks.status().contains("待重算"));
		checks.clear();
		assertEquals("",checks.status());
	}
}
