package zongheng.modid.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.Collection;

final class MapCamera {
	double x, y, z, zoom = 3;
	boolean orbit;
	private double yaw = .68, pitch = .6;
	private double ca=1, sa, cb, sb=1;
	private int cx, cy, w, h;

	// Immutable key for visibility and depth sorting. Panning or changing layer invalidates the cache.
	record View(double x, double y, double z, double zoom, double sa, double ca, double sb,
			int w, int h, int clip, boolean clearance) {}

	View view(int clip, boolean clearance) {
		return new View(x,y,z,zoom,sa,ca,sb,w,h,clip,clearance);
	}

	View view(int clip) {
		return view(clip,false);
	}

	void layout(int width, int height) {
		w = width;
		h = height;
		cx = w / 2;
		cy = ToolScreen.HEADER + h / 2;
		ca = orbit ? Math.cos(yaw) : 1;
		sa = orbit ? Math.sin(yaw) : 0;
		cb = orbit ? Math.cos(pitch) : 0;
		sb = orbit ? Math.sin(pitch) : 1;
	}

	void focus(BlockPos pos) {
		x = pos.getX();
		y = pos.getY();
		z = pos.getZ();
	}

	void fit(Collection<BlockPos> pts) {
		if (pts.isEmpty()) return;
		int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
		int maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
		for (var p : pts) {
			minX = Math.min(minX, p.getX());
			minY = Math.min(minY, p.getY());
			minZ = Math.min(minZ, p.getZ());
			maxX = Math.max(maxX, p.getX());
			maxY = Math.max(maxY, p.getY());
			maxZ = Math.max(maxZ, p.getZ());
		}
		x = (minX + maxX) * .5;
		y = (minY + maxY) * .5;
		z = (minZ + maxZ) * .5;
		double dx = maxX - minX + 3, dy = maxY - minY + 3, dz = maxZ - minZ + 3;
		zoom = MathHelper.clamp(Math.min((w - 32) / (Math.abs(ca) * dx + Math.abs(sa) * dz),
			(h - 58) / (sb * (Math.abs(sa) * dx + Math.abs(ca) * dz) + cb * dy)), .000001, 22);
	}

	void rotate(double dx, double dy) {
		yaw += dx * .012;
		pitch = MathHelper.clamp(pitch + dy * .009, .15, 1.55);
		layout(w, h);
	}

	void pan(double dx, double dy) {
		x -= (ca * dx + sa * dy / sb) / zoom;
		z -= (ca * dy / sb - sa * dx) / zoom;
	}

	void wheel(double mx, double my, double ticks) {
		pan(cx - mx, cy - my);
		zoom = MathHelper.clamp(zoom * Math.pow(1.22, ticks), .000001, 64);
		pan(mx - cx, my - cy);
	}

	double sx(double u, double v) {
		return cx + zoom * ((u - x) * ca - (v - z) * sa);
	}

	double sy(double u, double altitude, double v) {
		return cy + zoom * (((u - x) * sa + (v - z) * ca) * sb - (altitude - y) * cb);
	}

	int px(BlockPos p) {
		return (int) Math.round(sx(p.getX(), p.getZ()));
	}

	int py(BlockPos p) {
		return (int) Math.round(sy(p.getX(), p.getY(), p.getZ()));
	}

	double depth(BlockPos p) {
		return cb * ((p.getX() - x) * sa + (p.getZ() - z) * ca) + sb * (p.getY() - y);
	}

	double pixelsPerHeight() {
		return cb<.18 ? 4 : Math.max(.25,zoom*cb);
	}

	// Invert the orthonormal camera basis. BlockPos centers correspond to p + 0.5 in block shapes.
	Vec3d ray(double mx,double my,double depth) {
		double u=(mx-cx)/zoom, v=(my-cy)/zoom;
		return new Vec3d(x+.5+ca*u+sa*(sb*v+cb*depth),y+.5-cb*v+sb*depth,z+.5-sa*u+ca*(sb*v+cb*depth));
	}

	boolean section(BlockPos p,double mx,double my,double rx,double ry) {
		double margin=10*zoom;
		return Math.abs(sx(p.getX()+7.5,p.getZ()+7.5)-mx)<=rx+margin*(Math.abs(ca)+Math.abs(sa))
			&& Math.abs(sy(p.getX()+7.5,p.getY()+7.5,p.getZ()+7.5)-my)<=ry+margin*(cb+sb*(Math.abs(sa)+Math.abs(ca)));
	}

	BlockPos ground(double mouseX, double mouseY, int layer) {
		double u = (mouseX - cx) / zoom;
		double v = ((mouseY - cy) / zoom + cb * (layer - y)) / sb;
		return new BlockPos((int) Math.round(x + ca * u + sa * v), layer, (int) Math.round(z + ca * v - sa * u));
	}

	boolean inside(double px, double py) {
		return px >= 0 && px < w && py >= ToolScreen.HEADER && py < ToolScreen.HEADER + h;
	}

	void grid(DrawContext g) {
		int step = 16;
		while (step * zoom < 28 && step < 16777216) step *= 2;
		if (zoom > 20) step = 2;
		int n = (int) Math.min(200, Math.ceil((w + h) / (zoom * step * sb)) + 1);
		double ox = Math.floor(x / step) * step, oz = Math.floor(z / step) * step;
		double r = (double) n * step;
		for (int i = -n; i <= n; i++) {
			double u = ox + i * (double) step, v = oz + i * (double) step;
			line(g, sx(u, oz - r), sy(u, y, oz - r), sx(u, oz + r), sy(u, y, oz + r), .7, 0x6643636b);
			line(g, sx(ox - r, v), sy(ox - r, y, v), sx(ox + r, v), sy(ox + r, y, v), .7, 0x6643636b);
		}
	}

	// One affine transform for native block models. Compress the depth into the GUI's clip range.
	void modelTransform(DrawContext g, BlockPos pos) {
		var matrix = g.getMatrices();
		matrix.translate(sx(pos.getX(), pos.getZ()), sy(pos.getX(), pos.getY(), pos.getZ()),
			140 + depth(pos) * .08);
		matrix.scale((float) zoom, (float) -zoom, .08f);
		matrix.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_X.rotation((float) (orbit ? pitch : Math.PI / 2)));
		matrix.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_Y.rotation((float) (orbit ? -yaw : 0)));
		matrix.translate(-.5, -.5, -.5);
	}

	void tile(DrawContext g, BlockPos p, int stride, int color) {
		double u = sx(p.getX(), p.getZ()), v = sy(p.getX(), p.getY(), p.getZ());
		double a = stride * zoom * .5 * ca, b = stride * zoom * .5 * sa;
		double dx = a - b, dy = sb * (a + b), ex = a + b, ey = sb * (b - a);
		quad(g, u + dx, v + dy, u + ex, v + ey, u - dx, v - dy, u - ex, v - ey, color);
	}

	void voxel(DrawContext g, BlockPos p, int color) {
		double u = sx(p.getX(), p.getZ()), v = sy(p.getX(), p.getY(), p.getZ());
		if (zoom < 3 || !orbit) {
			double d = Math.max(.6, zoom * .5);
			g.fill((int) Math.round(u - d), (int) Math.round(v - d), (int) Math.round(u + d), (int) Math.round(v + d), color);
			return;
		}
		double a = zoom * .48 * ca, b = zoom * .48 * sa, c = zoom * .48 * cb;
		double dx = a - b, dy = sb * (a + b), ex = a + b, ey = sb * (b - a);
		if (ca > 0) face(g, u + dx, v + dy, u - ex, v - ey, c, shade(color, .72));
		else face(g, u - dx, v - dy, u + ex, v + ey, c, shade(color, .72));
		if (sa > 0) face(g, u + ex, v + ey, u + dx, v + dy, c, shade(color, .5));
		else face(g, u - ex, v - ey, u - dx, v - dy, c, shade(color, .5));
		quad(g, u + dx, v + dy - c, u + ex, v + ey - c, u - dx, v - dy - c, u - ex, v - ey - c, color);
	}

	private int shade(int color, double ratio) {
		return color & 0xff000000 | (int) ((color >> 16 & 255) * ratio) << 16
			| (int) ((color >> 8 & 255) * ratio) << 8 | (int) ((color & 255) * ratio);
	}

	private void face(DrawContext g, double ax, double ay, double bx, double by, double c, int color) {
		quad(g, ax, ay - c, bx, by - c, bx, by + c, ax, ay + c, color);
	}

	void line(DrawContext g, BlockPos a, BlockPos b, double width, int color) {
		line(g, px(a), py(a), px(b), py(b), width, color);
	}

	void line(DrawContext g, double x, double y, double u, double v, double width, int color) {
		double d = Math.hypot(u - x, v - y);
		if (d <= .01) return;
		double dx = (v - y) * width * .5 / d, dy = (x - u) * width * .5 / d;
		quad(g, x - dx, y - dy, u - dx, v - dy, u + dx, v + dy, x + dx, y + dy, color);
	}

	private void quad(DrawContext g, double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy, int color) {
		Matrix4f m = g.getMatrices().peek().getPositionMatrix();
		VertexConsumer v = g.getVertexConsumers().getBuffer(RenderLayer.getGui());
		v.vertex(m, (float) ax, (float) ay, 0).color(color).next();
		v.vertex(m, (float) bx, (float) by, 0).color(color).next();
		v.vertex(m, (float) cx, (float) cy, 0).color(color).next();
		v.vertex(m, (float) dx, (float) dy, 0).color(color).next();
	}
}
