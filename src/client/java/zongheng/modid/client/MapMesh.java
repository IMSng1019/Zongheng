package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.Tessellator;
import org.joml.Matrix4f;

import java.util.function.Consumer;

/** Owned by the open screen. Build only between flushed GUI batches, on the render thread. */
final class MapMesh implements AutoCloseable {
	private VertexBuffer buffer;

	boolean empty() { return buffer==null; }

	int build(RenderLayer layer,Consumer<BufferBuilder> emit) {
		var builder=Tessellator.getInstance().getBuffer();
		builder.begin(layer.getDrawMode(),layer.getVertexFormat());
		emit.accept(builder);
		var data=builder.endNullable();
		if (data==null) {
			close();
			return 0;
		}
		int bytes=data.getParameters().getVertexBufferSize();
		if (buffer==null) buffer=new VertexBuffer(VertexBuffer.Usage.STATIC);
		buffer.bind();
		try {
			buffer.upload(data);
		} finally {
			VertexBuffer.unbind();
		}
		return bytes;
	}

	static Matrix4f pose(DrawContext g) {
		return new Matrix4f(RenderSystem.getModelViewMatrix()).mul(g.getMatrices().peek().getPositionMatrix());
	}

	void draw(Matrix4f pose) {
		if (buffer==null) return;
		buffer.bind();
		buffer.draw(pose,RenderSystem.getProjectionMatrix(),RenderSystem.getShader());
	}

	static void batch(RenderLayer layer,Runnable draw) {
		layer.startDrawing();
		try {
			draw.run();
		} finally {
			VertexBuffer.unbind();
			layer.endDrawing();
		}
	}

	@Override public void close() {
		if (buffer!=null) buffer.close();
		buffer=null;
	}
}
