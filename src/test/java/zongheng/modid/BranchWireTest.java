package zongheng.modid;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import zongheng.modid.Model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BranchWireTest {
	@BeforeAll static void bootstrap() {
		SharedConstants.createGameVersion();
		Bootstrap.initialize();
	}

	@Test void legacyPointsDefaultToMainLineAndNewBranchOffsetsSurviveRoundTrip() {
		var joint=new BlockPos(-20,67,70);
		var west=joint.west(40);
		var east=joint.east(50);
		String oldJson="""
			{"title":"干线","preset":"default","width":0,"points":[
				{"pos":%d,"station":true,"xFirst":true,"junction":""},
				{"pos":%d,"station":false,"xFirst":false,"junction":"南湖"},
				{"pos":%d,"station":false,"xFirst":true,"junction":""}
			],"choices":{"@segment.1":"bridge"},"names":{"%d":"南湖"}}
			""".formatted(west.asLong(),joint.asLong(),east.asLong(),joint.asLong());
		var old=Wire.JSON.fromJson(oldJson,Draft.class);
		assertEquals(List.of(new Point(west,true,true,""),new Point(joint,false,false,"南湖"),
			new Point(east,false,true,"")),old.points());
		assertFalse(old.branched());
		assertTrue(old.centerBreaks().isEmpty());
		assertEquals("bridge",old.segment(1));
		assertEquals(Map.of(joint.asLong(),"南湖"),old.names());

		var points=new ArrayList<>(old.points());
		points.add(new Point(joint,false,true,"",true));
		points.add(new Point(joint.north(38),false,true,""));
		points.add(new Point(joint,false,true,"",true));
		points.add(new Point(joint.south(55),true,true,""));
		var draft=new Draft(old.title(),old.preset(),old.width(),points,old.choices(),old.names());
		var info=new Summary("line","玩家","minecraft:overworld",draft,1,Stage.OPEN,true,false,"","",0,0);
		var line=new Line(info,points.stream().map(Point::pos).toList(),Map.of(),List.of(joint),
			List.of(),0,List.of(),"",Set.of(3,5));
		var copy=Wire.JSON.fromJson(Wire.JSON.toJson(line),Line.class);
		assertEquals(line,copy);
		assertEquals(Set.of(3,5),copy.pathBreaks());
		var loaded=copy.info().draft();
		loaded.validateBranches();
		assertTrue(loaded.branched());
		assertEquals(Set.of(91,130),loaded.centerBreaks());
	}
}
