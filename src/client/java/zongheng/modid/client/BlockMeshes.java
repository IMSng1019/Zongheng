package zongheng.modid.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.TexturedRenderLayers;
import net.minecraft.client.util.math.MatrixStack;
import org.joml.Matrix4f;
import zongheng.modid.Model.Cell;

import java.util.*;

/** Static models use section-local coordinates. Only the camera matrix changes during a pan. */
final class BlockMeshes implements AutoCloseable {
	private static final long BUILD_NANOS=3_000_000;
	private final BlockMeshes[] others=new BlockMeshes[3];

	// A split view must not evict and rebake the other pane's GPU buffers every frame.
	BlockMeshes forView(MapCamera cam) {
		if (cam.slot==0) return this;
		int slot=cam.slot-1;
		if (others[slot]==null) others[slot]=new BlockMeshes();
		return others[slot];
	}

	private static final class Batch {
		final List<Cell> cells;
		final MapMesh mesh=new MapMesh();
		boolean pending;

		Batch(List<Cell> cells) {
			this.cells=cells;
			pending=!cells.isEmpty();
		}
	}
	private final Map<Blueprint.Section,Batch> meshes=new LinkedHashMap<>();
	private final Set<Cell> batched=Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<Cell> immediate=new ArrayList<>();
	private Blueprint source;
	private MapCamera.View camera;
	private Clip.Range range;
	private int facingX,facingY,facingZ;
	private boolean perspective;
	private final MapMesh status=new MapMesh();
	private MapCamera.View statusView;
	private boolean statusStale;

	void status(DrawContext g,Blueprint scene,MapCamera cam,MapCamera.View view,List<Cell> cells,boolean stale) {
		var layer=RenderLayer.getGui();
		// Screen-space seams depend on zoom and orientation. The snapshot also changes with the clip and scene.
		if (statusView!=view || statusStale!=stale) {
			status.build(layer,out->{
				var identity=new Matrix4f();
				for (var cell:cells) cam.voxel(out,identity,cell.pos(),scene.voxelColor(cell,stale));
			});
			statusView=view;
			statusStale=stale;
		}
		MapMesh.batch(layer,()->status.draw(MapMesh.pose(g)));
	}

	List<Cell> render(DrawContext g,Blueprint scene,MapCamera cam,MapCamera.View view,Clip clip,List<Cell> visible) {
		// The visibility snapshot is replaced each time the blueprint recomputes its list.
		if (camera!=view || source!=scene) {
			int x=cam.facingX(),y=cam.facingY(),z=cam.facingZ();
			if (source!=scene) release();
			source=scene;
			var next=clip.key();
			// A perspective near-plane cut can change the block list without a quadrant change.
			update(cam,clip,!next.equals(range) || x!=facingX || y!=facingY || z!=facingZ || perspective || cam.perspective());
			range=next;
			facingX=x;
			facingY=y;
			facingZ=z;
			perspective=cam.perspective();
			immediate.clear();
			for (Cell cell:visible) if (!batched.contains(cell)) immediate.add(cell);
			immediate.sort(Comparator.comparingDouble(c->cam.depth(c.pos())));
			camera=view;
		}
		var layer=TexturedRenderLayers.getEntityCutout();
		buildPending(layer);
		var pose=MapMesh.pose(g);
		var transform=new Matrix4f();
		MapMesh.batch(layer,()->{
			for (var entry:meshes.entrySet())
				entry.getValue().mesh.draw(cam.transform(transform.set(pose),entry.getKey().origin,false));
		});
		return immediate;
	}

	private void update(MapCamera cam,Clip clip,boolean checkFaces) {
		// Bound both the number of submissions and the off-screen padding in partial sections.
		// Any overflow stays on the normal immediate path, with no loss of detail.
		int remaining=Blueprint.modelLimit(cam)*2;
		int limit=cam.orbit?64*cam.detailDistance:64;
		var wanted=new LinkedHashSet<Blueprint.Section>();
		for (var section:source.activeSections()) {
			if (wanted.size()>=limit) break;
			if (section.solids>remaining) continue;
			wanted.add(section);
			remaining-=section.solids;
		}
		meshes.entrySet().removeIf(entry->{
			if (wanted.contains(entry.getKey())) return false;
			entry.getValue().mesh.close();
			for (var cell:entry.getValue().cells) batched.remove(cell);
			return true;
		});
		for (var section:wanted) {
			var previous=meshes.get(section);
			if (previous!=null && !checkFaces) continue;
			var cells=source.staticModels(section,cam,clip);
			// Crossing a quadrant or moving a slice only changes some sections.
			if (previous!=null && previous.cells.equals(cells)) continue;
			if (previous!=null) {
				for (var cell:previous.cells) batched.remove(cell);
				previous.mesh.close();
			}
			batched.addAll(cells);
			meshes.put(section,new Batch(cells));
		}
	}

	// Reserve pending cells immediately. Replaying their models every frame while waiting
	// for an upload would defeat the budget when zooming out across many sections.
	private void buildPending(RenderLayer layer) {
		long start=System.nanoTime();
		for (var entry:meshes.entrySet()) {
			var batch=entry.getValue();
			if (!batch.pending) continue;
			var origin=entry.getKey().origin;
			var matrices=new MatrixStack();
			var manager=MinecraftClient.getInstance().getBlockRenderManager();
			batch.mesh.build(layer,out->{
				for (var cell:batch.cells) {
					var p=cell.pos();
					matrices.loadIdentity();
					matrices.translate(p.getX()-origin.getX(),p.getY()-origin.getY(),p.getZ()-origin.getZ());
					manager.renderBlockAsEntity(cell.state(),matrices,ignored->out,
						LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
				}
			});
			batch.pending=false;
			if (System.nanoTime()-start>=BUILD_NANOS) break;
		}
	}

	@Override public void close() {
		for (int i=0;i<others.length;i++) {
			if (others[i]!=null) others[i].close();
			others[i]=null;
		}
		release();
	}

	private void release() {
		status.close();
		statusView=null;
		for (var batch:meshes.values()) batch.mesh.close();
		meshes.clear();
		immediate.clear();
		batched.clear();
		camera=null;
		source=null;
	}
}
