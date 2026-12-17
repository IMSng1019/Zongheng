package zongheng.modid.server;

import java.util.*;

final class Ledger {
	static final class Deposit {
		UUID player;
		String item;
		int count, spent, refunded;
		Deposit(UUID player,String item,int count) {
			this.player=player;
			this.item=item;
			this.count=count;
		}
	}

	private final List<Deposit> deposits = new ArrayList<>();
	private final Map<String,Integer> stock = new HashMap<>();
	private final Map<String,Integer> used = new HashMap<>();

	void give(UUID player, String item, int n) {
		if (n<=0) throw new IllegalArgumentException("交料数必须为正");
		deposits.add(new Deposit(player,item,n));
		stock.merge(item,n,Math::addExact);
	}

	Map<String,Integer> totals(UUID player) {
		Map<String,Integer> result = new TreeMap<>();
		for (var d:deposits) if (player==null || d.player.equals(player)) result.merge(d.item,d.count,Integer::sum);
		return result;
	}

	Map<String,Integer> stock() {
		var result=new TreeMap<>(stock);
		result.values().removeIf(n->n<=0);
		return result;
	}

	int available(String item) { return stock.getOrDefault(item,0); }

	Map<String,Integer> net(UUID player) {
		Map<String,Integer> result=new TreeMap<>();
		for (var d:deposits) if ((player==null || d.player.equals(player)) && d.count>d.refunded)
			result.merge(d.item,d.count-d.refunded,Integer::sum);
		return result;
	}

	Map<UUID,int[]> contributions() {
		var result=new HashMap<UUID,int[]>();
		for (var d:deposits) {
			var pair=result.computeIfAbsent(d.player,k->new int[2]);
			pair[0]+=d.count-d.refunded;
			pair[1]+=d.spent;
		}
		return result;
	}

	int missing(String item,int total) {
		return Math.max(0,total-stock.getOrDefault(item,0)-used.getOrDefault(item,0));
	}

	Map<String,Integer> consumed() {
		return new TreeMap<>(used);
	}

	void require(Map<String,Integer> cost) {
		cost.forEach((item,n)->{
			if (stock.getOrDefault(item,0)<n) throw new IllegalStateException("缺少 "+item+" ×"+(n-stock.getOrDefault(item,0)));
		});
	}

	void spend(Map<String,Integer> cost) {
		require(cost);
		cost.forEach((item,n)->{
			int left=n;
			for (var d:deposits) {
				if (!d.item.equals(item)) continue;
				int take=Math.min(left,d.count-d.spent-d.refunded);
				d.spent+=take;
				left-=take;
				if (left==0) break;
			}
			stock.merge(item,-n,Integer::sum);
			used.merge(item,n,Integer::sum);
		});
	}

	void settle(Map<UUID,Map<String,Integer>> refunds) { withdraw(null,refunds); }

	void withdraw(UUID member,Map<UUID,Map<String,Integer>> refunds) {
		for (var d:deposits) {
			if (member!=null && !member.equals(d.player)) continue;
			int left=d.count-d.spent-d.refunded;
			if (left>0) {
				refunds.computeIfAbsent(d.player,k->new TreeMap<>()).merge(d.item,left,Integer::sum);
				d.refunded+=left;
				stock.merge(d.item,-left,Integer::sum);
			}
		}
	}
}
