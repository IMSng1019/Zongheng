package zongheng.modid.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.Collection;

final class MapCamera {
	static final int SURFACE_RADIUS=192;
	static final int DEFAULT_DETAIL=3, MAX_DETAIL=8;
	private static final double UP=Math.PI/2;
	private static final double MIN_ZOOM=.000001;
	private static final double NEAR=.04;
	private static final long TRANSITION_NANOS=150_000_000L;
	double x, y, z, zoom = 3;
	int detailDistance=DEFAULT_DETAIL;
	boolean orbit, perspective;
	private boolean projected;
	private double focal=256;
	private double yaw = .68, pitch = .6;
	private double ca=1, sa, cb, sb=1;
	private int left, top=ToolScreen.HEADER, cx, cy, w, h;
	int slot;
	int top() { return top; }
	private BlockPos pivot;
	private record Transition(double fromYaw,double fromPitch,double yaw,double pitch,long start) {}
	private Transition transition;
	record State(double x,double y,double z,double zoom,double yaw,double pitch,boolean orbit,
			boolean perspective,BlockPos pivot) {}

	State snapshot() {
		return new State(x,y,z,zoom,yaw,pitch,orbit,perspective,pivot);
	}

	void restore(State state) {
		transition=null;
		x=state.x; y=state.y; z=state.z;
		zoom=MathHelper.clamp(state.zoom,MIN_ZOOM,64);
		yaw=state.yaw;
		pitch=MathHelper.clamp(state.pitch,-UP,UP);
		orbit=state.orbit;
		perspective=state.perspective;
		pivot=null;
		basis();
		pivot=state.pivot;
	}

	double yaw() { return orbit?yaw:0; }
	double pitch() { return orbit?pitch:UP; }
	boolean side() { return Math.abs(sb)<.05; }
	int left() { return left; }
	int width() { return w; }
	int height() { return h; }
	BlockPos pivot() { return pivot; }
	void pin(BlockPos p) { pivot=p.toImmutable(); }
	void unpin() { pivot=null; }
	boolean perspective() { return orbit && perspective; }

	void projection(boolean enabled) {
		perspective=enabled;
		basis();
	}

	// Immutable key for visibility and depth sorting. Panning or changing layer invalidates the cache.
	record View(double x, double y, double z, double zoom, double sa, double ca, double sb,
			boolean orbit,boolean perspective,int left,int top,int w,int h,int clip,boolean clearance,int detailDistance) {}

	View view(int clip, boolean clearance) {
		return new View(x,y,z,zoom,sa,ca,sb,orbit,perspective(),left,top,w,h,clip,clearance,detailDistance);
	}

	View view(int clip) {
		return view(clip,false);
	}

	void layout(int width, int height) {
		layout(0,width,height);
	}

	void layout(int left,int width,int height) {
		slot=left==0?0:1;
		layout(left,ToolScreen.HEADER,width,height);
	}

	void layout(int left,int top,int width,int height) {
		this.left=left;
		this.top=top;
		w = Math.max(1,width);
		h = Math.max(1,height);
		cx = left + w / 2;
		cy = top + h / 2;
		if (!orbit) transition=null;
		if (transition!=null) {
			var t=transition;
			double a=Math.min(1,(System.nanoTime()-t.start)/(double)TRANSITION_NANOS);
			a=a*a*(3-2*a);
			yaw=t.fromYaw+(t.yaw-t.fromYaw)*a;
			pitch=t.fromPitch+(t.pitch-t.fromPitch)*a;
			if (a>=1) transition=null;
		}
		basis();
	}

	private static double exact(double v) { return Math.abs(v)<1e-12?0:v; }

	// The camera's target and the fixed world pivot are independent. Rotate the target
	// around the pivot with the basis so its entire camera-space position stays constant.
	private void basis() {
		// Orbit can also change via the 2D button or by splitting a viewport. A
		// pivot away from the focal plane must not jump when perspective changes.
		double next=Math.max(256,Math.hypot(w,h)*.85);
		if (pivot!=null && (projected!=perspective() || projected && next!=focal)) {
			double d=depth(pivot);
			double delta=projected?1-1/Math.max(NEAR,1-d*zoom/focal):0;
			shift(right(pivot)*delta,down(pivot)*delta,d);
		}
		focal=next;
		projected=perspective();
		double a=exact(Math.cos(yaw())),b=exact(Math.sin(yaw()));
		double c=exact(Math.cos(pitch())),d=exact(Math.sin(pitch()));
		if (ca==a && sa==b && cb==c && sb==d) return;
		double u=0,v=0,r=0;
		if (pivot!=null) {
			u=right(pivot); v=down(pivot); r=depth(pivot);
		}
		ca=a; sa=b; cb=c; sb=d;
		if (pivot!=null) {
			x=pivot.getX(); y=pivot.getY(); z=pivot.getZ();
			shift(-u,-v,-r);
		}
	}

	void align(int axis,int sign) {
		double from=yaw(),elevation=pitch();
		double target=switch(axis) {
			case 0 -> sign<0?-UP:UP;
			case 1 -> 0;
			case 2 -> sign<0?Math.PI:0;
			default -> throw new IllegalArgumentException("无效视图方向");
		};
		target=from+Math.IEEEremainder(target-from,2*Math.PI);
		orbit=true;
		yaw=from;
		pitch=elevation;
		transition=new Transition(from,elevation,target,axis==1?(sign<0?-UP:UP):0,System.nanoTime());
	}

	void finishTransition() {
		if (transition!=null) {
			yaw=transition.yaw;
			pitch=transition.pitch;
			transition=null;
			basis();
		}
	}

	void focus(BlockPos pos) {
		unpin();
		x = pos.getX();
		y = pos.getY();
		z = pos.getZ();
	}

	void fit(Collection<BlockPos> pts) {
		if (pts.isEmpty()) return;
		finishTransition();
		unpin();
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
		double across=Math.abs(ca)*dx+Math.abs(sa)*dz;
		double along=Math.abs(sa)*dx+Math.abs(ca)*dz;
		double size=Math.max(across/Math.max(16,w-32),(Math.abs(sb)*along+cb*dy)/Math.max(16,h-58));
		if (perspective()) size+=(cb*along+Math.abs(sb)*dy)/(2*focal);
		zoom=MathHelper.clamp(1/size,MIN_ZOOM,22);
	}

	void rotate(double dx, double dy) {
		transition=null;
		yaw = Math.IEEEremainder(yaw + dx * .012,Math.PI*2);
		pitch = MathHelper.clamp(pitch + dy * .009,-UP,UP);
		basis();
	}

	private void shift(double du,double dv,double depth) {
		x+=ca*du+sa*(sb*dv+cb*depth);
		y+=sb*depth-cb*dv;
		z+=ca*(sb*dv+cb*depth)-sa*du;
	}

	// Preserve the horizontal working plane for ordinary orthographic pans
	// (the template workshop anchors its grid directly to y). Near a side
	// elevation, pan in the screen plane instead of dividing by sin(pitch).
	private void translateView(double du,double dv,double depth) {
		if (!perspective() && Math.abs(sb)>=.15) {
			x+=ca*du+sa*dv/sb;
			z+=ca*dv/sb-sa*du;
		} else shift(du,dv,depth);
	}

	void pan(double dx, double dy) {
		double scale=pivot==null?zoom:scaleAt(pivot);
		translateView(-dx/scale,-dy/scale,0);
	}

	void wheel(double mx, double my, double ticks) {
		double previous=zoom;
		double d=perspective() && pivot!=null?depth(pivot):0;
		double q=weight(d);
		zoom = MathHelper.clamp(previous * Math.pow(1.22, ticks), MIN_ZOOM, 64);
		double delta=q*(1/previous-1/zoom);
		translateView((mx-cx)*delta,(my-cy)*delta,d*(1-previous/zoom));
	}

	private double invDistance() { return perspective()?zoom/focal:0; }
	private double weight(double depth) { return Math.max(NEAR,1-depth*invDistance()); }
	private double depth(double u,double altitude,double v) {
		return cb*((u-x)*sa+(v-z)*ca)+sb*(altitude-y);
	}
	private double right(BlockPos p) { return (p.getX()-x)*ca-(p.getZ()-z)*sa; }
	private double down(BlockPos p) { return ((p.getX()-x)*sa+(p.getZ()-z)*ca)*sb-(p.getY()-y)*cb; }
	double scaleAt(BlockPos p) { return zoom/weight(depth(p)); }
	boolean visible(BlockPos p) { return depth(p)*invDistance()<=1-NEAR; }
	boolean visibleCell(BlockPos p) {
		// Native blocks are submitted whole. A cube crossing the eye plane
		// would otherwise stretch over the viewport and occlude GUI controls.
		double half=.5*(cb*(Math.abs(sa)+Math.abs(ca))+Math.abs(sb));
		return !perspective() || depth(p)+half<=nearestDepth();
	}

	double sx(double u, double v) {
		return sx(u,y,v);
	}

	double sx(double u,double altitude,double v) {
		return cx + zoom * ((u - x) * ca - (v - z) * sa)/weight(depth(u,altitude,v));
	}

	double sy(double u, double altitude, double v) {
		return cy + zoom * (((u - x) * sa + (v - z) * ca) * sb - (altitude - y) * cb)/weight(depth(u,altitude,v));
	}

	int px(BlockPos p) {
		return pixel(sx(p.getX(),p.getY(),p.getZ()));
	}

	int py(BlockPos p) {
		return pixel(sy(p.getX(),p.getY(),p.getZ()));
	}

	private static int pixel(double coordinate) {
		// Opposite world-border endpoints at high zoom can be billions of
		// pixels apart. Never wrap a distant handle back into this viewport.
		return (int)Math.round(MathHelper.clamp(coordinate,-5e8,5e8));
	}

	double depth(BlockPos p) {
		return depth(p.getX(),p.getY(),p.getZ());
	}

	double segmentFraction(BlockPos a,BlockPos b,double t) {
		if (!perspective() || t<=0 || t>=1) return t;
		double u=t*weight(depth(a));
		return u/(u+(1-t)*weight(depth(b)));
	}

	double pixelsPerHeight() {
		return cb<.18 ? 4 : Math.max(.25,zoom*cb);
	}

	double axisX(boolean alongX) { return alongX?ca:-sa; }
	double axisY(boolean alongX) { return (alongX?sa:ca)*sb; }

	BlockPos planarOffset(double dx,double dy) {
		double dv=side()?0:dy/sb;
		return new BlockPos((int)Math.round((ca*dx+sa*dv)/zoom),0,(int)Math.round((ca*dv-sa*dx)/zoom));
	}

	BlockPos planarOffset(BlockPos target,double dx,double dy) {
		if (!perspective()) return planarOffset(dx,dy);
		double mx=sx(target.getX(),target.getY(),target.getZ())+dx;
		double my=sy(target.getX(),target.getY(),target.getZ())+dy;
		if (canProject(mx,my,target.getY())) return ground(mx,my,target.getY()).subtract(target);
		double du=dx/scaleAt(target);
		return new BlockPos((int)Math.round(ca*du),0,(int)Math.round(-sa*du));
	}

	// Invert the orthonormal camera basis. BlockPos centers correspond to p + 0.5 in block shapes.
	Vec3d ray(double mx,double my,double depth) {
		double q=(1-depth*invDistance())/zoom;
		double u=(mx-cx)*q, v=(my-cy)*q;
		return new Vec3d(x+.5+ca*u+sa*(sb*v+cb*depth),y+.5-cb*v+sb*depth,z+.5-sa*u+ca*(sb*v+cb*depth));
	}

	double nearestDepth() { return perspective()?(1-NEAR)/invDistance():Double.POSITIVE_INFINITY; }

	boolean section(BlockPos p,double mx,double my,double rx,double ry) {
		double a=p.getX()+7.5,b=p.getY()+7.5,c=p.getZ()+7.5;
		double k=Math.abs(ca)+Math.abs(sa);
		// Cross-multiply by homogeneous W before testing the section against the viewport.
		// This stays conservative for sections intersecting the near plane.
		double q=1-depth(a,b,c)*invDistance(),dq=10*(cb*k+Math.abs(sb))*invDistance();
		if (q+dq<NEAR) return false;
		double u=zoom*((a-x)*ca-(c-z)*sa),v=zoom*(((a-x)*sa+(c-z)*ca)*sb-(b-y)*cb);
		return Math.abs(u-(mx-cx)*q)<=rx*(q+dq)+10*zoom*k+Math.abs(mx-cx)*dq
			&& Math.abs(v-(my-cy)*q)<=ry*(q+dq)+10*zoom*(cb+Math.abs(sb)*k)+Math.abs(my-cy)*dq;
	}

	private double groundDepth(double my,int layer) {
		double v=(my-cy)/zoom;
		double denom=sb+cb*v*invDistance();
		if (side() || Math.abs(denom)<.005) return Double.NaN;
		double d=(layer-y+cb*v)/denom;
		return d<=nearestDepth()?d:Double.NaN;
	}

	boolean canProject(double mx,double my,int layer) {
		return Double.isFinite(groundDepth(my,layer));
	}

	BlockPos ground(double mouseX, double mouseY, int layer) {
		double d=groundDepth(mouseY,layer);
		var p=ray(mouseX,mouseY,Double.isFinite(d)?d:0);
		return new BlockPos((int)Math.floor(p.x),layer,(int)Math.floor(p.z));
	}

	// Intersect the pick ray with the fixed block-centre plane for the specified axis.
	BlockPos onPlane(double mx,double my,int axis,int coordinate) {
		var origin=ray(mx,my,0);
		var direction=ray(mx,my,1).subtract(origin);
		double a=axis==0?origin.x:axis==1?origin.y:origin.z;
		double b=axis==0?direction.x:axis==1?direction.y:direction.z;
		if (Math.abs(b)<.005) return null;
		double d=(coordinate+.5-a)/b;
		if (!Double.isFinite(d) || d>nearestDepth()) return null;
		var p=ray(mx,my,d);
		return new BlockPos((int)Math.floor(p.x),(int)Math.floor(p.y),(int)Math.floor(p.z));
	}

	boolean inside(double px, double py) {
		return px >= left && px < left+w && py >= top && py < top+h;
	}

	boolean blockScale() {
		return zoom >= (orbit ? 2.5 : 5);
	}

	// Distant models remain visible without forcing a subpixel editing grid or changing snap tolerances.
	boolean modelScale() {
		return orbit ? zoom>=2.5/detailDistance : blockScale();
	}

	int facingX() { return (int)Math.signum(sa*cb); }
	int facingY() { return (int)Math.signum(sb); }
	int facingZ() { return (int)Math.signum(ca*cb); }

	private double extentHeight() { return h/Math.max(.15,Math.abs(sb)); }

	int surfaceStride() {
		if (blockScale()) return 1;
		return Math.max(1, (int)Math.ceil(Math.max(w,extentHeight()) / (112 * zoom)));
	}

	int surfaceRadius(boolean alongX, int stride) {
		double extent=alongX?Math.abs(ca)*w+Math.abs(sa)*extentHeight():Math.abs(sa)*w+Math.abs(ca)*extentHeight();
		if (perspective()) extent*=2;
		// Allow for elevated terrain in orbit, but never walk arbitrarily far outside the loaded area.
		return Math.min(SURFACE_RADIUS, (int)Math.ceil((extent / (2*zoom) + (orbit ? 16 : 0)) / stride) + 1);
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
		// Perspective division can round the terrain above a coplanar GUI
		// primitive. Reserve distinct depths for terrain, grid and status.
		g.getMatrices().push();
		if (perspective()) g.getMatrices().translate(0,0,1);
		drawGrid(g,layer);
		g.getMatrices().pop();
	}

	private void drawGrid(DrawContext g,int layer) {
		int step = gridStep();
		if (side()) {
			// At a side elevation the horizontal grid collapses. Show the vertical plane instead.
			double across=(x*ca-z*sa);
			double u0=Math.floor(across/step)*step;
			double h0=Math.floor(y/step)*step;
			int n=(int)Math.ceil(Math.max(w,h)/(2*zoom*step))+2;
			for (int i=-n;i<=n;i++) {
				double u=u0+i*(double)step-.5,b=h0+i*(double)step-.5;
				double px=cx+zoom*(u-across),py=sy(x,b,z);
				line(g,px,top,px,top+h,.75,gridColor(u));
				line(g,left,py,left+w,py,.75,gridColor(b));
			}
			return;
		}
		double center = cb * (layer - y) / sb;
		double ox = Math.floor((x + sa * center) / step) * step;
		double oz = Math.floor((z + ca * center) / step) * step;
		double extent=Math.hypot(w,h/sb)*(perspective()?1.8:1);
		int n=Math.min(600,(int)Math.ceil(extent/(2*zoom*step))+2);
		double r = (double)n * step;
		double width = orbit ? .75 : 1;
		for (int i = -n; i <= n; i++) {
			double u = ox + i * (double)step - .5, v = oz + i * (double)step - .5;
			worldLine(g,u,layer,oz-r,u,layer,oz+r,width,gridColor(u));
			worldLine(g,ox-r,layer,v,ox+r,layer,v,width,gridColor(v));
		}
	}

	private int gridColor(double edge) {
		long block = (long)(edge + .5);
		if (block % 16 == 0) return 0x6483a6aa;
		if (block % 4 == 0) return 0x3683a6aa;
		return orbit && zoom*Math.abs(sb)<5?0x1383a6aa:0x2083a6aa;
	}

	// Local mesh coordinates keep the fractional part even at the world border.
	Matrix4f transform(Matrix4f matrix,BlockPos origin,boolean flat) {
		if (perspective()) return modelPosition(project(matrix,flat),origin);
		return matrix.translate((float)sx(origin.getX(),origin.getZ()),(float)sy(origin.getX(),origin.getY(),origin.getZ()),
				flat?0:(float)(140+depth(origin)*.08))
			.scale((float)zoom,(float)-zoom,flat?0:.08f)
			.rotateX((float)pitch()).rotateY((float)-yaw())
			.translate(-.5f,-.5f,-.5f);
	}

	// W = 1 - depth/distance. Keep the depth of models between the terrain and GUI controls.
	private Matrix4f project(Matrix4f matrix,boolean flat) {
		float inverse=(float)invDistance();
		return matrix.translate(cx,cy,flat?.25f:140)
			.scale((float)zoom,(float)-zoom,flat?0:6*inverse)
			.mul(new Matrix4f().m23(-inverse));
	}

	Matrix4f modelPosition(Matrix4f matrix,BlockPos p) {
		if (!perspective()) return transform(matrix,p,false);
		return matrix.translate((float)right(p),(float)-down(p),(float)depth(p))
			.rotateX((float)pitch()).rotateY((float)-yaw())
			.translate(-.5f,-.5f,-.5f);
	}

	// Immediate vertex consumers discard W. Keep the projective part on the GPU
	// for translucent blocks, block entities and the construction playback.
	void immediate(DrawContext g,Runnable draw) {
		if (!perspective()) {
			draw.run();
			return;
		}
		g.draw();
		var stack=RenderSystem.getModelViewStack();
		var projection=RenderSystem.getProjectionMatrix();
		var sorter=RenderSystem.getVertexSorting();
		var next=project(new Matrix4f(projection).mul(MapMesh.pose(g)),false);
		stack.push();
		g.getMatrices().push();
		try {
			stack.loadIdentity();
			g.getMatrices().loadIdentity();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.setProjectionMatrix(next,sorter);
			draw.run();
			g.draw();
		} finally {
			g.getMatrices().pop();
			stack.pop();
			RenderSystem.applyModelViewMatrix();
			RenderSystem.setProjectionMatrix(projection,sorter);
		}
	}

	void tile(DrawContext g, double x, double y, double z, double size, int color) {
		if (depth(x,y,z)>nearestDepth()) return;
		double r=size*.5;
		quad(g,sx(x+r,y,z+r),sy(x+r,y,z+r),sx(x+r,y,z-r),sy(x+r,y,z-r),
			sx(x-r,y,z-r),sy(x-r,y,z-r),sx(x-r,y,z+r),sy(x-r,y,z+r),color);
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
			if ((i & 1) == 0) worldLine(g,x,y,z,x1,y,z,1,color);
			if ((i & 2) == 0) worldLine(g,x,y,z,x,y,z1,1,color);
			if (tall && i < 4) worldLine(g,x,y,z,x,y1,z,1,color);
		}
	}

	void voxel(DrawContext g, BlockPos p, int color) {
		if (!blockScale() && (zoom<3 || !orbit)) {
			double u=sx(p.getX(),p.getY(),p.getZ()),v=sy(p.getX(),p.getY(),p.getZ());
			double d=Math.max(.6,scaleAt(p)*.5);
			g.fill((int)Math.round(u-d),(int)Math.round(v-d),(int)Math.round(u+d),(int)Math.round(v+d),color);
			return;
		}
		voxel(g.getVertexConsumers().getBuffer(RenderLayer.getGui()),g.getMatrices().peek().getPositionMatrix(),p,color);
	}

	void voxel(VertexConsumer out,Matrix4f matrix,BlockPos p,int color) {
		if (perspective()) {
			projectCube(out,matrix,p,color);
			return;
		}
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
		if (sb<0) c=-c;
		quad(out,matrix, u + dx, v + dy - c, u + ex, v + ey - c, u - dx, v - dy - c, u - ex, v - ey - c, color);
	}

	private final double[] cornerX=new double[8],cornerY=new double[8];

	private void projectCube(VertexConsumer out,Matrix4f matrix,BlockPos p,int color) {
		double r=blockScale()?Math.max(.3,.5-.32/scaleAt(p)):.48;
		for (int i=0;i<8;i++) {
			double a=p.getX()+((i&1)==0?-r:r);
			double b=p.getY()+((i&2)==0?-r:r);
			double c=p.getZ()+((i&4)==0?-r:r);
			cornerX[i]=sx(a,b,c);
			cornerY[i]=sy(a,b,c);
		}
		double d=1/invDistance();
		cubeFace(out,matrix,0,2,6,4,x+sa*cb*d-p.getX(),r,1,shade(color,.5));
		cubeFace(out,matrix,0,1,3,2,z+ca*cb*d-p.getZ(),r,4,shade(color,.72));
		cubeFace(out,matrix,0,1,5,4,y+sb*d-p.getY(),r,2,color);
	}

	private void cubeFace(VertexConsumer out,Matrix4f m,int a,int b,int c,int d,double eye,double r,int bit,int color) {
		if (Math.abs(eye)<=r) return;
		int offset=eye>0?bit:0;
		a+=offset; b+=offset; c+=offset; d+=offset;
		quad(out,m,cornerX[a],cornerY[a],cornerX[b],cornerY[b],cornerX[c],cornerY[c],cornerX[d],cornerY[d],color);
	}

	private int shade(int color, double ratio) {
		return color & 0xff000000 | (int) ((color >> 16 & 255) * ratio) << 16
			| (int) ((color >> 8 & 255) * ratio) << 8 | (int) ((color & 255) * ratio);
	}

	private void face(VertexConsumer out,Matrix4f matrix,double ax,double ay,double bx,double by,double c,int color) {
		quad(out,matrix, ax, ay - c, bx, by - c, bx, by + c, ax, ay + c, color);
	}

	void line(DrawContext g, BlockPos a, BlockPos b, double width, int color) {
		worldLine(g,a.getX(),a.getY(),a.getZ(),b.getX(),b.getY(),b.getZ(),width,color);
	}

	private void worldLine(DrawContext g,double a,double b,double c,double u,double v,double t,double width,int color) {
		if (perspective()) {
			double near=nearestDepth(),p=depth(a,b,c),q=depth(u,v,t);
			if (p>near && q>near) return;
			if (p>near || q>near) {
				double f=(near-p)/(q-p);
				double i=a+(u-a)*f,j=b+(v-b)*f,k=c+(t-c)*f;
				if (p>near) { a=i; b=j; c=k; }
				else { u=i; v=j; t=k; }
			}
		}
		line(g,sx(a,b,c),sy(a,b,c),sx(u,v,t),sy(u,v,t),width,color);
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
		// GUI space has an inverted Y axis. Keep a consistent winding from below too.
		if ((bx-ax)*(cy-ay)>(by-ay)*(cx-ax)) {
			double x=bx,y=by;
			bx=dx; by=dy; dx=x; dy=y;
		}
		v.vertex(m, (float) ax, (float) ay, 0).color(color).next();
		v.vertex(m, (float) bx, (float) by, 0).color(color).next();
		v.vertex(m, (float) cx, (float) cy, 0).color(color).next();
		v.vertex(m, (float) dx, (float) dy, 0).color(color).next();
	}
}
