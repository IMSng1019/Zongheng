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

	double axisX(boolean alongX) { return alongX?ca:-sa; }
	double axisY(boolean alongX) { return (alongX?sa:ca)*sb; }

	BlockPos planarOffset(double dx,double dy) {
		return new BlockPos((int)Math.round((ca*dx+sa*dy/sb)/zoom),0,(int)Math.round((ca*dy/sb-sa*dx)/zoom));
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

	boolean blockScale() {
		return zoom >= 5;
	}

	int facingX() { return sa>0 ? 1 : -1; }
	int facingZ() { return ca>0 ? 1 : -1; }

	int surfaceStride() {
		if (blockScale()) return 1;
		return Math.max(1, (int)Math.ceil(Math.max(w, h / sb) / (112 * zoom)));
	}

	int surfaceRadius(boolean alongX, int stride) {
		double extent = alongX ? Math.abs(ca)*w + Math.abs(sa)*h/sb : Math.abs(sa)*w + Math.abs(ca)*h/sb;
		// Allow for elevated terrain in orbit, but never walk arbitrarily far outside the loaded area.
		return Math.min(192, (int)Math.ceil((extent / (2*zoom) + (orbit ? 16 : 0)) / stride) + 1);
	}

	int gridStep() {
		if (blockScale()) return 1;
		if (zoom >= 1.5) return 4;
		int step = 16;
		while (step * zoom < 24 && step < (1 << 25)) step *= 2;
		return step;
	}

	// Integer coordinates are block centers. Draw the grid on the very plane used by ground().
	void grid(DrawContext g, int layer) {
		int step = gridStep();
		double center = cb * (layer - y) / sb;
		double ox = Math.floor((x + sa * center) / step) * step;
		double oz = Math.floor((z + ca * center) / step) * step;
		int n = (int)Math.ceil(Math.hypot(w, h / sb) / (2 * zoom * step)) + 2;
		double r = (double)n * step;
		double width = orbit ? .75 : 1;
		for (int i = -n; i <= n; i++) {
			double u = ox + i * (double)step - .5, v = oz + i * (double)step - .5;
			line(g, sx(u, oz-r), sy(u, layer, oz-r), sx(u, oz+r), sy(u, layer, oz+r), width, gridColor(u));
			line(g, sx(ox-r, v), sy(ox-r, layer, v), sx(ox+r, v), sy(ox+r, layer, v), width, gridColor(v));
		}
	}

	private int gridColor(double edge) {
		long block = (long)(edge + .5);
		if (block % 16 == 0) return 0x6483a6aa;
		if (block % 4 == 0) return 0x3683a6aa;
		return orbit && zoom*sb < 5 ? 0x1383a6aa : 0x2083a6aa;
	}

	// Local mesh coordinates keep the fractional part even at the world border.
	Matrix4f transform(Matrix4f matrix,BlockPos origin,boolean flat) {
		return matrix.translate((float)sx(origin.getX(),origin.getZ()),(float)sy(origin.getX(),origin.getY(),origin.getZ()),
				flat?0:(float)(140+depth(origin)*.08))
			.scale((float)zoom,(float)-zoom,flat?0:.08f)
			.rotateX((float)(orbit?pitch:Math.PI/2)).rotateY((float)(orbit?-yaw:0))
			.translate(-.5f,-.5f,-.5f);
	}

	void tile(DrawContext g, double x, double y, double z, double size, int color) {
		double u = sx(x, z), v = sy(x, y, z);
		double a = size * zoom * .5 * ca, b = size * zoom * .5 * sa;
		double dx = a - b, dy = sb * (a + b), ex = a + b, ey = sb * (b - a);
		quad(g, u + dx, v + dy, u + ex, v + ey, u - dx, v - dy, u - ex, v - ey, color);
	}

	void cursor(DrawContext g, BlockPos p, int color) {
		tile(g, p.getX(), p.getY(), p.getZ(), 1, (color & 0xffffff) | 0x38000000);
		frame(g, p, p, false, color);
	}

	void frame(DrawContext g, BlockPos a, BlockPos b, boolean volume, int color) {
		double x0 = Math.min(a.getX(), b.getX()) - .5, x1 = Math.max(a.getX(), b.getX()) + .5;
		double z0 = Math.min(a.getZ(), b.getZ()) - .5, z1 = Math.max(a.getZ(), b.getZ()) + .5;
		double y0 = volume ? Math.min(a.getY(), b.getY()) - .5 : a.getY();
		double y1 = volume ? Math.max(a.getY(), b.getY()) + .5 : a.getY();
		boolean tall = orbit && volume;
		for (int i = 0; i < (tall ? 8 : 4); i++) {
			double x = (i & 1) == 0 ? x0 : x1;
			double z = (i & 2) == 0 ? z0 : z1;
			double y = i < 4 ? y0 : y1;
			double u = sx(x,z), v = sy(x,y,z);
			if ((i & 1) == 0) line(g, u,v, sx(x1,z),sy(x1,y,z), 1, color);
			if ((i & 2) == 0) line(g, u,v, sx(x,z1),sy(x,y,z1), 1, color);
			if (tall && i < 4) line(g, u,v, u,sy(x,y1,z), 1, color);
		}
	}

	void voxel(DrawContext g, BlockPos p, int color) {
		if (!blockScale() && (zoom<3 || !orbit)) {
			double u=sx(p.getX(),p.getZ()),v=sy(p.getX(),p.getY(),p.getZ());
			double d=Math.max(.6,zoom*.5);
			g.fill((int)Math.round(u-d),(int)Math.round(v-d),(int)Math.round(u+d),(int)Math.round(v+d),color);
			return;
		}
		voxel(g.getVertexConsumers().getBuffer(RenderLayer.getGui()),g.getMatrices().peek().getPositionMatrix(),p,color);
	}

	void voxel(VertexConsumer out,Matrix4f matrix,BlockPos p,int color) {
		double u = sx(p.getX(), p.getZ()), v = sy(p.getX(), p.getY(), p.getZ());
		// A narrow seam keeps adjacent cells legible even when they have identical status.
		double half = blockScale() ? zoom * .5 - (orbit ? .32 : .5) : zoom * .48;
		if (!orbit) {
			quad(out,matrix, u+half, v+half, u+half, v-half, u-half, v-half, u-half, v+half, color);
			return;
		}
		double a = half * ca, b = half * sa, c = half * cb;
		double dx = a - b, dy = sb * (a + b), ex = a + b, ey = sb * (b - a);
		if (ca > 0) face(out,matrix, u + dx, v + dy, u - ex, v - ey, c, shade(color, .72));
		else face(out,matrix, u - dx, v - dy, u + ex, v + ey, c, shade(color, .72));
		if (sa > 0) face(out,matrix, u + ex, v + ey, u + dx, v + dy, c, shade(color, .5));
		else face(out,matrix, u - ex, v - ey, u - dx, v - dy, c, shade(color, .5));
		quad(out,matrix, u + dx, v + dy - c, u + ex, v + ey - c, u - dx, v - dy - c, u - ex, v - ey - c, color);
	}

	private int shade(int color, double ratio) {
		return color & 0xff000000 | (int) ((color >> 16 & 255) * ratio) << 16
			| (int) ((color >> 8 & 255) * ratio) << 8 | (int) ((color & 255) * ratio);
	}

	private void face(VertexConsumer out,Matrix4f matrix,double ax,double ay,double bx,double by,double c,int color) {
		quad(out,matrix, ax, ay - c, bx, by - c, bx, by + c, ax, ay + c, color);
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
		quad(g.getVertexConsumers().getBuffer(RenderLayer.getGui()),g.getMatrices().peek().getPositionMatrix(),ax,ay,bx,by,cx,cy,dx,dy,color);
	}

	private void quad(VertexConsumer v,Matrix4f m,double ax,double ay,double bx,double by,double cx,double cy,double dx,double dy,int color) {
		v.vertex(m, (float) ax, (float) ay, 0).color(color).next();
		v.vertex(m, (float) bx, (float) by, 0).color(color).next();
		v.vertex(m, (float) cx, (float) cy, 0).color(color).next();
		v.vertex(m, (float) dx, (float) dy, 0).color(color).next();
	}
}
