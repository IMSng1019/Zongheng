package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.WorldSavePath;
import zongheng.modid.Model.Draft;
import zongheng.modid.Model.Summary;
import zongheng.modid.Wire;
import zongheng.modid.Zongheng;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Recovery is opt-in. The server never receives the contents just because a file exists. */
final class LocalDrafts {
	record Copy(UUID slot,String project,int version,Draft draft,long time) {}
	private final Map<UUID,Copy> copies=new LinkedHashMap<>();
	private final Path folder;
	private final Consumer<String> warn;
	private UUID active;

	LocalDrafts(MinecraftClient client,String dimension,Consumer<String> warn) {
		this.warn=warn;
		var server=client.getServer();
		var entry=client.getCurrentServerEntry();
		String location=server!=null ? "save/"+server.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize()
			: entry!=null ? "server/"+entry.address : null;
		if (location==null) {
			folder=null;
			warn.accept("未识别服务器，本地恢复已停用");
			return;
		}
		String scope=location+"\n"+client.player.getUuid()+"\n"+dimension;
		UUID key=UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8));
		folder=client.runDirectory.toPath().resolve("zongheng/drafts").resolve(key.toString());
		if (!Files.isDirectory(folder)) return;
		try (var paths=Files.newDirectoryStream(folder,"*.draft")) {
			for (var path:paths) read(path);
			if (!copies.isEmpty()) warn.accept("发现 "+copies.size()+" 份本地草稿 · 到工程页恢复");
		} catch (IOException | RuntimeException bad) {
			failed("读取本地草稿失败",bad);
		}
	}

	private void read(Path path) {
		if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) return;
		try (var stream=Files.newInputStream(path)) {
			var copy=Wire.read(stream,Copy.class,1024*1024);
			if (!path.equals(path(copy.slot())) || copy.project()==null || copy.draft().points().size()>256)
				throw new IOException("草稿格式错误");
			var draft=new RouteDraft();
			draft.reset(copy.draft());
			copies.put(copy.slot(),new Copy(copy.slot(),copy.project(),copy.version(),draft.snapshot(),copy.time()));
		} catch (IOException | RuntimeException bad) {
			failed("有本地草稿损坏，已保留原文件",bad);
		}
	}

	private Path path(UUID slot) {
		return folder.resolve(Objects.requireNonNull(slot)+".draft");
	}

	Path bookmarks() {
		return folder==null?null:folder.resolve("views.dat");
	}

	List<Copy> available() {
		return copies.values().stream().filter(c->!c.slot().equals(active))
			.sorted(Comparator.comparingLong(Copy::time).reversed()).toList();
	}

	void resume(Copy copy) {
		active=copy.slot();
	}

	void write(Summary project,Draft draft) {
		if (folder==null) return;
		if (active==null) active=UUID.randomUUID();
		Copy copy=new Copy(active,project==null?"":project.id(),project==null?0:project.version(),draft,System.currentTimeMillis());
		try {
			Files.createDirectories(folder);
			var tmp=Files.createTempFile(folder,"pending-",".tmp");
			try {
				try (var out=Files.newOutputStream(tmp)) { Wire.write(copy,out); }
				try {
					Files.move(tmp,path(active),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
				} catch (AtomicMoveNotSupportedException unsupported) {
					Files.move(tmp,path(active),StandardCopyOption.REPLACE_EXISTING);
				}
				copies.put(active,copy);
			} finally {
				Files.deleteIfExists(tmp);
			}
		} catch (IOException | RuntimeException bad) {
			failed("本地备份失败，请手动保存",bad);
		}
	}

	void saved() {
		if (active!=null) delete(active);
		active=null;
	}

	void delete(UUID slot) {
		try {
			Files.deleteIfExists(path(slot));
			copies.remove(slot);
		} catch (IOException | RuntimeException bad) {
			failed("清理本地草稿失败",bad);
		}
	}

	private void failed(String message,Exception bad) {
		Zongheng.LOGGER.warn(message,bad);
		warn.accept(message);
	}
}
