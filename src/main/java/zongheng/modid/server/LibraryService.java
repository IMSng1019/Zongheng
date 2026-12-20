package zongheng.modid.server;

import net.minecraft.server.network.ServerPlayerEntity;
import zongheng.modid.Model.*;
import zongheng.modid.template.*;
import java.util.*;

final class LibraryService {
	private final Store store;
	private final Config config;
	private final Map<String,List<Template>> cache=new LinkedHashMap<>();
	private final Map<String,Store.Library> all;

	LibraryService(Store store,Config config) {
		this.store=store;
		this.config=config;
		all=store.data.presets;
	}

	static void ensure(boolean ok,String message) {
		if (!ok) throw new IllegalArgumentException(message);
	}

	List<Preset> visible(UUID user,boolean op) {
		List<Preset> presets=new ArrayList<>();
		presets.add(new Preset("default","纵横原版","服主",1,true,false,false));
		var reviewed=new HashSet<String>();
		if (op) for (var project:store.data.projects.values()) {
			if (project.reviewed()) reviewed.addAll(project.draft.presets());
		}
		for (var p:all.values()) if (p.owner.equals(user) || !p.shelved &&
			(p.published || op && (p.pending || reviewed.contains(p.id)))) presets.add(p.info(user));
		return presets;
	}

	private boolean mayRead(Store.Library p,UUID user,boolean op) {
		return p.owner.equals(user) || !p.shelved && (p.published || op && (p.pending || store.data.projects.values().stream()
			.anyMatch(project->project.reviewed() && project.draft.presets().contains(p.id))));
	}

	Store.Upload get(String id,UUID user,boolean op) {
		var p=all.get(id);
		ensure(p!=null && mayRead(p,user,op),"没有此预设的访问权限");
		return store.read(id+".preset",Store.Upload.class);
	}

	Map<String,List<Template>> resolve(Draft draft,UUID owner) {
		Map<String,List<Template>> versions=new LinkedHashMap<>();
		for (String id:draft.presets()) versions.put(id,use(id,owner));
		return Map.copyOf(versions);
	}

	boolean isPublic(String id) {
		return "default".equals(id) || all.containsKey(id) && all.get(id).published;
	}

	List<Template> use(String id, UUID owner) {
		if ("default".equals(id)) return Templates.defaults();
		var p=all.get(id);
		ensure(p!=null && !p.shelved && (p.published || p.owner.equals(owner)),"仅可使用自己的私有预设或已公开版本");
		if (!cache.containsKey(id)) {
			var u=get(id,owner,false);
			cache(id,Templates.read(u.files(),u.edits()));
		}
		return cache.get(id);
	}

	private void cache(String id,List<Template> pieces) {
		if (cache.size()>=8) cache.remove(cache.keySet().iterator().next());
		cache.put(id,pieces);
	}

	void validate(Request r) {
		ensure(!r.text().isBlank() && r.text().length()<=48,"预设名称应为 1 至 48 字");
		ensure(r.files()!=null && !r.files().isEmpty() && r.files().size()<=config.maxFiles,"文件数超限");
		ensure(r.edits()!=null && r.edits().size()<=128 && r.edits().stream().allMatch(s->s.length()<=128),"校正指令超限");
		long length=0;
		for (var e:r.files().entrySet()) {
			String file=e.getKey();
			ensure(!file.contains("/") && !file.contains("\\") && file.length()<=128,"文件名无效");
			length+=e.getValue().length;
		}
		ensure(length<=config.uploadBytes,"预设上传总大小超限");
	}

	void upload(ServerPlayerEntity player,Request r,List<Template> pieces) {
		var p=new Store.Library();
		p.title=r.text();
		p.author=player.getGameProfile().getName();
		p.owner=player.getUuid();
		int count=0;
		for (var v:all.values()) if (v.owner.equals(p.owner)) {
			if (!v.shelved) count++;
			if (v.title.equals(p.title)) p.version=Math.max(p.version,v.version);
		}
		ensure(count<config.maxPresets,"个人预设版本数已达上限");
		p.version++;
		store.write(p.id+".preset",new Store.Upload(r.files(),r.edits()));
		cache(p.id,pieces);
		all.put(p.id,p);
		store.save();
	}

	void shelve(String id,UUID user,boolean archive) {
		var p=all.get(id);
		ensure(p!=null && p.owner.equals(user) && !p.pending && !p.published,"只能管理自己的未发布、未送审预设");
		ensure(p.shelved!=archive,"版本状态已变更，请刷新");
		if (archive) {
			for (var project:store.data.projects.values()) {
				ensure(!project.draft.presets().contains(id) && !project.design.uses(id) &&
					(project.phases==null || !project.phases.full().presets().contains(id)) && (project.operating==null ||
					!project.operating.draft.presets().contains(id) && !project.operating.design.uses(id) &&
					(project.operating.phases==null || !project.operating.phases.full().presets().contains(id))),
					"当前工程或方案分支仍在引用此版本");
			}
			cache.remove(id);
		} else ensure(all.values().stream().filter(v->v.owner.equals(user) && !v.shelved).count()<config.maxPresets,
			"个人预设版本数已达上限");
		p.shelved=archive;
		store.save();
	}

	void publish(Request r,UUID user,boolean op) {
		var p=all.get(r.id());
		ensure(p!=null && !p.shelved && !p.published,"预设不存在或已公开");
		if (r.action()==Action.PUBLISH) {
			ensure(user.equals(p.owner),"仅作者可申请");
			p.pending=!op;
			p.published=op;
		} else {
			ensure(op && p.pending,"仅 OP 可审核待发布预设");
			p.pending=false;
			p.published=r.action()==Action.ALLOW;
		}
		store.save();
	}
}
