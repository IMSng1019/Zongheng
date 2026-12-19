package zongheng.modid.client;

import zongheng.modid.Wire;
import zongheng.modid.Zongheng;

import java.io.IOException;
import java.nio.file.*;
import java.util.function.Consumer;

/** Nine local camera slots, scoped the same way as recovery drafts. Never sent to a server. */
final class ViewBookmarks {
	record Bookmark(String name, MapCamera.State camera, Clip.State clip) {}
	private final Path file;
	private final Consumer<String> warn;
	private final Bookmark[] slots=new Bookmark[9];

	ViewBookmarks(Path file,Consumer<String> warn) {
		this.file=file;
		this.warn=warn;
		if (file==null || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return;
		try (var in=Files.newInputStream(file)) {
			var data=Wire.read(in,Bookmark[].class,65536);
			for (int i=0;i<Math.min(slots.length,data.length);i++) {
				var b=data[i];
				if (b!=null && b.name()!=null && b.camera()!=null && b.clip()!=null) slots[i]=b;
			}
		} catch (IOException | RuntimeException error) {
			Zongheng.LOGGER.warn("读取视角书签失败",error);
			warn.accept("视角书签读取失败");
		}
	}

	Bookmark get(int slot) { return slots[slot]; }

	void save(int slot,String name,MapCamera cam,Clip clip) {
		cam.finishTransition();
		String title=name.strip();
		if (title.isEmpty()) title="视角 "+(slot+1);
		slots[slot]=new Bookmark(title,cam.snapshot(),clip.snapshot());
		write();
	}

	void remove(int slot) {
		slots[slot]=null;
		write();
	}

	void rename(int slot,String name) {
		var old=slots[slot];
		if (old==null || name.isBlank()) throw new IllegalArgumentException("请填写书签名");
		slots[slot]=new Bookmark(name.strip(),old.camera(),old.clip());
		write();
	}

	private void write() {
		if (file==null) { warn.accept("未识别服务器，书签只在本次会话可用"); return; }
		try {
			Files.createDirectories(file.getParent());
			Path temp=Files.createTempFile(file.getParent(),"views-",".tmp");
			try {
				try (var out=Files.newOutputStream(temp)) { Wire.write(slots,out); }
				try {
					Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
				} catch (AtomicMoveNotSupportedException unsupported) {
					Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);
				}
			} finally {
				Files.deleteIfExists(temp);
			}
		} catch (IOException | RuntimeException error) {
			Zongheng.LOGGER.warn("写入视角书签失败",error);
			warn.accept("书签只在本次会话可用，无法写入本机文件");
		}
	}
}
