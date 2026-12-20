package zongheng.modid.server;

import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import zongheng.modid.Receipt;

import java.util.*;
import java.nio.file.Path;
import java.io.IOException;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.util.WorldSavePath;
import zongheng.modid.mixin.ServerSessionAccessor;

final class InventoryOps {
	private final PlayerInventory bag;
	private final ServerPlayerEntity player;
	private final Store store;

	InventoryOps(ServerPlayerEntity player,Store store) {
		this.player=player;
		this.bag=player.getInventory();
		this.store=store;
	}

	static boolean freeMaterials(ServerPlayerEntity player) {
		return player.hasPermissionLevel(2) && player.isCreative();
	}

	private void flush() {
		bag.markDirty();
		player.currentScreenHandler.sendContentUpdates();
		if (player.networkHandler!=null)
			((zongheng.modid.mixin.SavePlayerInvoker)player.server.getPlayerManager()).zongheng$saveParticipant(player);
	}

	// Save the intent before changing inventory. The receipt lives in the same
	// player NBT as the inventory. Reconnect can distinguish either crash window.
	private String begin(Project project,Map<String,Integer> items) {
		String id=UUID.randomUUID().toString();
		var transfer=new Store.Transfer(id,project==null?"":project.id,project==null?0:project.version,items);
		if (store.data.transfers.putIfAbsent(player.getUuid(),transfer)!=null)
			throw new IllegalStateException("上次背包操作尚未确认，请重新连接");
		store.save();
		return id;
	}

	static boolean confirmed(Path path,boolean host,String expected) {
		try {
			var tag=NbtIo.readCompressed(path,new NbtSizeTracker(128L*1024*1024,256));
			if (host) tag=tag.getCompound("Data").getCompound("Player");
			return !expected.isEmpty() && expected.equals(tag.getString("zongheng:transaction"));
		} catch (IOException | RuntimeException bad) {
			return false;
		}
	}

	private void commit(String id) {
		((Receipt)player).zongheng$setReceipt(id);
		try {
			flush();
			if (player.networkHandler!=null) {
				var server=player.server;
				boolean host=server.isHost(player.getGameProfile());
				var data=server.getSavePath(WorldSavePath.PLAYERDATA).resolve(player.getUuid()+".dat");
				// The integrated host is restored from level.dat first. Persist the
				// same metadata that vanilla saves, without flushing every chunk.
				if (host) {
					var props=server.getSaveProperties();
					props.getMainWorldProperties().setWorldBorder(server.getOverworld().getWorldBorder().write());
					props.setCustomBossEvents(server.getBossBarManager().toNbt());
					((ServerSessionAccessor)server).zongheng$session().backupLevelDataFile(
						server.getRegistryManager(),props,server.getPlayerManager().getUserData());
				}
				if (!confirmed(data,false,id) || host && !confirmed(server.getSavePath(WorldSavePath.LEVEL_DAT),true,id))
					throw new IllegalStateException("背包回执未写入存档");
			}
		} catch (RuntimeException failure) {
			// Never let a later request replay the in-memory receipt as a disk receipt.
			store.broken=true;
			zongheng.modid.Zongheng.LOGGER.error("背包保存待核对 {}",player.getUuid(),failure);
			throw new IllegalStateException("背包存盘未确认，已冻结工程。请检查存储，正常关服重启后核对");
		}
		recover();
	}

	void recover() {
		UUID user=player.getUuid();
		var transfer=store.data.transfers.get(user);
		if (transfer==null) return;
		if (transfer.receipt().equals(((Receipt)player).zongheng$getReceipt())) {
			var refunds=store.data.refunds.computeIfAbsent(user,k->new TreeMap<>());
			Project p=store.data.projects.get(transfer.project());
			transfer.items().forEach((item,n)->{
				if (transfer.project().isEmpty()) refunds.merge(item,-n,Integer::sum);
				else if (p!=null && p.version==transfer.version() && (p.canGive(user) || p.stage==zongheng.modid.Model.Stage.OPEN &&
						(p.owner.equals(user) || p.invites.contains(user)))) p.ledger.give(user,item,n);
				else refunds.merge(item,n,Integer::sum);
			});
			refunds.values().removeIf(n->n==0);
		}
		store.data.transfers.remove(user);
		store.save();
	}

	private int room(ItemStack stack) {
		int free=0;
		for (ItemStack s:bag.main) {
			if (s.isEmpty()) free+=stack.getMaxCount();
			else if (ItemStack.canCombine(s,stack)) free+=stack.getMaxCount()-s.getCount();
		}
		return free;
	}

	// insertStack may discard overflow in creative, so always reserve capacity first.
	int claim() {
		Map<String,Integer> refunds=store.data.refunds.get(player.getUuid());
		if (refunds==null) return 0;
		int total=0;
		for (var e:new TreeMap<>(refunds).entrySet()) {
			ItemStack stack=new ItemStack(Registries.ITEM.getOrEmpty(new Identifier(e.getKey())).orElseThrow());
			int count=Math.min(room(stack),e.getValue());
			if (count==0) continue;
			String receipt=begin(null,Map.of(e.getKey(),count));
			total+=count;
			while (count>0) {
				int n=Math.min(count,stack.getMaxCount());
				bag.insertStack(stack.copyWithCount(n));
				count-=n;
			}
			commit(receipt);
		}
		return total;
	}

	int give(Project p,String selection) {
		return give(p,selection,null);
	}

	int give(Project p,String selection,Map<String,Integer> repair) {
		if (player.getUuid().equals(p.owner) && freeMaterials(player))
			throw new IllegalArgumentException("创造模式 OP 自建和维修免耗材，无需交料");
		String[] parts=selection.strip().split("\\s+");
		int limit=parts.length==2?Integer.parseInt(parts[1]):Integer.MAX_VALUE;
		Map<String,Integer> given=new HashMap<>();
		Map<ItemStack,Integer> changes=new IdentityHashMap<>();
		int count=0;
		for (var stack:bag.main) {
			if (stack.isEmpty() || stack.hasNbt()) continue;
			String item=Site.id(stack.getItem());
			if (!parts[0].isEmpty() && !parts[0].equals(item)) continue;
			int due=(repair==null?p.ledger.missing(item,p.need.getOrDefault(item,0)):
				repair.getOrDefault(item,0)-p.ledger.available(item))-given.getOrDefault(item,0);
			int n=Math.min(Math.min(due,stack.getCount()),limit-count);
			if (n<=0) continue;
			changes.put(stack,n);
			count+=n;
			given.merge(item,n,Integer::sum);
		}
		if (count==0) throw new IllegalArgumentException("背包中没有所缺普通材料，带自定义数据的物品不会收取");
		String receipt=begin(p,given);
		changes.forEach(ItemStack::decrement);
		commit(receipt);
		return count;
	}

	void tag(String label) {
		var tag=Construction.tag(label,1);
		if (freeMaterials(player)) {
			if (room(tag)<1) throw new IllegalArgumentException("请先腾出一个背包格");
			bag.insertStack(tag);
			flush();
			return;
		}
		for (int i=0;i<bag.main.size();i++) {
			var stack=bag.main.get(i);
			if (!stack.isOf(Items.NAME_TAG) || stack.hasNbt()) continue;
			if (stack.getCount()==1) bag.setStack(i,tag);
			else {
				if (room(tag)<1) throw new IllegalArgumentException("请先腾出一个背包格");
				stack.decrement(1);
				bag.insertStack(tag);
			}
			flush();
			return;
		}
		throw new IllegalArgumentException("需要普通命名牌一张");
	}
}
