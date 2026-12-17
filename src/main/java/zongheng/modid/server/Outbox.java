package zongheng.modid.server;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import zongheng.modid.Model.*;
import zongheng.modid.Wire;
import zongheng.modid.Zongheng;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Reserve arrival order on the server thread, then encode immutable snapshots off-thread. */
final class Outbox implements AutoCloseable {
	static final class Delivery {
		byte[] bytes;
		boolean op;
	}

	private final Map<ServerPlayerEntity,Queue<Delivery>> queues=new IdentityHashMap<>();
	private final ExecutorService encoder=Executors.newSingleThreadExecutor();
	private final MinecraftServer server;

	Outbox(MinecraftServer server) { this.server=server; }

	boolean reserve(ServerPlayerEntity actor,Delivery delivery) {
		if (actor.networkHandler==null) return true;
		var queue=queues.computeIfAbsent(actor,k->new ArrayDeque<>());
		if (queue.size()>=4) return false;
		return queue.add(delivery);
	}

	void encode(ServerPlayerEntity actor,Delivery delivery,boolean op,Request request,Supplier<Reply> snapshot) {
		if (encoder.isShutdown()) return;
		delivery.op=op;
		CompletableFuture.supplyAsync(()->{
			try {
				return Wire.compress(snapshot.get());
			} catch (RuntimeException ex) {
				Zongheng.LOGGER.warn("读取或编码工程回复失败",ex);
				return Wire.compress(new Reply(request.action(),"历史版本或工程数据读取失败，请检查服务端日志",
					op,List.of(),List.of(),null,Map.of(),Map.of(),List.of(),request.sequence()));
			}
		},encoder).thenAcceptAsync(bytes->{
			delivery.bytes=bytes;
			var queue=queues.get(actor);
			if (queue==null) return;
			if (actor.isDisconnected() || !ServerPlayNetworking.canSend(actor,Wire.ID)) {
				queues.remove(actor);
				return;
			}
			while (!queue.isEmpty() && queue.peek().bytes!=null) {
				var ready=queue.remove();
				if (!ready.op || actor.hasPermissionLevel(2))
					Wire.sendBytes(ready.bytes,buf->ServerPlayNetworking.send(actor,Wire.ID,buf));
			}
			if (queue.isEmpty()) queues.remove(actor);
		},server);
	}

	@Override public void close() {
		queues.clear();
		encoder.shutdownNow();
	}
}
