package zongheng.modid.server;

import areahint.api.v1.ApprovalStatus;
import areahint.api.v1.AreasHintApi;
import areahint.api.v1.ExternalApproval;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.network.ServerPlayerEntity;
import zongheng.modid.Model.*;
import zongheng.modid.Zongheng;

import java.util.*;

/** The Zongheng store owns the pending work. Area Hints only presents a version-bound review. */
final class AreaHintsReviews implements AutoCloseable {
	private final Works works;
	private final Object owner;
	private final Map<String,ExternalApproval.Ticket> tickets=new HashMap<>();

	private AreaHintsReviews(Works works,Object owner) {
		this.works=works;
		this.owner=owner;
	}

	static AreaHintsReviews connect(Works works) {
		var loader=FabricLoader.getInstance();
		if (!loader.isModLoaded("areas-hint")) return null;
		try {
			if (!AreasHintApi.supports("EXTERNAL_APPROVALS")) return null;
			var adapter=new AreaHintsReviews(works,loader.getModContainer(Zongheng.MOD_ID).orElseThrow());
			for (var p:List.copyOf(works.store.data.projects.values())) if (p.stage==Stage.REVIEW) adapter.project(p);
			for (var preset:List.copyOf(works.store.data.presets.values())) if (preset.pending) adapter.preset(preset);
			Zongheng.LOGGER.info("纵横审批已接入 Area Hints · 恢复 {} 项待审",adapter.tickets.size());
			return adapter;
		} catch (NoSuchMethodError | NoClassDefFoundError legacy) {
			return null;
		} catch (RuntimeException | LinkageError failure) {
			Zongheng.LOGGER.warn("无法接入 Area Hints，保留纵横内审批",failure);
			return null;
		}
	}

	private static String title(String text) {
		return text.replaceAll("[\\p{Cntrl}§]"," ");
	}

	private void project(Project p) {
		var points=p.draft.points();
		String type=p.draft.width()==0?"铁路":p.draft.width()+" 格冰道";
		String summary=type+" · "+points.get(0).pos().toShortString()+" → "+points.get(points.size()-1).pos().toShortString()
			+" · "+points.size()+" 个控制点 · "+p.plan.cells().size()+" 格（含净空）"
			+" · 预算 "+p.need.values().stream().mapToLong(Integer::longValue).sum()+" 件。请在纵横工程页核对完整路线和用料。";
		register(p.id,p.version,p.owner,p.ownerName,p.dimension,"纵横工程 · "+title(p.draft.title()),summary,false);
	}

	private void preset(Store.Library p) {
		register(p.id,p.version,p.owner,p.author,"","纵横预设 · "+title(p.title),
			"申请向全服公开此版本。可在纵横预设页检查接口与模型。",true);
	}

	private void register(String id,int version,UUID applicant,String author,String dimension,String title,String details,boolean preset) {
		if (tickets.containsKey(id)) return;
		try {
			String key=(preset?"preset.":"project.")+id+"."+version;
			var form=new ExternalApproval(key,applicant,author,dimension,title+" v"+version,details);
			var ticket=AreasHintApi.server().registerApproval(owner,form,(reviewer,status,comment,done)->{
				Action action=switch (status) {
					case APPROVED -> preset?Action.ALLOW:Action.APPROVE;
					case RETURNED -> preset?Action.DENY:Action.RETURN;
					case REJECTED -> preset?Action.DENY:Action.REJECT;
					default -> throw new IllegalArgumentException("审批结果无效");
				};
				works.review(reviewer,new Request(action,id,version,null,comment,null,null),success->{
					if (success) tickets.remove(id);
					try { done.accept(success); }
					catch (RuntimeException | LinkageError failure) {
						Zongheng.LOGGER.warn("域名审批回执发送失败 {}",id,failure);
					}
				});
			});
			tickets.put(id,ticket);
		} catch (RuntimeException | LinkageError failure) {
			Zongheng.LOGGER.warn("无法登记 {} 的域名审批，请在纵横内审核",id,failure);
		}
	}

	void committed(ServerPlayerEntity actor,Request r,Project result) {
		try {
			switch (r.action()) {
				case SUBMIT -> {
					if (result.stage==Stage.REVIEW) project(result);
				}
				case PUBLISH -> {
					var preset=works.store.data.presets.get(r.id());
					if (preset.pending) { preset(preset); return; }
					resolve(actor,r,ApprovalStatus.APPROVED);
				}
				case CANCEL -> {
					var ticket=tickets.remove(r.id());
					if (ticket!=null) ticket.close();
				}
				case APPROVE,AMEND,ALLOW -> resolve(actor,r,ApprovalStatus.APPROVED);
				case RETURN -> resolve(actor,r,ApprovalStatus.RETURNED);
				case REJECT,DENY -> resolve(actor,r,ApprovalStatus.REJECTED);
				default -> {}
			}
		} catch (RuntimeException | LinkageError failure) {
			Zongheng.LOGGER.warn("纵横已保存，域名审批同步失败 {}",r.id(),failure);
		}
	}

	private void resolve(ServerPlayerEntity actor,Request r,ApprovalStatus status) {
		var ticket=tickets.remove(r.id());
		if (ticket!=null) ticket.resolve(actor.getUuid(),actor.getGameProfile().getName(),status,r.text());
	}

	@Override public void close() {
		for (var ticket:List.copyOf(tickets.values())) {
			try { ticket.close(); }
			catch (RuntimeException | LinkageError failure) {
				Zongheng.LOGGER.warn("撤下域名审批失败",failure);
			}
		}
		tickets.clear();
	}
}
