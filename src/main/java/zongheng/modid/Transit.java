package zongheng.modid;

import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import java.util.*;

/** Pure client-side journey estimates over visible, commissioned, fault-free lines. */
public final class Transit {
	private Transit() {}
	public record Leg(String line,BlockPos from,BlockPos to,int distance,boolean transfer) {}
	public record Trip(int distance,int transfers,List<Leg> steps) {}
	private record Node(int line,BlockPos pos) {}
	private record Edge(Node next,int distance,boolean transfer) {}
	private record Visit(Node node,int distance,int transfers) {}
	private record Region(int x,int z) {}
	private static final int WALK=16;

	private static void link(Map<Node,List<Edge>> edges,Node a,Node b,int distance) {
		if (a.equals(b)) return;
		edges.computeIfAbsent(a,k->new ArrayList<>()).add(new Edge(b,distance,a.line!=b.line));
		edges.computeIfAbsent(b,k->new ArrayList<>()).add(new Edge(a,distance,a.line!=b.line));
	}

	public static Trip route(List<Line> all,BlockPos from,BlockPos to,boolean fewChanges) {
		if (from==null || to==null) return null;
		var lines=all.stream().filter(l->l.info().stage()==Stage.OPEN && l.faultCount()==0 &&
			l.path().size()>1).toList();
		var anchors=new HashSet<BlockPos>();
		anchors.add(from);
		anchors.add(to);
		for (var line:lines) {
			anchors.addAll(line.junctions());
			anchors.add(line.path().get(0));
			anchors.add(line.path().get(line.path().size()-1));
			for (int start:line.pathBreaks()) {
				anchors.add(line.path().get(start-1));
				anchors.add(line.path().get(start));
			}
			for (long k:line.cities().keySet()) anchors.add(BlockPos.fromLong(k));
		}
		var edges=new HashMap<Node,List<Edge>>();
		var byPosition=new HashMap<BlockPos,List<Node>>();
		var stops=new HashMap<Region,List<Node>>();
		for (int i=0;i<lines.size();i++) {
			Line l=lines.get(i);
			var points=l.path();
			Node last=null;
			int distance=0;
			for(int j=0;j<points.size();j++) {
				var b=points.get(j);
				boolean start=j==0||l.pathBreaks().contains(j);
				if (start) { last=null; distance=0; }
				var a=start?b:points.get(j-1);
				int run=Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ());
				int dx=Integer.compare(b.getX(),a.getX()),dz=Integer.compare(b.getZ(),a.getZ());
				// Expand straight runs for intersection detection only, never for graph storage.
				for(int n=start?0:1;n<=run;n++) {
					BlockPos at=n==run?b:a.add(n*dx,0,n*dz);
					if (last!=null) distance++;
					if (!anchors.contains(at)) continue;
					var node=new Node(i,at);
					if (last!=null) link(edges,last,node,distance);
					last=node;
					distance=0;
					var same=byPosition.computeIfAbsent(at,k->new ArrayList<>());
					if (same.contains(node)) continue;
					for(var other:same) {
						var x=lines.get(other.line);
						if (x.info().dimension().equals(l.info().dimension()) && x.info().draft().width()==l.info().draft().width() &&
								(x.junctions().contains(at) || l.junctions().contains(at) ||
								endpoint(x,at) && endpoint(l,at))) link(edges,node,other,0);
					}
					same.add(node);
					if (!l.cities().containsKey(at.asLong())) continue;
					int rx=at.getX()>>4,rz=at.getZ()>>4;
					for(int x=rx-1;x<=rx+1;x++) for(int z=rz-1;z<=rz+1;z++)
						for(var other:stops.getOrDefault(new Region(x,z),List.of())) {
							if (other.line==i || !lines.get(other.line).info().dimension().equals(l.info().dimension())) continue;
							int walk=at.getManhattanDistance(other.pos);
							if (walk<=WALK) link(edges,node,other,walk);
						}
					stops.computeIfAbsent(new Region(rx,rz),k->new ArrayList<>()).add(node);
				}
			}
		}
		var length=Comparator.comparingInt(Visit::distance);
		var changes=Comparator.comparingInt(Visit::transfers);
		var order=fewChanges?changes.thenComparing(length):length.thenComparing(changes);
		var frontier=new PriorityQueue<>(order);
		var previous=new HashMap<Node,Node>();
		var best=new HashMap<Node,Visit>();
		for (var node:byPosition.getOrDefault(from,List.of())) {
			var start=new Visit(node,0,0);
			best.put(node,start);
			frontier.add(start);
		}
		while(!frontier.isEmpty()) {
			var visit=frontier.remove();
			var node=visit.node;
			if (visit!=best.get(node)) continue;
			if (node.pos.equals(to)) {
				var legs=new ArrayList<Leg>();
				while (previous.containsKey(node)) {
					Node end=node;
					node=previous.get(node);
					boolean transfer=node.line!=end.line;
					if (!transfer) while (previous.containsKey(node) && previous.get(node).line==end.line)
						node=previous.get(node);
					int d=best.get(end).distance-best.get(node).distance;
					legs.add(new Leg(lines.get(end.line).info().draft().title(),node.pos,end.pos,d,transfer));
				}
				Collections.reverse(legs);
				return new Trip(visit.distance,visit.transfers,List.copyOf(legs));
			}
			for (Edge edge:edges.getOrDefault(node,List.of())) {
				var next=new Visit(edge.next,visit.distance+edge.distance,visit.transfers+(edge.transfer?1:0));
				var prior=best.get(next.node);
				if (prior!=null && order.compare(prior,next)<=0) continue;
				best.put(next.node,next);
				previous.put(next.node,node);
				frontier.add(next);
			}
		}
		return null;
	}

	private static boolean endpoint(Line line,BlockPos pos) {
		for (int start:line.pathBreaks()) if (line.path().get(start-1).equals(pos)) return true;
		return line.path().get(0).equals(pos) || line.path().get(line.path().size()-1).equals(pos);
	}
}
