package zongheng.modid.server;

import net.minecraft.server.network.ServerPlayerEntity;
import zongheng.modid.Model.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static zongheng.modid.server.LibraryService.ensure;
import static zongheng.modid.Model.Stage.*;

/** Only the project owner can delegate. Roles and section assignments are version-local. */
final class Crew {
	private final Map<UUID,String> names=new LinkedHashMap<>();
	private final Set<UUID> supervisors=new HashSet<>();
	final Map<Integer,UUID> contracts=new TreeMap<>();
	private final Set<Integer> completed=new HashSet<>();
	private final List<String> events=new ArrayList<>();
	final Map<Long,String> cities=new LinkedHashMap<>();

	boolean ready() { return completed.containsAll(contracts.keySet()); }

	boolean supervisor(Project p,UUID user) {
		return p.owner.equals(user) || p.invites.contains(user) && supervisors.contains(user);
	}

	void remember(ServerPlayerEntity player) {
		names.put(player.getUuid(),player.getGameProfile().getName());
	}

	void log(String message) {
		events.add(LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))+" "+message);
		while(events.size()>80) events.remove(0);
	}

	void inherit(Project p,Project old) {
		for (Point point:p.draft.points()) if (point.station()) {
			long key=point.pos().asLong();
			String city=old.crew.cities.get(key);
			if (city==null && old.operating!=null) city=old.operating.crew.cities.get(key);
			if (city!=null) cities.put(key,city);
		}
	}

	private String name(Project p,UUID user) {
		return user.equals(p.owner)?Objects.toString(p.ownerName,"发起人"):names.getOrDefault(user,user.toString().substring(0,8));
	}

	Team snapshot(Project p,UUID user,boolean op) {
		var design=p.design.snapshot(p,user);
		if (!p.owner.equals(user) && !p.invites.contains(user) && !(op && p.reviewed())) {
			if (design==null) return null;
			return new Team(List.of(),List.of(),Map.of(),List.of(),false,null,Map.of(),"",design,null);
		}
		var contribution=p.ledger.contributions();
		var participants=new LinkedHashSet<>(p.invites);
		participants.add(p.owner);
		participants.addAll(contribution.keySet());
		var members=new ArrayList<Member>();
		for (UUID id:participants) {
			int[] totals=contribution.getOrDefault(id,new int[2]);
			String role=id.equals(p.owner)?"发起人":supervisor(p,id)?"监工":p.invites.contains(id)?"成员":"历史";
			members.add(new Member(id.toString(),name(p,id),role,totals[0],totals[1],id.equals(user)));
		}
		members.sort(Comparator.comparingInt(Member::given).reversed().thenComparing(Member::name));
		var jobs=new ArrayList<Contract>();
		contracts.forEach((n,id)->jobs.add(new Contract(n,id.toString(),completed.contains(n))));
		var log=new ArrayList<>(events);
		Collections.reverse(log);
		return new Team(members,jobs,p.ledger.stock(),log,supervisor(p,user),p.repair,Map.copyOf(cities),
			JunctionControl.status(p),design,p.owner.equals(user)?p.phases:null);
	}

	String manage(Project p,ServerPlayerEntity actor,String command,Store store) {
		UUID user=actor.getUuid();
		ensure(user.equals(p.owner) || p.invites.contains(user),"仅工程成员可以管理协作任务");
		String[] args=command.split(" ",3);
		String result;
		switch (args[0]) {
			case "promote","demote","remove" -> {
				ensure(p.owner.equals(user) && args.length==2,"仅发起人可调整权限");
				UUID id=UUID.fromString(args[1]);
				ensure(!p.owner.equals(id) && p.invites.contains(id),"无此受邀成员");
				if ("remove".equals(args[0])) ensure(p.stage!=BUILDING && p.stage!=BUILT,"请先暂停施工再移出成员");
				if ("promote".equals(args[0])) supervisors.add(id);
				else supervisors.remove(id);
				if ("remove".equals(args[0])) {
					p.invites.remove(id);
					contracts.entrySet().removeIf(entry->entry.getValue().equals(id));
					completed.retainAll(contracts.keySet());
					if (p.stage==OPEN || p.stage==PAUSED || p.stage==READY) p.ledger.withdraw(id,store.data.refunds);
				}
				result=name(p,id)+(!p.invites.contains(id)?" 已移出":supervisors.contains(id)?" 设为监工":" 设为成员");
			}
			case "assign","clear","done","redo" -> {
				p.require(READY,PAUSED);
				ensure(args.length>=2,"请选择路段");
				int index=Integer.parseInt(args[1]);
				ensure(index>=0 && index<p.draft.points().size()-1 && !p.draft.points().get(index+1).branchStart(),"无此路段");
				String label="第 "+(index+1)+" 段";
				if ("done".equals(args[0])) {
					ensure(user.equals(contracts.get(index)),"仅承包人可提交本段");
					completed.add(index);
					result=label+" 已完成现场准备";
				} else {
					ensure(supervisor(p,user),"需要监工权限");
					if ("assign".equals(args[0])) {
						ensure(args.length==3,"请选择承包人");
						UUID id=UUID.fromString(args[2]);
						ensure(p.invites.contains(id) || p.owner.equals(id),"请选择工程成员");
						contracts.put(index,id);
						result=label+" 交给 "+name(p,id);
					} else if ("clear".equals(args[0])) {
						contracts.remove(index);
						result=label+" 已撤销分包";
					} else result=label+" 需重新检查";
					completed.remove(index);
				}
			}
			case "city" -> {
				ensure(p.owner.equals(user) && args.length==3,"仅发起人可命名站点");
				int index=Integer.parseInt(args[1]);
				ensure(index>=0 && index<p.draft.points().size() && p.draft.points().get(index).station(),"该点不是车站");
				String city=args[2].strip();
				ensure(!city.isBlank() && city.length()<=24 && city.chars().noneMatch(Character::isISOControl),"城市名需 1 至 24 字");
				cities.put(p.draft.points().get(index).pos().asLong(),city);
				result="站点命名为 "+city;
			}
			case "withdraw" -> {
				p.require(READY,PAUSED,OPEN);
				p.ledger.withdraw(user,store.data.refunds);
				result="本人未用仓储已转入可领取物资";
			}
			default -> throw new IllegalArgumentException("无效协作请求");
		}
		remember(actor);
		return result;
	}
}
