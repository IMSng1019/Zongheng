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
	private final BlockMeshes[] others=new BlockMeshes[3];

	// A split view must not evict and rebake the other pane's GPU buffers every frame.
	BlockMeshes forView(MapCamera cam) {
		if (cam.slot==0) return this;
		int slot=cam.slot-1;
		if (others[slot]==null) others[slot]=new BlockMeshes();
		return others[slot];
	}

	private record Batch(List<Cell> cells,MapMesh mesh) {}
	private final Map<Blueprint.Section,Batch> meshes=new LinkedHashMap<>();
	private final Set<Cell> baked=Collections.newSetFromMap(new IdentityHashMap<>());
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
			for (Cell cell:visible) if (!baked.contains(cell)) immediate.add(cell);
			immediate.sort(Comparator.comparingDouble(c->cam.depth(c.pos())));
			camera=view;
		}
		MapMesh.batch(TexturedRenderLayers.getEntityCutout(),()->{
			for (var entry:meshes.entrySet()) entry.getValue().mesh.draw(cam.transform(MapMesh.pose(g),entry.getKey().origin,false));
		});
		return immediate;
	}

	private void update(MapCamera cam,Clip clip,boolean checkFaces) {
		// Bound both the number of submissions and the off-screen padding in partial sections.
		// Any overflow stays on the normal immediate path, with no loss of detail.
		int remaining=Blueprint.modelLimit(cam)*2;
		var wanted=new LinkedHashSet<Blueprint.Section>();
		for (var section:source.activeSections()) {
			if (wanted.size()>=64) break;
			if (section.cells.size()>remaining) continue;
			wanted.add(section);
			remaining-=section.cells.size();
		}
		meshes.entrySet().removeIf(entry->{
			if (wanted.contains(entry.getKey())) return false;
			entry.getValue().mesh.close();
			for (var cell:entry.getValue().cells) baked.remove(cell);
			return true;
		});
		for (var section:wanted) {
			var previous=meshes.get(section);
			if (previous!=null && !checkFaces) continue;
			var cells=source.staticModels(section,cam,clip);
			// Crossing a quadrant or moving a slice only changes some sections.
			if (previous!=null && previous.cells.equals(cells)) continue;
			if (previous!=null) for (var cell:previous.cells) baked.remove(cell);
			var mesh=previous==null?new MapMesh():previous.mesh;
			var origin=section.origin;
			var matrices=new MatrixStack();
			var manager=MinecraftClient.getInstance().getBlockRenderManager();
			mesh.build(TexturedRenderLayers.getEntityCutout(),out->{
				for (var cell:cells) {
					var p=cell.pos();
					matrices.loadIdentity();
					matrices.translate(p.getX()-origin.getX(),p.getY()-origin.getY(),p.getZ()-origin.getZ());
					manager.renderBlockAsEntity(cell.state(),matrices,layer->out,
						LightmapTextureManager.MAX_LIGHT_COORDINATE,OverlayTexture.DEFAULT_UV);
				}
			});
			baked.addAll(cells);
			meshes.put(section,new Batch(cells,mesh));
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
		baked.clear();
		camera=null;
		source=null;
	}
}
