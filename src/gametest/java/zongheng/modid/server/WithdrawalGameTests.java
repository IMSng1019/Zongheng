package zongheng.modid.server;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;

import java.util.*;

public final class WithdrawalGameTests implements FabricGameTest {
	@GameTest(templateName=EMPTY_STRUCTURE,tickLimit=100)
	public void archivedLastProjectKeepsItsPendingWithdrawal(TestContext test) throws ReflectiveOperationException {
		var world=test.getWorld();
		var server=world.getServer();
		var at=test.getAbsolutePos(new BlockPos(2,1,2)).withY(288);
		var owner=SurvivalGameTests.player(world,"Withdraw",false,at);
		boolean linked=FabricLoader.getInstance().isModLoaded("advanced_teleport");
		var store=ProjectGameTests.storage();
		var p=new Project();
		p.owner=owner.getUuid();
		p.ownerName="Withdraw";
		p.dimension=world.getRegistryKey().getValue().toString();
		p.version=1;
		p.stage=Stage.OPEN;
		p.draft=new Draft("旧站","default",5,List.of(new Point(at,true,true,""),new Point(at.south(4),false,true,"")),Map.of(),Map.of());
		var cells=new ArrayList<Cell>();
		var centers=new ArrayList<BlockPos>();
		for (int z=0;z<=4;z++) {
			centers.add(at.south(z));
			for (int x=-2;x<=2;x++) {
				var block=at.add(x,0,z);
				world.setBlockState(block,Blocks.BLUE_ICE.getDefaultState(),2);
				cells.add(new Cell(block,Blocks.BLUE_ICE.getDefaultState(),"冰道",false,false));
			}
		}
		p.plan=new Plan(cells,List.of(),List.of(),centers,List.of());
		p.cursor=cells.size();
		store.data.projects.put(p.id,p);
		store.write(p.file(),p.plan);
		Atp.tick(server,store,100);
		String prefix="zongheng:"+p.id+"/";
		if (linked) {
			test.assertTrue(p.registered.size()==2 && registered(server,prefix).equals(p.registered.keySet()),"真实路站登记失败 "+p.atp);
		} else {
			// Standalone represents a server reopening a previously linked world.
			p.registered.put(prefix+"road/0","prior-road");
			p.registered.put(prefix+"station/0","prior-station");
		}
		// The station registration landed on ATP just before the acknowledgement.
		String station=p.registered.keySet().stream().filter(id->id.startsWith(prefix+"station/")).findFirst().orElseThrow();
		p.pendingRegistration.put(station,p.registered.remove(station));
		var roadReceipt=Map.copyOf(p.registered);
		var stopReceipt=Map.copyOf(p.pendingRegistration);
		try (var service=new Works(server,new Config(),store,id->owner)) {
			service.receive(owner,new Request(Action.RETIRE,p.id,1,null,"",Map.of(),List.of()));
			test.assertTrue(p.stage==Stage.RETIRED,"停用失败");
		}

		// Model the draft recorded during an outage without unloading a running
		// Fabric mod. Do not run the adapter between RETIRE and the final CANCEL.
		var offline=new Store(store.dir);
		var draft=offline.data.projects.get(p.id);
		draft.version=2;
		draft.stage=Stage.DRAFT;
		draft.submitted=false;
		draft.draft=ProjectGameTests.straight(at,"default",5);
		offline.write(draft.file(),draft.plan);
		offline.save();
		try (var service=new Works(server,new Config(),offline,id->owner)) {
			service.receive(owner,new Request(Action.CANCEL,p.id,2,null,"",Map.of(),List.of()));
		}

		var restored=new Store(store.dir);
		var retry=restored.data.withdrawals.get(p.id);
		test.assertTrue(restored.data.projects.isEmpty() && restored.find(p.id,2)!=null,"未转入只读归档");
		test.assertTrue(retry!=null && roadReceipt.equals(retry.registered) && stopReceipt.equals(retry.pendingRegistration),"待撤回记录丢失");
		try (var service=new Works(server,new Config(),restored,id->owner)) {
			service.tick(); // Must dispatch even if the last active project was removed.
			service.tick();
		}
		var saved=new Store(store.dir);
		if (linked) {
			test.assertTrue(registered(server,prefix).isEmpty(),"重启后路站仍在 ATP");
			test.assertTrue(saved.data.withdrawals.isEmpty(),"成功后仍在安排撤回");
		} else {
			var pending=saved.data.withdrawals.get(p.id);
			test.assertTrue(pending!=null && roadReceipt.equals(pending.registered) && stopReceipt.equals(pending.pendingRegistration),
					"无 ATP 时误丢撤回凭据");
		}
		test.assertTrue(saved.find(p.id,2)!=null && saved.data.projects.isEmpty(),"重试不应恢复已取消的工程");
		test.complete();
	}

	// Read the public snapshot only in linked runs. The standalone compilation
	// and class loader must have no hard references to ATP.
	private static Set<String> registered(MinecraftServer server,String prefix) throws ReflectiveOperationException {
		var api=Class.forName("advanced_teleport.api.AdvancedTeleportApi");
		Object snapshot=api.getMethod("snapshot",MinecraftServer.class).invoke(null,server);
		var ids=new HashSet<String>();
		for (String type:List.of("roads","stations")) {
			for (Object record:(List<?>)snapshot.getClass().getMethod(type).invoke(snapshot)) {
				String id=(String)record.getClass().getMethod("id").invoke(record);
				if (id.startsWith(prefix)) ids.add(id);
			}
		}
		return ids;
	}
}
