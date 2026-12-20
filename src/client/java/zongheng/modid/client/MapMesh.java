package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.Tessellator;
import org.joml.Matrix4f;

import java.util.function.Consumer;

/** Section-local vertex data. Build and release on the render thread. */
final class MapMesh implements AutoCloseable {
	private VertexBuffer buffer;
	private BufferBuilder.TransparentSortingData sorting;

	boolean empty() { return buffer==null; }

	int build(RenderLayer layer,Consumer<BufferBuilder> emit) {
		return build(layer,null,emit);
	}

	int build(RenderLayer layer,VertexSorter sorter,Consumer<BufferBuilder> emit) {
		var builder=Tessellator.getInstance().getBuffer();
		builder.begin(layer.getDrawMode(),layer.getVertexFormat());
		emit.accept(builder);
		if (sorter!=null && !builder.isBatchEmpty()) builder.setSorter(sorter);
		sorting=sorter==null?null:builder.getSortingData();
		var data=builder.endNullable();
		if (data==null) {
			close();
			return 0;
		}
		int bytes=data.getParameters().getVertexBufferSize();
		if (buffer==null) buffer=new VertexBuffer(VertexBuffer.Usage.STATIC);
		upload(data);
		return bytes;
	}

	// Reuse the translucent quad centers. Moving the eye changes only the index order.
	void resort(RenderLayer layer,VertexSorter sorter) {
		if (sorting==null) return;
		var builder=Tessellator.getInstance().getBuffer();
		builder.begin(layer.getDrawMode(),layer.getVertexFormat());
		builder.beginSortedIndexBuffer(sorting);
		builder.setSorter(sorter);
		upload(builder.end());
	}

	private void upload(BufferBuilder.BuiltBuffer data) {
		buffer.bind();
		try {
			buffer.upload(data);
		} finally {
			VertexBuffer.unbind();
		}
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
		sorting=null;
	}
}
