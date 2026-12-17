package zongheng.modid.server;

import zongheng.modid.Wire;
import zongheng.modid.Model.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.nio.channels.FileChannel;

final class Store {
	static final class State {
		Map<UUID,Transfer> transfers = new HashMap<>();
		Map<String,Project> projects = new LinkedHashMap<>();
		Map<UUID,Map<String,Integer>> refunds = new HashMap<>();
		Map<String,Library> presets = new LinkedHashMap<>();
	}
	record Transfer(String receipt,String project,int version,Map<String,Integer> items) {}
	static final class Library {
		String id=UUID.randomUUID().toString(),title,author;
		UUID owner;
		int version;
		boolean published,pending;

		Preset info(UUID user) {
			return new Preset(id,title,author,version,published,pending,owner.equals(user));
		}
	}
	record Upload(Map<String,byte[]> files,List<String> edits) {}
	final Path dir;
	final State data;
	boolean broken;

	Store(Path dir) {
		this.dir=dir;
		try {
			Files.createDirectories(dir);
			data=Files.exists(dir.resolve("world.gz"))?read("world.gz",State.class):new State();
			for (Project p:data.projects.values()) {
				p.plan=read(p.file(),Plan.class);
				restoreProgress(p);
				if (p.operating!=null) p.operating.plan=read(p.operating.file(),Plan.class);
				if (p.before!=null) {
					int v=p.beforeVersion>0?p.beforeVersion:p.version-1;
					String name=p.id+"-"+v+".plan";
					if (p.operating!=null && v==p.operating.version) p.beforeCells=p.operating.plan.cells();
					else if (Files.isRegularFile(dir.resolve(name))) p.beforeCells=read(name,Plan.class).cells();
				}
			}
		} catch (IOException e) { throw new UncheckedIOException(e); }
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

	private record Progress(long sequence, int cursor, Map<String,Integer> consumed, Set<Long> prepared) {}

	/** Compact write-ahead checkpoint. Full saves include its sequence and supersede older checkpoints. */
	void progress(Project p) {
		write(p.file()+".work",new Progress(++p.sequence,p.cursor,p.ledger.consumed(),p.prepared));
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
		p.cursor=journal.cursor();
		p.sequence=journal.sequence();
	}

	void save() { write("world.gz",data); }
}
