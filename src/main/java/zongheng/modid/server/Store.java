package zongheng.modid.server;

import zongheng.modid.Wire;
import zongheng.modid.Model.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.channels.FileChannel;

final class Store {
	static final class State {
		boolean checkedArchives;
		Map<UUID,Transfer> transfers = new HashMap<>();
		Map<String,Project> projects = new LinkedHashMap<>();
		Map<String,Project> withdrawals = new LinkedHashMap<>();
		Map<String,Archive> archives = new LinkedHashMap<>();
		Map<UUID,Map<String,Integer>> refunds = new HashMap<>();
		Map<String,Library> presets = new LinkedHashMap<>();
	}
	record Archive(String id,int version,UUID owner,Set<UUID> invites,boolean submitted,
			String title,int width,String dimension,String ownerName,Stage stage,String note,int cursor,int total) {
		boolean visible(UUID user,boolean op) {
			return owner.equals(user) || invites.contains(user) || op && submitted;
		}
		Summary info(UUID user) {
			var titleOnly=new Draft(title,"default",width,List.of(),Map.of(),Map.of());
			return new Summary(id,ownerName,dimension,titleOnly,version,stage,owner.equals(user),
				invites.contains(user),note,"已归档",cursor,total);
		}
		String file() { return id+"-"+version+".archive"; }
	}
	record Transfer(String receipt,String project,int version,Map<String,Integer> items) {}
	static final class Library {
		String id=UUID.randomUUID().toString(),title,author;
		UUID owner;
		int version;
		boolean published,pending,shelved;

		Preset info(UUID user) {
			return new Preset(id,title,author,version,published,pending,owner.equals(user),shelved);
		}
	}
	record Upload(Map<String,byte[]> files,List<String> edits) {}
	final Path dir;
	final State data;
	boolean broken;
	private final Queue<Archive> legacy=new ArrayDeque<>();
	private CompletableFuture<Project> migration;
	private boolean migrationFailed;

	Store(Path dir) {
		this.dir=dir;
		try {
			Files.createDirectories(dir);
			data=Files.exists(dir.resolve("world.gz"))?read("world.gz",State.class):new State();
			if (data.archives.isEmpty()) data.checkedArchives=true;
			else if (!data.checkedArchives) {
				var latest=new LinkedHashMap<String,Archive>();
				for (var a:data.archives.values()) if (!data.projects.containsKey(a.id()) && !data.withdrawals.containsKey(a.id()))
					latest.put(a.id(),a);
				legacy.addAll(latest.values());
			}
			for (Project p:List.copyOf(data.projects.values())) {
				if (p.before!=null && p.beforeVersion==0) p.beforeVersion=p.version-1;
				p.submitted=p.reviewed();
				// The first load migrates old terminal records. New worlds only read the index.
				if (p.stage==Stage.CANCELLED || p.stage==Stage.REJECTED) {
					archive(p);
					data.projects.remove(p.id);
					continue;
				}
				p.plan=read(p.file(),Plan.class);
				restoreProgress(p);
				if (p.operating!=null) p.operating.plan=read(p.operating.file(),Plan.class);
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
	}

	void archive(Project p) {
		if (p.stage!=Stage.CANCELLED && p.stage!=Stage.REJECTED) throw new IllegalStateException("工程尚未结束");
		var entry=new Archive(p.id,p.version,p.owner,Set.copyOf(p.invites),p.reviewed(),p.draft.title(),p.draft.width(),
			p.dimension,p.ownerName,p.stage,p.note,p.cursor,p.plan==null?0:p.plan.cells().size());
		// The index is published with the refund balances by the following atomic world save.
		var operating=p.operating;
		try {
			p.operating=null;
			write(entry.file(),p);
		} finally {
			p.operating=operating;
		}
		data.archives.put(entry.file(),entry);
		// An offline adapter may still own roads after the last draft is archived.
		if (operating==null) rememberWithdrawal(p);
	}

	// Version 1.4 kept receipts in archived metadata without a retry index.
	// Read at most one record in the background. Never open historical plans.
	void migrateOne(Executor executor) {
		if (data.checkedArchives || broken) return;
		if (migration!=null) {
			if (!migration.isDone()) return;
			var entry=legacy.remove();
			try {
				Project p=migration.join();
				if (!entry.id().equals(p.id) || entry.version()!=p.version || entry.stage()!=p.stage)
					throw new IllegalStateException("归档索引不一致");
				if (!data.projects.containsKey(p.id)) rememberWithdrawal(p);
			} catch (RuntimeException failure) {
				migrationFailed=true;
				zongheng.modid.Zongheng.LOGGER.warn("旧归档 {} 撤回记录核对失败，重启重试",entry.file(),failure);
			}
			migration=null;
		}
		if (!legacy.isEmpty()) {
			String file=legacy.element().file();
			migration=CompletableFuture.supplyAsync(()->read(file,Project.class),executor);
		} else if (!migrationFailed) data.checkedArchives=true;
	}

	private void rememberWithdrawal(Project p) {
		if (!p.registered.isEmpty() || !p.pendingRegistration.isEmpty()) {
			Project retry=new Project();
			retry.id=p.id;
			retry.dimension=p.dimension;
			retry.stage=Stage.RETIRED;
			retry.draft=new Draft(p.draft.title(),"default",p.draft.width(),List.of(),Map.of(),Map.of());
			retry.registered.putAll(p.registered);
			retry.pendingRegistration.putAll(p.pendingRegistration);
			data.withdrawals.put(p.id,retry);
		}
	}

	Archive find(String id,int version) {
		return data.archives.get(id+"-"+version+".archive");
	}

	List<Summary> page(UUID user,boolean op,int page) {
		if (page<0) throw new IllegalArgumentException("归档页码无效");
		return archiveEntries(user,op,page,20);
	}

	List<Summary> archiveEntries(UUID user,boolean op,int page,int count) {
		if (page<0) throw new IllegalArgumentException("归档页码无效");
		var entries=new ArrayList<>(data.archives.values());
		Collections.reverse(entries);
		return entries.stream().filter(a->a.visible(user,op)).skip(20L*page).limit(count).map(a->a.info(user)).toList();
	}

	Project archived(Archive entry) {
		Project p=read(entry.file(),Project.class);
		p.plan=read(p.file(),Plan.class);
		return p;
	}

	<T> T read(String name, Class<T> type) {
		try { return Wire.read(Files.newInputStream(dir.resolve(name)),type,256*1024*1024); }
		catch (IOException e) { throw new UncheckedIOException(e); }
	}

	void write(String name,Object value) {
		if (broken) throw new IllegalStateException("存储异常，停止施工，请联系服主");
		Path temp=dir.resolve(name+".tmp");
		try {
			Wire.write(value,Files.newOutputStream(temp));
			try (var channel=FileChannel.open(temp,StandardOpenOption.WRITE)) { channel.force(true); }
			Files.move(temp,dir.resolve(name),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException | RuntimeException e) {
			broken=true;
			throw new IllegalStateException("保存失败，已冻结操作，请检查磁盘及备份",e);
		}
	}

	private record Progress(long sequence, int cursor, Map<String,Integer> consumed, Set<Long> prepared, boolean freeBatch) {}

	/** Compact write-ahead checkpoint. Full saves include its sequence and supersede older checkpoints. */
	void progress(Project p) {
		write(p.file()+".work",new Progress(++p.sequence,p.cursor,p.ledger.consumed(),p.prepared,p.freeBatch));
	}

	private void restoreProgress(Project p) {
		String file=p.file()+".work";
		if (!Files.isRegularFile(dir.resolve(file))) return;
		var journal=read(file,Progress.class);
		if (journal.sequence()<=p.sequence) return;
		if (journal.cursor()<p.cursor || journal.cursor()>p.plan.cells().size())
			throw new IllegalStateException("施工进度文件不一致 "+file);
		var previous=p.ledger.consumed();
		var delta=new TreeMap<>(journal.consumed());
		previous.forEach((k,n)->delta.merge(k,-n,Integer::sum));
		if (delta.values().stream().anyMatch(n->n<0)) throw new IllegalStateException("施工账本倒退 "+file);
		delta.values().removeIf(n->n==0);
		p.ledger.spend(delta);
		p.prepared=new LinkedHashSet<>(journal.prepared());
		p.freeBatch=journal.freeBatch();
		p.cursor=journal.cursor();
		p.sequence=journal.sequence();
	}

	void save() { write("world.gz",data); }
}
