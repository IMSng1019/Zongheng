package zongheng.modid.client;

import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import zongheng.modid.Model.*;
import zongheng.modid.template.Material;

import java.util.*;

/** Estimates for the object tree, not a second bill. Every cell has at most one owner. */
record ObjectSummary(List<Line> lines,long unassigned) {
	record Structure(String kind,int leg,BlockPos position) {
		String label() { return kind+" · 第 "+(leg+1)+" 段"; }
	}
	record Line(int total,int complete,int blocked,int unknown,Map<String,Integer> items,List<Structure> structures) {
		long cost() { return items.values().stream().mapToLong(Integer::longValue).sum(); }
	}
	private record Sample(BlockPos p,int strand,int leg) {}

	// A route is ordered spatially. Splitting its chainage bounds keeps nearest
	// centre lookups cheap for old templates without placement metadata.
	private static final class Index {
		final int minX,minY,minZ,maxX,maxY,maxZ;
		final Index a,b;
		final Sample leaf;

		Index(List<Sample> samples,int begin,int end) {
			if (end-begin==1) {
				leaf=samples.get(begin);
				minX=maxX=leaf.p.getX();
				minY=maxY=leaf.p.getY();
				minZ=maxZ=leaf.p.getZ();
				a=b=null;
				return;
			}
			int mid=(begin+end)/2;
			a=new Index(samples,begin,mid);
			b=new Index(samples,mid,end);
			minX=Math.min(a.minX,b.minX); maxX=Math.max(a.maxX,b.maxX);
			minY=Math.min(a.minY,b.minY); maxY=Math.max(a.maxY,b.maxY);
			minZ=Math.min(a.minZ,b.minZ); maxZ=Math.max(a.maxZ,b.maxZ);
			leaf=null;
		}

		private long square(int v,int min,int max) {
			long offset=v<min?min-v:v>max?v-max:0;
			return offset*offset;
		}

		private long distance(BlockPos p) {
			return square(p.getX(),minX,maxX)+square(p.getY(),minY,maxY)+square(p.getZ(),minZ,maxZ);
		}

		Sample nearest(BlockPos p,Sample best) {
			if (best!=null && distance(p)>=best.p.getSquaredDistance(p)) return best;
			if (leaf!=null) return leaf;
			if (a.distance(p)<=b.distance(p)) return b.nearest(p,a.nearest(p,best));
			return a.nearest(p,b.nearest(p,best));
		}
	}

	private static final class Tally {
		int total,complete,blocked,unknown;
		final Map<String,Integer> all=new HashMap<>(),net=new HashMap<>(),items=new TreeMap<>();
		final Map<String,Structure> structures=new TreeMap<>();

		void record(String id,int amount,boolean keep) {
			if (amount<=0) return;
			all.merge(id,amount,Integer::sum);
			if (!keep) net.merge(id,amount,Integer::sum);
		}

		void structure(String kind,Sample at) {
			String key=kind+at.leg;
			structures.putIfAbsent(key,new Structure(kind,at.leg,at.p));
		}

		Line finish() {
			return new Line(total,complete,blocked,unknown,Collections.unmodifiableMap(items),
				structures.values().stream().sorted(Comparator.comparingInt(Structure::leg)).toList());
		}
	}

	static ObjectSummary build(View view) {
		var plan=view.plan();
		var draft=view.info().draft();
		var points=draft.points();
		var totals=new ArrayList<Tally>();
		var samples=new ArrayList<Sample>();
		var exact=new HashMap<String,Sample>();
		int from=0;
		for (int i=0;i<points.size();i++) {
			if (i==0 || points.get(i).branchStart()) totals.add(new Tally());
			if (i+1==points.size()) break;
			if (points.get(i+1).branchStart()) { from++; continue; }
			int last=from+RouteDraft.length(points.get(i),points.get(i+1));
			for (int j=from;j<=last && j<plan.centers().size();j++) {
				var sample=new Sample(plan.centers().get(j),totals.size()-1,i);
				samples.add(sample);
				exact.putIfAbsent(sample.p.toShortString(),sample);
			}
			from=last;
		}
		// Some rejected drafts have no usable centreline. Never assign them to an arbitrary line.
		if (samples.isEmpty()) return new ObjectSummary(totals.stream().map(Tally::finish).toList(),
			view.need().values().stream().mapToLong(Integer::longValue).sum());
		var index=new Index(samples,0,samples.size());
		var sources=new HashMap<String,Optional<Sample>>();
		int i=0;
		for (var cell:plan.cells()) {
			String source=Objects.requireNonNullElse(cell.source(),"");
			var sample=sources.computeIfAbsent(source,s->anchor(s,exact)).orElseGet(()->index.nearest(cell.pos(),null));
			var tally=totals.get(sample.strand);
			long key=cell.pos().asLong();
			tally.total++;
			if (i++<view.info().completed()) tally.complete++;
			if (view.blocked()!=null && view.blocked().contains(key)) tally.blocked++;
			if (view.unknown()!=null && view.unknown().contains(key)) tally.unknown++;
			if (cell.pier() || source.contains("桥")) tally.structure("桥梁",sample);
			if (source.contains("隧道")) tally.structure("隧道",sample);
			if (source.contains("坡") || source.contains("升降")) tally.structure("坡道",sample);
			var state=cell.state();
			if (state==null || state.isAir()) continue;
			boolean keep=view.keep()!=null && view.keep().contains(key);
			tally.record(Registries.ITEM.getId(Material.item(state)).toString(),Material.count(state),keep);
			Material.extra(state).forEach((item,n)->tally.record(Registries.ITEM.getId(item).toString(),n,keep));
		}
		for (var filter:plan.filters()) {
			var sample=index.nearest(filter.pos(),null);
			totals.get(sample.strand).record("minecraft:name_tag",23,false);
		}
		for (var pos:plan.junctions()) {
			var sample=index.nearest(pos,null);
			if (!points.get(sample.leg).pos().equals(pos) && !points.get(sample.leg+1).pos().equals(pos))
				totals.get(sample.strand).structure("路口",sample);
		}
		// Share the authoritative bill by item. Use net quantities when possible,
		// full placement counts for consumed inventory, and never hide unmatched items.
		long unknown=0;
		for (var entry:view.need().entrySet()) {
			String id=entry.getKey();
			int need=entry.getValue();
			long net=totals.stream().mapToLong(t->t.net.getOrDefault(id,0)).sum();
			boolean full=net<need;
			long sum=full?totals.stream().mapToLong(t->t.all.getOrDefault(id,0)).sum():net;
			if (sum==0) { unknown+=need; continue; }
			long assigned=0,weight=0;
			for (var t:totals) {
				weight+=(full?t.all:t.net).getOrDefault(id,0);
				long part=(weight*need+sum/2)/sum;
				if (part>assigned) t.items.put(id,(int)(part-assigned));
				assigned=part;
			}
		}
		return new ObjectSummary(totals.stream().map(Tally::finish).toList(),unknown);
	}

	private static Optional<Sample> anchor(String source,Map<String,Sample> exact) {
		int i=source.lastIndexOf("° · ");
		if (i<0) return Optional.empty();
		int stop=source.indexOf(" · ",i+4);
		return Optional.ofNullable(exact.get(source.substring(i+4,stop<0?source.length():stop)));
	}
}
