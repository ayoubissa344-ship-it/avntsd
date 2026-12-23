package com.avntsd.analysis;

import java.util.*;

/** Event-level conservative data-race screening kernel; not a C++ memory-model verifier. */
public final class ConcurrencyModel {
    private ConcurrencyModel() {}
    public enum Kind { READ, WRITE }
    public enum Classification { DATA_RACE, POSSIBLE_RACE }
    public record Access(String thread, Set<String> locations, Kind kind, Set<String> heldLocks,
                         boolean atomic, int line) {
        public Access {
            if (thread==null || thread.isBlank()) throw new IllegalArgumentException("thread id is required");
            if (locations==null || locations.isEmpty()) throw new IllegalArgumentException("at least one abstract location is required");
            locations=Set.copyOf(locations); heldLocks=heldLocks==null?Set.of():Set.copyOf(heldLocks);
            Objects.requireNonNull(kind);
        }
    }
    public record Race(Access first, Access second, Classification classification, String reason) {}


    public enum MemoryOrder { RELAXED, CONSUME, ACQUIRE, RELEASE, ACQ_REL, SEQ_CST }

    /** Immutable vector clock. Strict component-wise order represents happens-before. */
    public record VectorClock(Map<String,Long> ticks) {
        public VectorClock { ticks=Collections.unmodifiableMap(new TreeMap<>(ticks==null?Map.of():ticks)); }
        public VectorClock tick(String thread) { Map<String,Long> n=new TreeMap<>(ticks); n.merge(thread,1L,Long::sum); return new VectorClock(n); }
        public VectorClock join(VectorClock other) { Map<String,Long> n=new TreeMap<>(ticks); other.ticks.forEach((k,v)->n.merge(k,v,Math::max)); return new VectorClock(n); }
        public boolean happensBefore(VectorClock other) {
            boolean strict=false;
            Set<String> keys=new HashSet<>(ticks.keySet()); keys.addAll(other.ticks.keySet());
            for(String key:keys) { long a=ticks.getOrDefault(key,0L), b=other.ticks.getOrDefault(key,0L); if(a>b)return false; if(a<b)strict=true; }
            return strict;
        }
    }

    public record Event(String thread, Set<String> locations, Kind kind, Set<String> heldLocks,
                        boolean atomic, MemoryOrder order, VectorClock clock, int line) {
        public Event {
            if(thread==null||thread.isBlank())throw new IllegalArgumentException("thread id is required");
            if(locations==null||locations.isEmpty())throw new IllegalArgumentException("at least one location is required");
            locations=Set.copyOf(locations); heldLocks=heldLocks==null?Set.of():Set.copyOf(heldLocks);
            Objects.requireNonNull(kind); Objects.requireNonNull(clock);
            if(atomic && order==null)throw new IllegalArgumentException("atomic event requires a memory order");
            if(!atomic && order!=null)throw new IllegalArgumentException("non-atomic event cannot carry a memory order");
        }
    }

    public record OrderedRace(Event first, Event second, Classification classification, String reason) {}

    /**
     * Trace builder for explicitly supplied synchronization events. It models thread spawn/join,
     * mutex release/acquire, and single-location release/acquire atomic reads-from edges. It does
     * not infer events from source code and does not model fences or all C++ consume dependencies.
     */
    public static final class TraceBuilder {
        private final Map<String,VectorClock> clocks=new HashMap<>();
        private final Map<String,Set<String>> locks=new HashMap<>();
        private final Map<String,VectorClock> mutexRelease=new HashMap<>();
        private final Map<String,VectorClock> atomicRelease=new HashMap<>();

        public void startThread(String thread) { require(thread); clocks.putIfAbsent(thread,new VectorClock(Map.of())); locks.putIfAbsent(thread,new HashSet<>()); }
        public void spawn(String parent,String child) {
            startThread(parent); require(child);
            VectorClock parentClock=clocks.get(parent).tick(parent); clocks.put(parent,parentClock);
            clocks.put(child,parentClock); locks.put(child,new HashSet<>());
        }
        public void join(String parent,String child) {
            startThread(parent); VectorClock childClock=clocks.get(child);
            if(childClock==null)throw new IllegalArgumentException("unknown child thread: "+child);
            clocks.put(parent,clocks.get(parent).join(childClock).tick(parent));
        }
        public void lock(String thread,String mutex) {
            startThread(thread); VectorClock released=mutexRelease.get(mutex);
            VectorClock now=clocks.get(thread); if(released!=null)now=now.join(released);
            clocks.put(thread,now.tick(thread)); locks.get(thread).add(mutex);
        }
        public void unlock(String thread,String mutex) {
            startThread(thread); if(!locks.get(thread).remove(mutex))throw new IllegalStateException("unlock of unheld mutex: "+mutex);
            VectorClock now=clocks.get(thread).tick(thread); clocks.put(thread,now); mutexRelease.put(mutex,now);
        }
        public Event access(String thread,Set<String> locations,Kind kind,boolean atomic,MemoryOrder order,int line,String atomicObject) {
            startThread(thread); VectorClock now=clocks.get(thread);
            if(atomic && kind==Kind.READ && hasAcquire(order) && atomicObject!=null) {
                VectorClock release=atomicRelease.get(atomicObject); if(release!=null)now=now.join(release);
            }
            now=now.tick(thread); clocks.put(thread,now);
            if(atomic && kind==Kind.WRITE && hasRelease(order) && atomicObject!=null) atomicRelease.put(atomicObject,now);
            return new Event(thread,locations,kind,locks.get(thread),atomic,atomic?order:null,now,line);
        }
        private static boolean hasAcquire(MemoryOrder o) { return o==MemoryOrder.ACQUIRE||o==MemoryOrder.ACQ_REL||o==MemoryOrder.SEQ_CST; }
        private static boolean hasRelease(MemoryOrder o) { return o==MemoryOrder.RELEASE||o==MemoryOrder.ACQ_REL||o==MemoryOrder.SEQ_CST; }
    }

    /** Finds conflicting event pairs not ordered by the supplied synchronization trace. */
    public static List<OrderedRace> findRacesOrdered(Collection<Event> events) {
        List<Event> all=List.copyOf(events); List<OrderedRace> out=new ArrayList<>();
        for(int i=0;i<all.size();i++) for(int j=i+1;j<all.size();j++) {
            Event a=all.get(i),b=all.get(j);
            if(a.thread().equals(b.thread()) || (a.kind()==Kind.READ&&b.kind()==Kind.READ))continue;
            if(a.atomic()&&b.atomic())continue;
            if(!Collections.disjoint(a.heldLocks(),b.heldLocks()))continue;
            if(a.clock().happensBefore(b.clock())||b.clock().happensBefore(a.clock()))continue;
            boolean unknown=a.locations().contains(PointsToAnalysis.UNKNOWN)||b.locations().contains(PointsToAnalysis.UNKNOWN);
            Set<String> overlap=new TreeSet<>(a.locations()); overlap.retainAll(b.locations());
            if(overlap.isEmpty()&&!unknown)continue;
            out.add(new OrderedRace(a,b,unknown?Classification.POSSIBLE_RACE:Classification.DATA_RACE,
                    unknown?"unordered conflicting events have unknown alias targets":"unordered conflicting events overlap at "+overlap));
        }
        return List.copyOf(out);
    }

    private static void require(String value) { if(value==null||value.isBlank())throw new IllegalArgumentException("identifier is required"); }

    /** Finds conflicting cross-thread accesses not ordered by a common modeled mutex. */
    public static List<Race> findRaces(Collection<Access> accesses) {
        List<Access> a=List.copyOf(accesses); List<Race> out=new ArrayList<>();
        for(int i=0;i<a.size();i++) for(int j=i+1;j<a.size();j++) {
            Access x=a.get(i),y=a.get(j);
            if(x.thread().equals(y.thread())) continue;
            if(x.kind()==Kind.READ && y.kind()==Kind.READ) continue;
            if(x.atomic() && y.atomic()) continue; // race freedom only; atomic ordering is outside this model
            if(!Collections.disjoint(x.heldLocks(),y.heldLocks())) continue;
            boolean unknown=x.locations().contains(PointsToAnalysis.UNKNOWN) || y.locations().contains(PointsToAnalysis.UNKNOWN);
            Set<String> overlap=new TreeSet<>(x.locations()); overlap.retainAll(y.locations());
            if(overlap.isEmpty() && !unknown) continue;
            Classification c=unknown?Classification.POSSIBLE_RACE:Classification.DATA_RACE;
            String why=unknown?"unknown points-to target may overlap":"conflicting accesses to shared abstract location(s) "+overlap;
            out.add(new Race(x,y,c,why));
        }
        return List.copyOf(out);
    }
}
