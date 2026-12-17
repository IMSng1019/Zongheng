package zongheng.modid.server;

import advanced_teleport.api.AdvancedTeleportApi;
import advanced_teleport.api.AtpCode;
import advanced_teleport.api.EntryType;
import advanced_teleport.api.RegistrationBatch;
import advanced_teleport.api.StationStatus;
import advanced_teleport.graph.GraphData.*;
import net.minecraft.server.MinecraftServer;
import zongheng.modid.Model.Stage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Only this class links against the optional public API. No DB access or graph listener writes. */
final class AtpProvider implements Atp.Provider {
	@Override
	public String reconcile(MinecraftServer server, Store store, Project project) {
		try {
			return apply(server, store, project);
		} catch (IllegalStateException | IllegalArgumentException e) {
			project.checkedRevision = -1;
			return AtpCode.from(e).format() + " · 待同步 " + project.draft.title();
		}
	}

	private String apply(MinecraftServer server, Store store, Project p) {
		var snapshot = AdvancedTeleportApi.snapshot(server);
		if (p.stage == Stage.OPEN && !p.auditChanged && p.checkedRevision == snapshot.revision()) return p.atp;
		String root = "zongheng:" + p.id + "/";
		Map<String, String> existing = new HashMap<>();
		for (Road road : snapshot.roads()) {
			if (road.id().startsWith(root + "road/")) existing.put(road.id(), fingerprint(road));
		}
		for (Station station : snapshot.stations()) {
			if (station.id().startsWith(root + "station/")) existing.put(station.id(), fingerprint(station));
		}
		// An unrelated road changed. Avoid reconstructing and resubmitting a
		// complete long route when every owned record still matches.
		if (p.stage == Stage.OPEN && !p.auditChanged && p.checkedRevision >= 0 &&
				p.pendingRegistration.isEmpty() && existing.equals(p.registered)) {
			p.checkedRevision = snapshot.revision();
			return p.atp;
		}
		p.checkedRevision = -1;
		// Recover the window between ATP committing a batch and us saving its
		// acknowledgement. Only accept the exact content journaled beforehand.
		for (var pair : p.pendingRegistration.entrySet()) {
			if (pair.getValue().equals(existing.get(pair.getKey()))) p.registered.put(pair.getKey(), pair.getValue());
		}
		p.pendingRegistration.clear();

		var geometry = p.stage == Stage.OPEN ? RoadGeometry.build(p) : new RoadGeometry.Result(List.of(), List.of());
		RoadKind kind = p.draft.width() == 0 ? RoadKind.RAIL : RoadKind.ICE;
		List<Road> roads = geometry.roads().stream().map(line -> new Road(line.id(), p.dimension,
				line.points().stream().map(v -> point(p.dimension, v)).toList(), kind, true)).toList();
		List<Station> stations = geometry.stations().stream().map(s ->
				new Station(s.id(), s.roadId(), point(p.dimension, s.position()), true)).toList();

		Map<String,String> desired = new LinkedHashMap<>();
		for (Road road : roads) desired.put(road.id(), fingerprint(road));
		for (Station station : stations) desired.put(station.id(), fingerprint(station));
		for (var pair : existing.entrySet()) {
			// Namespace alone is not proof of ownership. Never overwrite a foreign record.
			String id = pair.getKey();
			if ((desired.containsKey(id) || p.registered.containsKey(id)) && !pair.getValue().equals(p.registered.get(id))) {
				return "ATP-1003 · 记录归属冲突 " + id;
			}
		}

		long revision = snapshot.revision();
		// Switch the new geometry atomically before removing superseded records.
		// Keep a durable identifier/content receipt across the API call.
		String rejected=null;
		if (!roads.isEmpty()) {
			var batch = new RegistrationBatch(List.of(), roads, stations, List.of());
			if (!desired.equals(p.registered)) {
				p.pendingRegistration.putAll(desired);
				store.save();
			}
			var result = AdvancedTeleportApi.tryRegisterBatch(server, batch);
			p.pendingRegistration.clear();
			if (result.accepted()) {
				revision = result.revision();
				p.registered.putAll(desired);
			} else {
				rejected=result.format()+" · 待同步 "+roads.size()+" 路段 "+stations.size()+" 站";
				// Never remove a functioning old service just because a replacement was rejected.
				if (p.faults.isEmpty()) return rejected;
			}
		}
		// Confirmed interruptions must not remain traversable if a replacement batch failed.
		Set<String> stale=new LinkedHashSet<>();
		for (var entry:p.registered.entrySet()) {
			var wanted=desired.get(entry.getKey());
			if (wanted==null || rejected!=null && !entry.getValue().equals(wanted)) stale.add(entry.getKey());
		}
		if (rejected!=null) for (var stop:snapshot.stations())
			if (p.registered.containsKey(stop.id()) && stale.contains(stop.roadId())) stale.add(stop.id());
		for (EntryType type : List.of(EntryType.STATION, EntryType.ROAD)) {
			String prefix = root + (type == EntryType.STATION ? "station/" : "road/");
			for (String id : stale) {
				if (!id.startsWith(prefix)) continue;
				if (existing.containsKey(id)) {
					var result = AdvancedTeleportApi.tryUnregister(server, type, id);
					if (!result.accepted() && result.code() != AtpCode.NOT_FOUND) return result.format() + " · 待撤回 " + id;
					revision = result.revision();
				}
				p.registered.remove(id);
			}
		}
		if (rejected!=null) return rejected;
		for (Station station : stations) {
			var status = AdvancedTeleportApi.stationStatus(server, station.id());
			if (status != StationStatus.ACTIVE) return "待同步 " + station.id() + " · " + status;
		}
		p.checkedRevision = revision;
		p.atpRevision = revision;
		if (p.stage != Stage.OPEN) return "已撤回 · v" + revision;
		String summary = roads.size() + " 段 / " + stations.size() + " 站 · v" + revision;
		if (!p.faults.isEmpty()) {
			var pos = net.minecraft.util.math.BlockPos.fromLong(p.faults.iterator().next());
			return "待修复 " + p.faults.size() + " 格 " + pos.toShortString() + " · 已同步 " + summary;
		}
		if (roads.isEmpty() || stations.size() < p.draft.points().stream().filter(pt -> pt.station()).count())
			return "待核对通路或站点 · " + summary;
		return "已同步 " + summary;
	}

	private static String fingerprint(Object record) {
		try {
			byte[] bytes = MessageDigest.getInstance("SHA-256").digest(record.toString().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(bytes);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static Point point(String dimension, RoadGeometry.Vertex v) {
		return new Point(dimension, v.x(), v.y(), v.z());
	}
}
