package zongheng.modid.server;

import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;
import zongheng.modid.*;
import zongheng.modid.Model.*;
import zongheng.modid.plan.RoutePlanner;
import zongheng.modid.plan.AutoPlanner;
import zongheng.modid.template.*;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static zongheng.modid.Model.Stage.*;
import static zongheng.modid.server.LibraryService.ensure;

public final class Works implements AutoCloseable {
	private final MinecraftServer server;
	private final java.util.function.Function<UUID,ServerPlayerEntity> players;
	private final Config config;
	final Store store;
	private final Map<String,Project> projects;
	private final LibraryService library;
	private final Construction construction;
	private final AreaHintsReviews reviews;
	private final Queue<Job> queue=new ArrayDeque<>();
	private final ExecutorService worker=Executors.newSingleThreadExecutor();
	private final Outbox outbox;
	private Decommission.Index lastRemoval;
	private final Set<UUID> uploading=new HashSet<>();
	private final Map<UUID,Integer> last=new HashMap<>(), lastHistory=new HashMap<>();
	private final Map<ServerPlayerEntity,Map<String,Set<Long>>> explored=new WeakHashMap<>();
	private int current;

	public Works(MinecraftServer server) throws IOException {
		this(server,Config.load(),new Store(server.getSavePath(WorldSavePath.ROOT).resolve("zongheng")));
	}

	Works(MinecraftServer server,Config config,Store store) {
		this(server,config,store,server.getPlayerManager()::getPlayer);
	}

	Works(MinecraftServer server,Config config,Store store,java.util.function.Function<UUID,ServerPlayerEntity> players) {
		this.server=server;
		outbox=new Outbox(server);
		this.players=players;
		this.config=config;
		this.store=store;
		projects=store.data.projects;
		SharedJunctions.refresh(projects.values());
		library=new LibraryService(store,config);
		construction=new Construction(config,store);
		for (Project p:projects.values()) {
			if (p.stage==BUILDING || p.stage==BUILT) {
				p.stage=PAUSED;
				p.note="重启后等待发起人返回，复核续建";
				p.recover=true;
			}
		}
		reviews=AreaHintsReviews.connect(this);
		Zongheng.LOGGER.info("纵横已加载 {} 件默认样板，{} 项工程",Templates.defaults().size(),projects.size());
	}

	@Override public void close() {
		if (reviews!=null) reviews.close();
		worker.shutdownNow();
		outbox.close();
		if (!store.broken) store.save();
	}

	public void tick() {
		if (store.broken) return;
		store.migrateOne(worker);
		for (var player:server.getPlayerManager().getPlayerList()) {
			if (Math.floorMod(player.getId(),20)!=server.getTicks()%20) continue;
			var chunks=explored.computeIfAbsent(player,k->new HashMap<>()).computeIfAbsent(dim(player),k->new LinkedHashSet<>());
			var center=player.getChunkPos();
			for (int i=-2;i<=2;i++) for (int j=-2;j<=2;j++) {
				int x=center.x+i,z=center.z+j;
				if (player.getChunkFilter().isWithinDistance(x,z) && player.getServerWorld().getChunkManager().isChunkLoaded(x,z)) {
					chunks.add(net.minecraft.util.math.ChunkPos.toLong(x,z));
					if (chunks.size()>16384) chunks.remove(chunks.iterator().next());
				}
			}
		}
		if (!queue.isEmpty()) {
			Job job=queue.peek();
			try {
				if (job.step()) queue.remove();
			} catch (RuntimeException e) {
				queue.remove();
				job.fail(e);
			}
		}
		if (projects.isEmpty() && store.data.withdrawals.isEmpty()) return;
		List<Project> active=projects.values().stream().filter(p->p.stage==BUILDING || p.stage==BUILT || p.recover || p.filling!=null || !p.prepared.isEmpty()).toList();
		if (!active.isEmpty()) {
			Project p=active.get(Math.floorMod(current++,active.size()));
			var owner=players.apply(p.owner);
			if (p.filling!=null || !p.prepared.isEmpty()) {
				var world=server.getWorld(net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD,
					new net.minecraft.util.Identifier(p.dimension)));
				try {
					if (world!=null && construction.reconcile(p,world,config.blocksPerTick)) store.progress(p);
				} catch (RuntimeException failure) {
					store.broken=true;
					Zongheng.LOGGER.error("工程 {} 恢复异常，已暂停操作",p.id,failure);
					return;
				}
			} else if (p.recover) {
				if (!p.crew.ready()) {
					p.recover=false;
					p.note="等待分包交付，请发起人复核续建";
					p.crew.log(p.note);
				} else if (owner!=null && dim(owner).equals(p.dimension) && !p.busy && queue.isEmpty() &&
						last.getOrDefault(owner.getUuid(),-1)!=server.getTicks()) {
					receive(owner,new Request(Action.START,p.id,p.version,null,"",null,null));
				}
			} else if (!p.busy) {
				try {
					var previous=p.stage;
					construction.tick(p,owner);
					if (previous!=p.stage) {
						p.crew.log(p.note);
						store.save();
					}
				}
				catch (RuntimeException e) {
					p.stage=PAUSED;
					p.note=reason(e);
					p.crew.log("暂停 · "+p.note);
					if (owner!=null && owner.networkHandler!=null) owner.sendMessage(Text.literal("纵横暂停 · "+p.note));
					if (!store.broken) store.save();
				}
			}
		}
		if (config.junctionAssist) JunctionControl.tick(server,store);
		Atp.tick(server,store,config.surveyPerTick);
	}

	private static String dim(ServerPlayerEntity player) {
		return player.getServerWorld().getRegistryKey().getValue().toString();
	}

	private static String reason(Throwable e) {
		if (e instanceof CompletionException && e.getCause()!=null) return reason(e.getCause());
		if (e instanceof IllegalArgumentException || e instanceof IllegalStateException)
			return Objects.toString(e.getMessage(),"操作无效");
		Zongheng.LOGGER.error("工程操作失败",e);
		return "输入无效或工程处理失败，请检查服务端日志";
	}

	public void joined(ServerPlayerEntity actor) {
		if (store.broken) return;
		try { new InventoryOps(actor,store).recover(); }
		catch (RuntimeException failure) {
			store.broken=true;
			Zongheng.LOGGER.error("上线核对背包收据失败 {}",actor.getUuid(),failure);
		}
	}

	public void receive(ServerPlayerEntity actor,Request request) {
		receive(actor,request,null);
	}

	void review(UUID reviewer,Request request,Consumer<Boolean> done) {
		var actor=players.apply(reviewer);
		if (actor==null || !actor.getUuid().equals(reviewer) || actor.isDisconnected() || !actor.hasPermissionLevel(2)) {
			done.accept(false);
			return;
		}
		receive(actor,request,done);
	}

	private void receive(ServerPlayerEntity actor,Request request,Consumer<Boolean> review) {
		Job job=new Job(actor,request,review);
		if (review==null && !outbox.reserve(actor,job.delivery)) {
			actor.sendMessage(Text.literal("纵横 · 请求队列已满，请稍后再试"));
			return;
		}
		try {
			ensure(!store.broken,"存储异常，等待管理员处理");
			new InventoryOps(actor,store).recover();
			ensure(request.action()!=null && request.text()!=null && request.text().length()<=(review==null?256:4000) &&
				request.id()!=null && request.id().length()<=64,"请求参数无效");
			int now=server.getTicks();
			var throttle=request.action()==Action.HISTORY?lastHistory:last;
			ensure(throttle.getOrDefault(job.user,-1)!=now,"操作过快，请稍后重试");
			throttle.put(job.user,now);
			job.handle();
		} catch (RuntimeException e) { job.fail(e); }
	}

	private final class Job {
		final ServerPlayerEntity actor;
		final UUID user;
		final Request r;
		final Consumer<Boolean> review;
		final Action action;
		final boolean op;
		final Outbox.Delivery delivery=new Outbox.Delivery();
		final net.minecraft.server.world.ServerWorld world;
		List<Project> reservations;
		Project old,p;
		Site site;
		CompletableFuture<Plan> planning;
		CompletableFuture<List<AutoPlanner.Choice>> routing;
		CompletableFuture<Decommission.Index> removal;
		int offset;
		List<AutoPlanner.Choice> routes=List.of();
		List<Line> lines=List.of();
		List<String> dimensions=List.of();
		String schemeTitle,schemeLease;
		boolean more;
		boolean locked,design;
		Job(ServerPlayerEntity actor,Request request,Consumer<Boolean> review) {
			this.review=review;
			this.actor=actor;
			this.world=actor.getServerWorld();
			this.user=actor.getUuid();
			this.op=actor.hasPermissionLevel(2);
			this.r=request;
			this.action=r.action();
		}

		void fail(Throwable e) {
			String message=reason(e);
			if (actor.networkHandler==null) Zongheng.LOGGER.info("离线角色请求 {} 未执行 · {}",action,message);
			if (locked && action==Action.START && old!=null) {
				old.note=message;
				old.recover=false;
			}
			if (review!=null) {
				unlock();
				review.accept(false);
				if (actor.networkHandler!=null && !actor.isDisconnected()) actor.sendMessage(Text.literal("纵横 · "+message));
			} else reply(message,null,null);
		}

		void unlock() {
			if (locked && old!=null) old.busy=false;
			locked=false;
		}

		void committed(String message,Project result) {
			if (review!=null) {
				unlock();
				review.accept(true);
				return;
			}
			if (reviews!=null) reviews.committed(actor,r,result);
			reply(message,result,null);
		}

		void reply(String message,Project result,Store.Upload upload) {
			unlock();
			if (actor.networkHandler==null) return;
			View view=result==null?null:result.view(user,op,action==Action.DESIGN || action==Action.GIVE && !site.changed());
			send(message,()->view,upload,null);
		}

		void send(String message,java.util.function.Supplier<View> view,Store.Upload upload,List<Summary> page) {
			if (actor.networkHandler==null) return;
			var presets=switch (action) {
				case LIST,UPLOAD,PUBLISH,ALLOW,DENY,SHELVE,RESTORE_PRESET -> library.visible(user,op);
				default -> null;
			};
			var refunds=Map.copyOf(store.data.refunds.getOrDefault(user,Map.of()));
			outbox.encode(actor,delivery,op,r,()->new Reply(action,message,op,page,presets,view.get(),refunds,
				upload==null?Map.of():upload.files(),upload==null?List.of():upload.edits(),r.sequence(),routes,lines,more,dimensions));
		}

		boolean archived() {
			int version=action==Action.HISTORY?Integer.parseInt(r.text()):r.version();
			var entry=store.find(r.id(),version);
			if (entry==null) return false;
			ensure(entry.visible(user,op),"无权查看此归档");
			send("已读取归档",()->{
				var record=store.archived(entry);
				if (action==Action.GET) return record.view(user,op,false);
				ensure(record.historyVisible(user,op) && record.beforeVersion==r.version(),"无权查看上版");
				return Project.history(record.info(user),r.version(),store.read(record.id+"-"+r.version()+".plan",Plan.class));
			},null,null);
			return true;
		}

		void owner() { ensure(old!=null && old.owner.equals(user),"仅工程发起人可操作"); }
		void admin() { ensure(actor.hasPermissionLevel(2),"需要 OP 权限"); }

		void handle() {
			var inventory=new InventoryOps(actor,store);
			switch (action) {
				case LIST,MAP -> {
					int page=r.text().isBlank()?0:Integer.parseInt(r.text());
					ensure(page>=0 && page<1_000_000,"页码无效");
					String dimension=null;
					if (action==Action.MAP) {
						dimension=r.id().isEmpty()?dim(actor):r.id();
						if (page==0) dimensions=Catalog.dimensions(projects.values(),user,op,dim(actor));
					}
					var selected=Catalog.page(projects.values(),user,op,dimension,page,r.id());
					more=selected.more();
					if (action==Action.MAP) lines=selected.projects().stream().map(v->Catalog.line(v,user)).toList();
					send("",()->null,null,action==Action.MAP?null:selected.projects().stream().map(v->v.info(user)).toList());
					return;
				}
				case SHELVE,RESTORE_PRESET -> {
					library.shelve(r.id(),user,action==Action.SHELVE);
					reply(action==Action.SHELVE?"已归档预设，保留原件":"已恢复预设",null,null);
					return;
				}
				case ARCHIVES -> {
					int page=r.text().isBlank()?0:Integer.parseInt(r.text());
					var records=store.archiveEntries(user,op,page,21);
					more=records.size()>20;
					send("归档 · 第 "+(page+1)+" 页",()->null,null,more?records.subList(0,20):records);
					return;
				}
				case HISTORY,GET -> { if (archived()) return; }
				case CLAIM -> { reply("已领取 "+inventory.claim()+" 件，背包放不下的余料会保留",null,null); return; }
				case DOWNLOAD -> { reply("已读取预设",null,library.get(r.id(),user,op)); return; }
				case UPLOAD -> {
					library.validate(r);
					ensure(uploading.add(user),"上一套预设仍在校验");
					CompletableFuture.supplyAsync(()->Templates.read(r.files(),r.edits()),worker)
						.whenCompleteAsync((templates,error)->{
							uploading.remove(user);
							try {
								if (worker.isShutdown()) return;
								ensure(!actor.isDisconnected(),"已离开服务器");
								if (error!=null) { fail(error); return; }
								library.upload(actor,r,templates);
								reply("已保存私有版本，共 "+templates.size()+" 件",null,null);
							} catch (RuntimeException e) { fail(e); }
						},server);
					return;
				}
				case PUBLISH,ALLOW,DENY -> {
					library.publish(r,user,op);
					committed("预设发布状态已更新",null);
					return;
				}
			}
			old=projects.get(r.id());
			if (old!=null) {
				if (old.operating!=null && (!old.canSee(user,op) || (action==Action.TAG || action==Action.GET || action==Action.AUDIT || action==Action.HISTORY) && (action==Action.HISTORY?Integer.parseInt(r.text()):r.version())==old.operating.version)) {
					ensure(action==Action.GET || action==Action.HISTORY || action==Action.TAG || action==Action.AUDIT,
						"该线路正在改线，原运营版仅可查看、巡检和兑换行车牌");
					old=old.operating;
				}
				ensure(old.canSee(user,op),"无权查看");
				if (action==Action.GET) { reply("",old,null); return; }
				if (action==Action.HISTORY) {
					old.requireVersion(Integer.parseInt(r.text()));
					boolean current=r.version()==old.version;
					ensure(current || old.historyVisible(user,op) && old.beforeVersion==r.version(),"无权查看上版或版本已变化");
					Summary info=old.info(user);
					Plan loaded=current?old.plan:null;
					String file=old.id+"-"+r.version()+".plan";
					send("",()->Project.history(info,r.version(),loaded!=null?loaded:store.read(file,Plan.class)),null,null);
					return;
				}
				old.requireVersion(r.version());
				ensure(old.prepared.isEmpty() && old.filling==null,"服务器正在核对上次施工记录，请稍后再试");
				ensure(!old.busy,"此工程正在复核，稍后重试");
				ensure(dim(actor).equals(old.dimension),"请返回工程所在维度");
			} else ensure((r.id()==null || r.id().isEmpty()) &&
				(action==Action.PREVIEW || action==Action.AUTO || action==Action.SUBMIT || action==Action.SAVE),"找不到工程，请刷新");
			p=old;
			String message="工程已更新";
			switch (action) {
				case SALVAGE -> {
					owner();
					Decommission.source(p);
					offset=Integer.parseInt(r.text());
					ensure(offset>=0 && offset<=400000,"无效回收位置");
					schedule();
					return;
				}
				case DESIGN -> {
					long now=System.currentTimeMillis();
					if (r.text().equals("status")) {
						ensure(p.owner.equals(user) || p.design.editor(p,user),"无设计权限，请重新打开工程");
						reply("已刷新协作与方案",p,null);
						return;
					}
					if (r.text().startsWith("branch ")) {
						var fields=r.text().split(" ",3);
						ensure(fields.length==3,"请输入方案名");
						ensure(r.draft()!=null && r.draft().points().size()>=2,"画出至少一段线路再保存方案");
						schemeLease=fields[1];
						schemeTitle=fields[2].strip();
						p.design.checkScheme(p,user,schemeTitle,schemeLease,now);
						prepare();
						schedule();
						return;
					}
					if (r.text().startsWith("invite ")) {
						owner();
						var guest=server.getPlayerManager().getPlayer(r.text().substring(7).strip());
						ensure(guest!=null,"请输入其他在线玩家名");
						message=p.design.grant(p,user,guest.getUuid(),guest.getGameProfile().getName());
						guest.sendMessage(Text.literal("纵横 · 已获授权协作设计 "+p.draft.title()+"，请打开工程 → 管理"));
					} else message=p.design.manage(p,user,r.text(),now);
				}
				case AUTO,PREVIEW,SAVE,SUBMIT,AMEND -> {
					if (old!=null && (action==Action.SAVE || action==Action.SUBMIT))
						old.design.requireWrite(old,user,r.text(),System.currentTimeMillis());
					if (action==Action.AMEND) {
						admin();
						old.require(REVIEW);
						if (old.draft.equals(r.draft())) {
							schedule();
							return;
						}
					}
					else if (old!=null && !(op && (action==Action.PREVIEW || action==Action.AUTO))) {
						if (action==Action.SUBMIT || !old.design.editor(old,user)) owner();
						old.require(DRAFT,RETURNED,READY,WAITING,PAUSED,LOADED,OPEN,RETIRED);
					}
					if (old!=null && action==Action.PREVIEW && old.draft.equals(r.draft()) &&
							old.stage!=DRAFT && old.stage!=RETURNED) {
						ensure(old.stage!=BUILDING && old.stage!=BUILT,"施工期间请刷新进度");
						schedule();
						return;
					}
					prepare();
					schedule();
					return;
				}
				case CHECK,APPROVE,ACCEPT,GIVE,START,VERIFY -> {
					switch (action) {
						case APPROVE -> { admin(); p.require(REVIEW); }
						case ACCEPT -> { owner(); p.require(WAITING); }
						case GIVE -> ensure(p.canGive(user),"未获交料授权");
						case START -> { owner(); p.require(READY,PAUSED); ensure(p.crew.ready(),"仍有未交付的分包路段"); }
						case VERIFY -> { if (!op) owner(); p.require(LOADED); }
						default -> {
							ensure(op || p.owner.equals(user) || p.invites.contains(user),"无权复核");
							ensure(p.stage!=BUILDING && p.stage!=BUILT,"施工中，请先暂停");
						}
					}
					schedule();
					return;
				}
				case RETURN,REJECT -> {
					admin();
					p.require(REVIEW);
					ensure(!r.text().isBlank(),"请填写审批意见");
					p.stage=action==Action.RETURN?RETURNED:REJECTED;
					p.note=r.text();
				}
				case INVITE -> {
					owner();
					p.require(READY,PAUSED,BUILDING,OPEN);
					var guest=server.getPlayerManager().getPlayer(r.text().strip());
					ensure(guest!=null && !guest.getUuid().equals(p.owner),"请输入其他在线玩家名");
					p.crew.remember(guest);
					message="邀请 "+guest.getGameProfile().getName();
					p.invites.add(guest.getUuid());
					guest.sendMessage(Text.literal("纵横 · 已受邀参与 "+p.draft.title()+"，请打开工程列表"));
				}
				case TEAM -> {
					if (r.text().startsWith("phases ")) {
						owner();
						p.design.requireAvailable(p,user);
						message=PhaseSchedule.configure(p,r.text().substring(7));
					} else message=p.crew.manage(p,actor,r.text(),store);
				}
				case REPAIR -> {
					p.require(OPEN);
					message=Maintenance.handle(p,actor,config,store,r.text());
				}
				case AUDIT -> {
					ensure(op || p.crew.supervisor(p,user),"需要监工权限");
					Atp.request(p);
					reply("已安排巡检，请稍后刷新查看进度",p,null);
					return;
				}
				case PAUSE -> {
					ensure(op || p.crew.supervisor(p,user),"需要监工权限");
					p.require(BUILDING,BUILT);
					p.stage=PAUSED;
					p.note="手动暂停";
				}
				case CANCEL,RETIRE -> {
					if (!op) owner();
					p.design.requireAvailable(p,user);
					if (action==Action.RETIRE) p.require(OPEN,LOADED);
					else ensure(p.stage!=OPEN && p.stage!=RETIRED,"通车工程请使用停用");
					p.stage=action==Action.RETIRE?RETIRED:CANCELLED;
					p.recover=false;
					p.ledger.settle(store.data.refunds);
					p.note="余料已结算，已放方块原样保留";
				}
				case TAG -> {
					p.require(OPEN,LOADED);
					ensure(p.plan.filters().stream().anyMatch(f->f.label().equals(r.text())),"未找到已装填牌名");
					inventory.tag(r.text());
					message="已兑换 "+r.text();
				}
				default -> throw new IllegalArgumentException("操作无效");
			}
			if (action!=Action.TAG) p.crew.log(actor.getGameProfile().getName()+" · "+switch(action) {
				case RETURN -> "退回 "+r.text();
				case REJECT -> "拒绝 "+r.text();
				case CANCEL -> "取消工程";
				case RETIRE -> p.operating==null?"停用道路":"放弃改线";
				case PAUSE -> "暂停施工";
				default -> message;
			});
			if (p.stage==CANCELLED || p.stage==REJECTED) {
				store.archive(p);
				if (p.operating==null) projects.remove(p.id);
			}
			if (p.operating!=null && (p.stage==CANCELLED || p.stage==REJECTED || p.stage==RETIRED)) {
				Project original=p.operating;
				original.nextVersion=Math.max(original.nextVersion,p.version+1);
				original.note="改线 v"+p.version+" 已结束，继续运营原版 · "+p.note;
				projects.put(original.id,original);
				p=original;
				message=original.note;
			}
			if (action==Action.CANCEL || action==Action.REJECT || action==Action.RETIRE)
				SharedJunctions.refresh(projects.values());
			store.save();
			committed(message,p);
		}

		void prepare() {
			Draft d=r.draft();
			ensure(d!=null && d.title().length()<=48 && d.points().size()<=256 && d.names().size()<=256 &&
				d.choices().size()<=416 && d.choices().values().stream().allMatch(v->v.length()<=128) &&
				d.choices().keySet().stream().allMatch(v->v.length()<=48) && d.names().values().stream().allMatch(s->s.length()<=40),
				"标题、控制点或模板选择超限");
			d.validateBranches();
			var versions=d.presets();
			long length=0;
			for (int i=0;i<d.points().size();i++) {
				var point=d.points().get(i);
				var pos=point.pos();
				ensure(point.junction()==null || point.junction().length()<=40,"路口名过长");
				ensure(!actor.getServerWorld().isOutOfHeightLimit(pos) && actor.getServerWorld().getWorldBorder().contains(pos),"坐标超出世界");
				if (i>0 && !point.branchStart()) length+=d.points().get(i-1).pos().getManhattanDistance(pos);
			}
			ensure(length<=config.maxLength,"路线过长，请分段");
			design=true;
			p=new Project();
			p.owner=old==null?user:old.owner;
			p.ownerName=old==null?actor.getGameProfile().getName():old.ownerName;
			p.dimension=dim(actor);
			p.draft=d;
			if (old!=null) {
				p.id=old.id;
				p.version=old.version;
				p.nextVersion=old.nextVersion;
				p.previousPlan(old);
				p.crew.inherit(p,old);
				p.phases=old.phases;
				if (action==Action.SAVE || action==Action.SUBMIT || action==Action.AMEND)
					PhaseSchedule.validate(old,d);
				p.operating=old.stage==OPEN?old:old.operating;
				if (!user.equals(old.owner)) {
					var original=old.draft.presets();
					for (var id:versions) ensure(original.contains(id) || library.isPublic(id),"改线只能使用原审核版本或已公开的预设");
				}
				p.stage=old.stage;
				p.surveyed.addAll(old.surveyed);
				if (p.operating==null) {
					p.registered=old.registered;
					p.pendingRegistration=old.pendingRegistration;
				}
			} else {
				ensure(projects.values().stream().filter(v->v.owner.equals(user) && v.stage!=CANCELLED && v.stage!=REJECTED)
					.count()<config.maxProjects,"个人工程数达到上限");
				if (action==Action.PREVIEW || action==Action.AUTO) p.id="";
			}
		}

		void schedule() {
			ensure(queue.size()<64 && queue.stream().noneMatch(j->j.user.equals(user)),"上次勘察尚未结束");
			if (old!=null) old.busy=true;
			locked=true;
			queue.add(this);
		}

		List<Project> occupied() {
			var active=new ArrayList<Project>();
			for (var other:projects.values()) {
				if (other.id.equals(p.id) || !other.dimension.equals(p.dimension)) continue;
				if (other.active()) active.add(other);
				if (other.operating!=null) active.add(other.operating);
			}
			return active;
		}

		boolean step() {
			ensure(!actor.isDisconnected() && actor.getServerWorld()==world,"已离开工程所在世界");
			ensure(op==actor.hasPermissionLevel(2),"权限变化，请刷新");
			if (action==Action.SALVAGE) {
				int version=Decommission.source(p);
				if (lastRemoval==null || !lastRemoval.matches(p,version)) {
					if (removal==null) {
						Plan retained=p.stage==OPEN?p.plan:null;
						var id=p.id;
						Plan offline=p.stage==RETIRED?p.plan:null;
						removal=CompletableFuture.supplyAsync(()->Decommission.index(id,version,
							offline==null?store.read(id+"-"+version+".plan",Plan.class):offline,retained),worker);
					}
					if (!removal.isDone()) return false;
					lastRemoval=removal.join();
				}
				var page=lastRemoval.inspect(actor,p,config,occupied(),offset);
				var response=View.removals(p.info(user),page);
				p.busy=false;
				locked=false;
				send("现场复核完成 · 仅供人工核对",()->response,null,null);
				return true;
			}
			// Only the queue head may acquire new land. Other requests can release it
			// while a worker plans, invalidating connections to an operating road.
			if (site==null) {
				reservations=occupied();
				site=new Site(actor,p,config,reservations);
				site.explored=explored.getOrDefault(actor,Map.of()).getOrDefault(p.dimension,Set.of());
				site.auto=action==Action.AUTO;
				if (design) site.route();
				else site.begin();
			}
			if (action==Action.AUTO) {
				if (routing==null) {
					if (!site.capture(config.surveyPerTick)) return false;
					var pieces=library.resolve(p.draft,p.owner);
					routing=CompletableFuture.supplyAsync(()->AutoPlanner.search(p.draft,pieces,site,config.maxCells,config.maxLength),worker);
				}
				if (!routing.isDone()) return false;
				ensure(reservations.equals(occupied()),"沿线工程占地有变，请重新选线");
				routes=routing.join();
				reply("选线完成，请选方案复核",null,null);
				return true;
			}
			if (design && p.plan==null) {
				if (planning==null) {
					if (!site.capture(config.surveyPerTick)) return false;
					var pieces=library.resolve(p.draft,p.owner);
					planning=CompletableFuture.supplyAsync(()->Construction.ordered(RoutePlanner.plan(p.draft,pieces,site,config.maxCells)),worker);
				}
				if (!planning.isDone()) return false;
				p.plan=planning.join();
				if (old!=null) {
					for (var cell:p.plan.cells()) if (!old.index().containsKey(cell.pos().asLong())) p.added++;
					p.released=old.plan.cells().size()-p.plan.cells().size()+p.added;
					Construction.inherit(p,old);
				}
				site.begin();
			}
			ensure(reservations.equals(occupied()),"沿线工程占地有变，请重新勘察");
			if (!site.check(config.surveyPerTick)) return false;
			if (action==Action.PREVIEW) { reply("预览已更新",p,null); return true; }
			if (action==Action.DESIGN) {
				for (String id:p.draft.presets()) ensure(library.isPublic(id) ||
					store.data.presets.containsKey(id) && !store.data.presets.get(id).shelved,"套装已归档，请先恢复");
				old.design.saveScheme(old,user,schemeTitle,schemeLease,p,System.currentTimeMillis());
				old.crew.log(actor.getGameProfile().getName()+" · 新建方案分支");
				store.save();
				reply("方案已保存 · "+schemeTitle+" · 主稿未修改",old,null);
				return true;
			}
			if (action==Action.CHECK) {
				store.save();
				reply("复核完成，待清障 "+p.blocked.size()+"，待勘察 "+p.unknown.size(),p,null);
				return true;
			}
			if (action!=Action.SAVE) {
				ensure(site.collision==null,site.collision);
				var issue=p.plan.issues().stream().filter(Issue::blocking).findFirst();
				ensure(issue.isEmpty(),issue.map(Issue::reason).orElse(""));
				ensure(!p.plan.cells().isEmpty(),"空线路无法施工");
				ensure(!site.conflict && !site.unsafe && p.unknown.isEmpty(),
					p.problems.isEmpty()?"存在冲突或待勘察区段":p.problems.get(0).reason());
			}
			String message="操作成功";
			Action effective=action==Action.AMEND && p==old ? Action.APPROVE : action;
			switch(effective) {
				case SAVE,SUBMIT,AMEND -> {
					if (old!=null && action!=Action.AMEND) old.design.requireWrite(old,user,r.text(),System.currentTimeMillis());
					for (String id:p.draft.presets()) ensure(library.isPublic(id) ||
						store.data.presets.containsKey(id) && !store.data.presets.get(id).shelved,"套装已归档，请先恢复");
					p.version=Math.max(p.version+1,p.nextVersion);
					p.submitted=action!=Action.SAVE;
					p.stage=action==Action.SAVE?DRAFT:action==Action.AMEND?WAITING:op?READY:REVIEW;
					if (old!=null) p.design.inherit(p,old);
					p.note=action==Action.AMEND?"OP 改线已批准，等待接受 "+r.text():"";
					store.write(p.file(),p.plan);
					if (old!=null) {
						old.ledger.settle(store.data.refunds);
						old.repair=null;
					}
					projects.put(p.id,p);
					message="已保存工程版本 "+p.version;
				}
				case APPROVE,ACCEPT -> {
					p.stage=READY;
					p.note=effective==Action.APPROVE?r.text():"已接受改线";
					message=effective==Action.APPROVE?"批准工程":"已接受改线";
				}
				case GIVE -> message="本次交料 "+new InventoryOps(actor,store).give(p,r.text())+" 件";
				case START -> {
					ensure(p.blocked.isEmpty(),"仍有障碍或已施工位置改变，请复核");
					boolean free=InventoryOps.freeMaterials(actor);
					if (!free) {
						ensure(!p.recover || !p.freeBatch,"创造 OP 免耗材已失效，请确认用料后续建");
						for (var e:p.need.entrySet()) ensure(p.ledger.missing(e.getKey(),e.getValue())==0,"缺少 "+e.getKey());
					}
					p.freeBatch=free;
					p.stage=BUILDING;
					p.waitingTicks=0;
					p.inspection=0;
					// A shutdown can occur immediately after inserting the pair.
					// Give the resumed hopper circuit time to drain before inspecting.
					if (!p.filled.isEmpty()) p.delay=80;
					message=p.note=free?"正在施工 · 创造 OP 免耗材":"正在施工";
					p.recover=false;
				}
				case VERIFY -> {
					ensure(p.blocked.isEmpty(),"存在中断或结构异常，不能通车");
					for (Filter f:p.plan.filters()) ensure(site.world.getBlockEntity(f.pos()) instanceof HopperBlockEntity h &&
						Construction.settled(h,f.label()),"漏斗尚未就绪 "+f.pos().toShortString());
					RoadGeometry.requirePassage(p);
					if (p.operating!=null) {
						p.supersededVersion=p.operating.version;
						p.operating.ledger.settle(store.data.refunds);
						p.registered=p.operating.registered;
						p.pendingRegistration=p.operating.pendingRegistration;
						p.operating=null;
					}
					p.faults.clear();
					p.stage=OPEN;
					message=p.note="已通过试车验收";
					p.atp="待同步";
				}
				default -> throw new IllegalStateException("无效的工程操作");
			}
			p.crew.remember(actor);
			p.crew.log(actor.getGameProfile().getName()+" · "+message);
			if (effective==Action.SAVE || effective==Action.SUBMIT || effective==Action.AMEND ||
					effective==Action.APPROVE || effective==Action.ACCEPT || effective==Action.VERIFY)
				SharedJunctions.refresh(projects.values());
			store.save();
			committed(message,p);
			return true;
		}
	}
}
