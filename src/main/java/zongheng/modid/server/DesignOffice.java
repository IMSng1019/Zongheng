package zongheng.modid.server;

import zongheng.modid.Model.Design;
import zongheng.modid.Model.Issue;
import zongheng.modid.Model.Scheme;
import zongheng.modid.Model.Stage;

import java.util.*;

import static zongheng.modid.server.LibraryService.ensure;

/** Separate design access from membership, construction authority and ownership. */
final class DesignOffice {
	static final long LEASE_MILLIS=10*60*1000L;
	private static final int MAX_SCHEMES=8, MAX_EDITORS=16;
	private final Map<UUID,String> editors=new LinkedHashMap<>();
	private final List<Scheme> schemes=new ArrayList<>();
	private record Lease(UUID user,String token,long until) {}
	// Locks cannot survive a server restart. Project versions and branch ids do.
	private transient Lease lease;

	private boolean draft(Project p) { return p.stage==Stage.DRAFT || p.stage==Stage.RETURNED; }

	boolean editor(Project p,UUID user) {
		return draft(p) && editors.containsKey(user);
	}

	boolean uses(String preset) {
		return schemes.stream().anyMatch(s->s.draft().presets().contains(preset));
	}

	void inherit(Project p,Project old) {
		schemes.addAll(old.design.schemes);
		if (draft(p) && draft(old)) editors.putAll(old.design.editors);
	}

	private Lease active(long now) {
		return lease!=null && now<lease.until()?lease:null;
	}

	private String name(Project p,UUID id) {
		return p.owner.equals(id)?Objects.toString(p.ownerName,"发起人"):editors.getOrDefault(id,"设计成员");
	}

	Design snapshot(Project p,UUID user) {
		return snapshot(p,user,System.currentTimeMillis());
	}

	Design snapshot(Project p,UUID user,long now) {
		if (!p.owner.equals(user) && !editor(p,user)) return null;
		var current=draft(p)?active(now):null;
		boolean mine=current!=null && user.equals(current.user());
		Map<String,String> list=new LinkedHashMap<>();
		if (draft(p) && p.owner.equals(user)) editors.forEach((id,name)->list.put(id.toString(),name));
		return new Design(Collections.unmodifiableMap(list),current==null?"":name(p,current.user()),
			current!=null && (p.owner.equals(user) || mine)?current.token():"",mine,
			current==null?0:current.until()-now,List.copyOf(schemes));
	}

	String grant(Project p,UUID actor,UUID guest,String guestName) {
		p.require(Stage.DRAFT,Stage.RETURNED);
		ensure(p.owner.equals(actor),"仅发起人可授权协作设计");
		ensure(guest!=null && !p.owner.equals(guest),"请输入其他在线玩家名");
		ensure(editors.size()<MAX_EDITORS || editors.containsKey(guest),"最多授权 16 名协作设计者");
		editors.put(guest,guestName);
		return "已授权 "+guestName+" 参与草稿设计";
	}

	String manage(Project p,UUID actor,String command,long now) {
		ensure(p.owner.equals(actor) || editor(p,actor),"无设计权限，请重新打开工程");
		String[] parts=command.split(" ",2);
		String argument=parts.length==2?parts[1]:"";
		if (parts[0].equals("delete")) {
			ensure(p.owner.equals(actor),"仅发起人可删除方案分支");
			ensure(schemes.removeIf(s->s.id().equals(argument)),"方案已删除，请刷新");
			return "已删除方案分支，主稿未修改";
		}
		p.require(Stage.DRAFT,Stage.RETURNED);
		Lease current=active(now);
		return switch (parts[0]) {
			case "revoke" -> {
				ensure(p.owner.equals(actor),"仅发起人可撤销设计权限");
				var guest=UUID.fromString(argument);
				String name=editors.remove(guest);
				ensure(name!=null,"此人不是协作设计者");
				if (current!=null && current.user().equals(guest)) lease=null;
				yield "已撤回 "+name+" 的设计权限";
			}
			case "take" -> {
				if (current!=null) ensure(current.user().equals(actor),"编辑锁由 "+name(p,current.user())+" 持有");
				lease=new Lease(actor,current==null?UUID.randomUUID().toString():current.token(),now+LEASE_MILLIS);
				yield "已取得 10 分钟编辑锁 · 保存主稿后释放";
			}
			case "release" -> {
				ensure(current!=null && current.token().equals(argument),"编辑锁已变化，请刷新");
				ensure(current.user().equals(actor) || p.owner.equals(actor),"仅持锁人或发起人可释放编辑锁");
				lease=null;
				yield "已释放编辑锁";
			}
			default -> throw new IllegalArgumentException("无效设计操作");
		};
	}

	void requireAvailable(Project p,UUID user) {
		var current=active(System.currentTimeMillis());
		if (current!=null && !current.user().equals(user))
			throw new IllegalArgumentException(name(p,current.user())+" 正在编辑，请先刷新或收回编辑锁");
	}

	void requireWrite(Project p,UUID actor,String token,long now) {
		var current=active(now);
		if (p.owner.equals(actor)) {
			ensure(current==null || current.user().equals(actor),"他人正在编辑，请先刷新或收回编辑锁");
			return;
		}
		ensure(editor(p,actor),"仅发起人或已授权的草稿设计者可保存");
		ensure(current!=null && current.user().equals(actor) && current.token().equals(token),
			"编辑锁已过期或被收回，请在管理页重新取得");
	}

	void checkScheme(Project p,UUID actor,String title,String token,long now) {
		requireWrite(p,actor,token,now);
		p.require(Stage.DRAFT,Stage.RETURNED,Stage.READY,Stage.WAITING,Stage.PAUSED,Stage.LOADED,Stage.OPEN,Stage.RETIRED);
		ensure(!title.isBlank() && title.length()<=24 && title.chars().noneMatch(Character::isISOControl),"方案名需 1 至 24 字");
		ensure(schemes.size()<MAX_SCHEMES,"最多保留 8 个方案，请先删除旧方案");
		ensure(schemes.stream().noneMatch(s->s.name().equals(title)),"方案名已存在，请使用另一个名称");
	}

	void saveScheme(Project p,UUID actor,String title,String token,Project preview,long now) {
		checkScheme(p,actor,title,token,now);
		p.requireVersion(preview.version);
		ensure(p.id.equals(preview.id),"方案不属于该工程");
		long material=preview.need.values().stream().mapToLong(Integer::longValue).sum();
		int issues=(int)preview.plan.issues().stream().filter(Issue::blocking).count()
			+(int)preview.problems.stream().filter(Issue::blocking).count();
		schemes.add(new Scheme(UUID.randomUUID().toString(),title,name(p,actor),p.version,preview.draft,
			material,preview.blocked.size(),preview.unknown.size(),issues,now));
	}
}
