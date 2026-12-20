package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.*;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Exercise the installed approval host, including delivery of its asynchronous decision. */
public final class ApprovalGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=400,batchId="approval")
	public void areaHintsReviews(TestContext test) throws Exception {
		if (!FabricLoader.getInstance().isModLoaded("areas-hint")) { test.complete(); return; }
		try { Class.forName("areahint.api.v1.ExternalApproval"); }
		catch (ClassNotFoundException legacy) { test.complete(); return; }
		new Scenario(test).begin();
	}

	// The fake players have no network handler. Inspect the real panel records and dispatch just after its OP check.
	private static final class Scenario {
		final TestContext test;
		final Store store=new Store(Path.of("approval",UUID.randomUUID().toString()));
		final Works works;
		final Config config=new Config();
		final ServerPlayerEntity owner,op;
		final Draft draft;
		final Store.Library preset=new Store.Library();
		final List<Boolean> replies=new ArrayList<>();
		int step;
		String first,second;

		Scenario(TestContext test) {
			this.test=test;
			var world=test.getWorld();
			var at=test.getAbsolutePos(new BlockPos(2,1,1)).withY(253);
			owner=SurvivalGameTests.player(world,"Applicant",false,at);
			op=SurvivalGameTests.player(world,"Reviewer",true,at);
			for (int z=-2;z<12;z++) for (int x=-5;x<=5;x++)
				world.setBlockState(at.add(x,-2,z),Blocks.STONE.getDefaultState());
			draft=new Draft("联动工程","default",5,List.of(new Point(at,false,true,""),
				new Point(at.south(8),false,true,"")),Map.of(),Map.of());
			preset.owner=owner.getUuid();
			preset.author=owner.getGameProfile().getName();
			preset.title="港区预设";
			preset.version=1;
			preset.pending=true;
			store.data.presets.put(preset.id,preset);
			works=new Works(world.getServer(),config,store,id->id.equals(op.getUuid())?op:owner);
		}

		Map<String,String> requests() throws ReflectiveOperationException {
			var manager=Class.forName("areahint.approval.ApprovalManager");
			var rows=(List<?>)manager.getMethod("visibleRequests",ServerPlayerEntity.class).invoke(null,owner);
			var result=new HashMap<String,String>();
			for (var row:rows) {
				var type=row.getClass();
				String id=(String)type.getField("id").get(row);
				result.put(id,(String)type.getField("status").get(row));
			}
			return result;
		}

		String pending() throws ReflectiveOperationException {
			var rows=requests().entrySet().stream().filter(e->e.getValue().equals("pending")).toList();
			test.assertTrue(rows.size()==1,"应有且只有一条联动待审记录 "+rows);
			return rows.get(0).getKey();
		}

		void decide(String id,ServerPlayerEntity actor,String result) throws ReflectiveOperationException {
			var runtime=Class.forName("areahint.api.internal.ApiRuntime");
			var status=Class.forName("areahint.api.v1.ApprovalStatus");
			runtime.getMethod("decideExternal",String.class,UUID.class,String.class,status,String.class,Consumer.class)
				.invoke(runtime.getField("SERVER").get(null),id,actor.getUuid(),actor.getGameProfile().getName(),
					status.getField(result).get(null),"复核意见",(Consumer<Boolean>)replies::add);
		}

		void begin() throws Exception {
			first=pending();
			decide(first,op,"APPROVED");
			test.assertTrue(preset.published && replies.equals(List.of(true)),"重启恢复的预设未发布");
			works.receive(owner,new Request(Action.SUBMIT,"",0,draft,"",null,null));
			test.runAtEveryTick(()->{
				try { run(); }
				catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
			});
		}

		void run() throws ReflectiveOperationException {
			works.tick();
			var p=store.data.projects.values().stream().findFirst().orElse(null);
			if (p==null || p.busy) return;
			switch (step++) {
				case 0 -> {
					first=pending();
					decide(first,owner,"APPROVED");
					test.assertTrue(p.stage==Stage.REVIEW && replies.equals(List.of(true,false)),"非 OP 越权批准");
				}
				case 1 -> {
					decide(first,op,"RETURNED");
					test.assertTrue(p.stage==Stage.RETURNED && p.note.equals("复核意见"),"退回状态或意见丢失");
					works.receive(owner,new Request(Action.SUBMIT,p.id,p.version,draft,"",null,null));
				}
				case 2 -> {
					second=pending();
					decide(first,op,"REJECTED");
					test.assertTrue(!second.equals(first) && p.stage==Stage.REVIEW && !replies.get(replies.size()-1),"旧审批影响重提版本");
					var at=p.plan.cells().get(0).pos();
					config.protectedAreas=List.of(new Config.Box(p.dimension,at.getX(),at.getY(),at.getZ(),at.getX(),at.getY(),at.getZ()));
					decide(second,op,"APPROVED");
					test.assertTrue(p.busy && "pending".equals(requests().get(second)),"异步勘察前提前批准");
				}
				case 3 -> {
					test.assertTrue(p.stage==Stage.REVIEW && second.equals(pending()) && !replies.get(replies.size()-1),"域名审批绕过保护区");
					config.protectedAreas=List.of();
					decide(second,op,"APPROVED");
				}
				case 4 -> {
					test.assertTrue(p.stage==Stage.READY && "approved".equals(requests().get(second)) &&
						"returned".equals(requests().get(first)) && p.note.equals("复核意见"),"联动审批结果不一致");
					works.receive(owner,new Request(Action.SUBMIT,p.id,p.version,draft,"",null,null));
				}
				case 5 -> {
					var id=pending();
					works.receive(op,new Request(Action.REJECT,p.id,p.version,null,"本地拒绝",null,null));
					test.assertTrue("rejected".equals(requests().get(id)) && store.data.projects.isEmpty(),"本地拒绝未同步");
					works.close();
					test.complete();
				}
			}
		}
	}
}
