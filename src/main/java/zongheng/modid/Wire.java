package zongheng.modid;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.block.BlockState;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.*;

public final class Wire {
	public static final Identifier ID = Zongheng.id("works_v6");
	private static final int CHUNK = 30000;
	private static final Map<String,BlockState> STATES = new ConcurrentHashMap<>();
	private static final Map<BlockState,String> ENCODED = new ConcurrentHashMap<>();
	public static final Gson JSON = new GsonBuilder().disableHtmlEscaping()
		.registerTypeAdapter(BlockPos.class, new TypeAdapter<BlockPos>() {
			public void write(JsonWriter out, BlockPos p) throws IOException {
				long packed=p.asLong();
				if (!BlockPos.fromLong(packed).equals(p)) throw new IllegalArgumentException("坐标超出范围 "+p.toShortString());
				out.value(packed);
			}
			public BlockPos read(JsonReader in) throws IOException { return BlockPos.fromLong(in.nextLong()); }
		}.nullSafe())
		.registerTypeAdapter(byte[].class, new TypeAdapter<byte[]>() {
			public void write(JsonWriter out, byte[] b) throws IOException { out.value(Base64.getEncoder().encodeToString(b)); }
			public byte[] read(JsonReader in) throws IOException { return Base64.getDecoder().decode(in.nextString()); }
		}.nullSafe())
		.registerTypeAdapter(BlockState.class, new TypeAdapter<BlockState>() {
			public void write(JsonWriter out, BlockState s) throws IOException {
				out.value(ENCODED.computeIfAbsent(s, Wire::encode));
			}
			public BlockState read(JsonReader in) throws IOException {
				return STATES.computeIfAbsent(in.nextString(), Wire::decode);
			}
		}).create();

	private static <T extends Comparable<T>> String value(BlockState state, Property<T> p) {
		return p.name(state.get(p));
	}

	private static String encode(BlockState state) {
		StringBuilder s = new StringBuilder(Registries.BLOCK.getId(state.getBlock()).toString());
		for (var p : state.getProperties()) s.append('|').append(p.getName()).append('=').append(value(state,p));
		return s.toString();
	}

	private static <T extends Comparable<T>> BlockState with(BlockState s, Property<T> p, String val) {
		return s.with(p,p.parse(val).orElseThrow());
	}

	private static BlockState decode(String raw) {
		String[] fields = raw.split("\\|");
		var block = Registries.BLOCK.getOrEmpty(new Identifier(fields[0])).orElseThrow();
		BlockState state = block.getDefaultState();
		for (int i=1; i<fields.length; i++) {
			var pair = fields[i].split("=");
			state = with(state,block.getStateManager().getProperty(pair[0]),pair[1]);
		}
		return state;
	}

	public static void write(Object value, OutputStream dest) throws IOException {
		try (Writer writer = new OutputStreamWriter(new GZIPOutputStream(dest), StandardCharsets.UTF_8)) {
			JSON.toJson(value,writer);
		}
	}

	public static <T> T read(InputStream src, Class<T> type, int limit) throws IOException {
		try (var zip = new GZIPInputStream(src);
				var reader = new InputStreamReader(new FilterInputStream(zip) {
					int left = limit;
					public int read(byte[] b, int off, int len) throws IOException {
						int n = super.read(b,off,len);
						if (n>0 && (left-=n)<0) throw new IOException("解压超限");
						return n;
					}
				},StandardCharsets.UTF_8)) {
			return Objects.requireNonNull(JSON.fromJson(reader,type));
		}
	}

	public static byte[] compress(Object message) {
		ByteArrayOutputStream data = new ByteArrayOutputStream();
		try { write(message,data); } catch (IOException e) { throw new UncheckedIOException(e); }
		return data.toByteArray();
	}

	public static void send(Object message, Consumer<PacketByteBuf> sender) {
		sendBytes(compress(message),sender);
	}

	public static void sendBytes(byte[] bytes, Consumer<PacketByteBuf> sender) {
		for (int i=0; i<bytes.length; i+=CHUNK) {
			var buf = PacketByteBufs.create();
			buf.writeInt(i).writeInt(bytes.length).writeBytes(bytes,i,Math.min(CHUNK,bytes.length-i));
			sender.accept(buf);
		}
	}

	public static final class Inbox {
		private final ByteArrayOutputStream data = new ByteArrayOutputStream();
		private int size;
		public synchronized <T> void receive(PacketByteBuf buf, Class<T> type, Consumer<T> done) {
			boolean request = type == Model.Request.class;
			try {
				int offset = buf.readInt(), length = buf.readInt();
				if (offset==0) { data.reset(); size=length; }
				if (length!=size || size<=0 || size>(request?4:24)*1024*1024 || offset!=data.size()
						|| buf.readableBytes()!=Math.min(CHUNK,size-offset)) throw new IOException("无效分包");
				buf.readBytes(data,buf.readableBytes());
				if (data.size()==size) {
					var src = new ByteArrayInputStream(data.toByteArray());
					data.reset();
					done.accept(read(src,type,(request?5:160)*1024*1024));
				}
			} catch (IOException | RuntimeException | StackOverflowError bad) {
				data.reset();
				throw new IllegalArgumentException("纵横数据包损坏或超限",bad);
			}
		}
	}
}
