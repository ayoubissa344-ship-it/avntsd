package com.avntsd.semantic;

import java.util.*;

/**
 * A finite, field-sensitive abstract heap for sound may-alias reasoning.
 *
 * <p>The domain is intentionally small and explicit. A concrete object is represented by
 * an allocation/root identity followed by a sequence of field and array-index selectors.
 * Unknown pointers and unknown values are represented by lattice top, never by an empty
 * set. This distinction is essential: the empty set means unreachable/no possible target,
 * while top means that the analysis cannot identify the target.</p>
 *
 * <p>For a finite set domain, join is set union and the order is subset inclusion:
 * {@code a <= b iff a.locations is a subset of b.locations}. Widening uses a configurable
 * cardinality threshold and maps an over-large finite set to top. The same construction is
 * used for abstract values.</p>
 *
 * <p>This class is an analysis kernel. It does not claim that the current Clang frontend
 * extracts every array, field, allocation, or lifetime operation from C++ source.</p>
 */
public final class AbstractHeap {
    private AbstractHeap() {}

    public enum Alias { MUST_ALIAS, NO_ALIAS, MAY_ALIAS }

    public sealed interface Segment permits Field, Index {}

    /** A named member. Union members deliberately overlap. */
    public record Field(String name, boolean unionMember) implements Segment {
        public Field {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("field name is required");
        }
    }

    /** A constant index is precise; a null index denotes any element of the array. */
    public record Index(Integer constant) implements Segment {}

    /**
     * Abstract object identity plus a field/index path.
     * The distinguished unknown location is the top element of the location domain.
     */
    public record Location(String object, List<Segment> path, boolean unknown, boolean summary) {
        /** Compatibility constructor for exact locations. */
        public Location(String object, List<Segment> path, boolean unknown) {
            this(object, path, unknown, false);
        }
        public Location {
            object = object == null ? "" : object;
            path = List.copyOf(path == null ? List.of() : path);
            if (!unknown && object.isBlank()) throw new IllegalArgumentException("object identity is required");
            if (unknown && (!object.isEmpty() || !path.isEmpty() || summary))
                throw new IllegalArgumentException("unknown location cannot carry a concrete path or summary flag");
        }
        public static Location local(String name) { return new Location("local:" + require(name), List.of(), false, false); }
        /** Allocation-site identities summarize potentially many runtime objects. */
        public static Location allocationSite(String site) { return new Location("alloc:" + require(site), List.of(), false, true); }
        /** One dynamic allocation event on an acyclic explored path. */
        public static Location allocationInstance(String site) { return new Location("alloc-instance:" + require(site), List.of(), false, false); }
        public static Location unknownLocation() { return new Location("", List.of(), true, false); }
        public Location field(String name) { return append(new Field(name, false)); }
        public Location unionField(String name) { return append(new Field(name, true)); }
        public Location index(int value) { return append(new Index(value)); }
        public Location anyIndex() { return append(new Index(null)); }
        public Location append(Segment segment) {
            if (unknown) return this;
            List<Segment> next = new ArrayList<>(path);
            next.add(segment);
            return new Location(object, next, false, summary);
        }
        public boolean precise() {
            if (unknown || summary) return false;
            for (Segment segment : path) {
                if (segment instanceof Field field && field.unionMember()) return false;
                if (segment instanceof Index index && index.constant() == null) return false;
            }
            return true;
        }
        public static Location fromCanonical(String value) {
            require(value);
            if (value.equals("<unknown-location>")) return unknownLocation();
            int cut=value.length();
            int field=value.indexOf(".field("), union=value.indexOf(".union("), index=value.indexOf('[');
            if(field>=0)cut=Math.min(cut,field); if(union>=0)cut=Math.min(cut,union); if(index>=0)cut=Math.min(cut,index);
            String root=value.substring(0,cut);
            if(root.isBlank())throw new IllegalArgumentException("canonical location has no root");
            boolean summary=root.startsWith("alloc:");
            Location location=new Location(root,List.of(),false,summary);
            int cursor=cut;
            while(cursor<value.length()) {
                if(value.startsWith(".field(",cursor)||value.startsWith(".union(",cursor)) {
                    boolean isUnion=value.startsWith(".union(",cursor); int start=cursor+(isUnion?7:7); int end=value.indexOf(')',start);
                    if(end<0)throw new IllegalArgumentException("malformed field selector");
                    location=location.append(new Field(value.substring(start,end),isUnion)); cursor=end+1;
                } else if(value.charAt(cursor)=='[') {
                    int end=value.indexOf(']',cursor); if(end<0)throw new IllegalArgumentException("malformed index selector");
                    String raw=value.substring(cursor+1,end); Integer constant=raw.equals("*")?null:Integer.valueOf(raw);
                    location=location.append(new Index(constant)); cursor=end+1;
                } else throw new IllegalArgumentException("malformed canonical location suffix");
            }
            return location;
        }
        public String canonical() {
            if (unknown) return "<unknown-location>";
            StringBuilder out = new StringBuilder(object);
            for (Segment segment : path) {
                if (segment instanceof Field f) out.append(f.unionMember() ? ".union(" : ".field(").append(f.name()).append(')');
                else if (segment instanceof Index i) out.append(i.constant() == null ? "[*]" : "[" + i.constant() + "]");
            }
            return out.toString();
        }
    }

    /** Finite may-points-to set, or top when the target is not bounded precisely. */
    public record Targets(Set<Location> locations, boolean top) {
        public Targets {
            Set<Location> ordered = new TreeSet<>(Comparator.comparing(Location::canonical));
            if (locations != null) ordered.addAll(locations);
            locations = Collections.unmodifiableSet(ordered);
            if (top && !locations.isEmpty()) throw new IllegalArgumentException("top targets cannot also contain concrete locations");
        }
        public static Targets bottom() { return new Targets(Set.of(), false); }
        public static Targets unknownTop() { return new Targets(Set.of(), true); }
        public static Targets of(Location location) { return location.unknown() ? unknownTop() : new Targets(Set.of(location), false); }
        public Targets join(Targets other) {
            if (top || other.top) return unknownTop();
            Set<Location> joined = new TreeSet<>(Comparator.comparing(Location::canonical));
            joined.addAll(locations); joined.addAll(other.locations);
            return new Targets(joined, false);
        }
        public boolean lessOrEqual(Targets other) {
            return other.top || (!top && other.locations.containsAll(locations));
        }
        public Targets widen(Targets next, int limit) {
            requireLimit(limit);
            Targets joined = join(next);
            return !joined.top && joined.locations.size() > limit ? unknownTop() : joined;
        }
    }

    /** Finite abstract value set, or top when the value is not known. */
    public record Values(Set<String> atoms, boolean top) {
        public Values {
            atoms = Collections.unmodifiableSet(new TreeSet<>(atoms == null ? Set.of() : atoms));
            if (atoms.stream().anyMatch(s -> s == null || s.isBlank()))
                throw new IllegalArgumentException("abstract value atoms must be nonblank");
            if (top && !atoms.isEmpty()) throw new IllegalArgumentException("top values cannot also contain atoms");
        }
        public static Values bottom() { return new Values(Set.of(), false); }
        public static Values unknownTop() { return new Values(Set.of(), true); }
        public static Values atom(String value) { return new Values(Set.of(require(value)), false); }
        public Values join(Values other) {
            if (top || other.top) return unknownTop();
            Set<String> joined = new TreeSet<>(atoms); joined.addAll(other.atoms);
            return new Values(joined, false);
        }
        public boolean lessOrEqual(Values other) { return other.top || (!top && other.atoms.containsAll(atoms)); }
        public Values widen(Values next, int limit) {
            requireLimit(limit);
            Values joined = join(next);
            return !joined.top && joined.atoms.size() > limit ? unknownTop() : joined;
        }
    }

    /**
     * Immutable abstract state. Missing pointer entries mean top (unmodelled pointer);
     * missing memory cells mean no known write, so a load from such a cell is top.
     */
    public enum Lifetime { LIVE, FREED, MAYBE_FREED, UNKNOWN }
    public enum DeallocationValidity { VALID, INVALID, MAYBE, UNKNOWN }
    public record State(Map<String, Targets> pointers, Map<Location, Values> cells, Values unknownWrites,
                        Set<Location> freed, boolean unknownLifetime) {
        public State(Map<String, Targets> pointers, Map<Location, Values> cells, Values unknownWrites) {
            this(pointers, cells, unknownWrites, Set.of(), false);
        }
        public State {
            pointers = immutableSorted(pointers);
            cells = immutableLocationMap(cells);
            unknownWrites = unknownWrites == null ? Values.bottom() : unknownWrites;
            Set<Location> ordered = new TreeSet<>(Comparator.comparing(Location::canonical));
            if (freed != null) ordered.addAll(freed);
            freed = Collections.unmodifiableSet(ordered);
        }
        public static State empty() { return new State(Map.of(), Map.of(), Values.bottom(), Set.of(), false); }

        /** Bind a pointer to one exact object (the transfer for a direct address-of). */
        public State addressOf(String pointer, Location location) {
            return withPointer(pointer, Targets.of(Objects.requireNonNull(location)));
        }

        /** Copy a pointer value; an absent source remains unknown rather than becoming null. */
        public State copyPointer(String destination, String source) {
            require(destination); require(source);
            return withPointer(destination, pointers.getOrDefault(source, Targets.unknownTop()));
        }

        /** Bind a pointer to a summarized dynamic allocation site. */
        public State allocate(String pointer, String allocationSite) {
            require(pointer); require(allocationSite);
            return withPointer(pointer, Targets.of(Location.allocationSite(allocationSite)));
        }

        /** Allocate one path-local instance when the CFG path cannot execute this site twice. */
        public State allocateFresh(String pointer, String allocationSite) {
            require(pointer); require(allocationSite);
            return withPointer(pointer, Targets.of(Location.allocationInstance(allocationSite)));
        }

        /** Derive a field-sensitive pointer while preserving every possible source target. */
        public State deriveField(String destination, String source, String field, boolean unionMember) {
            require(destination); require(source); require(field);
            Targets base = pointers.getOrDefault(source, Targets.unknownTop());
            if (base.top()) return withPointer(destination, Targets.unknownTop());
            Set<Location> derived = new TreeSet<>(Comparator.comparing(Location::canonical));
            for (Location location : base.locations())
                derived.add(location.append(new Field(field, unionMember)));
            return withPointer(destination, new Targets(derived, false));
        }

        /** Derive an array-element pointer; null index is a wildcard for a symbolic index. */
        public State deriveIndex(String destination, String source, Integer index) {
            require(destination); require(source);
            Targets base = pointers.getOrDefault(source, Targets.unknownTop());
            if (base.top()) return withPointer(destination, Targets.unknownTop());
            Set<Location> derived = new TreeSet<>(Comparator.comparing(Location::canonical));
            for (Location location : base.locations()) derived.add(location.append(new Index(index)));
            return withPointer(destination, new Targets(derived, false));
        }

        /** Check whether a pointer denotes a complete object returned by supported dynamic allocation. */
        public DeallocationValidity deallocationValidity(String pointer) {
            require(pointer);
            Targets targets=pointers.getOrDefault(pointer,Targets.unknownTop());
            if(targets.top()||targets.locations().isEmpty())return DeallocationValidity.UNKNOWN;
            int valid=0, invalid=0, maybe=0;
            for(Location location:targets.locations()) {
                if(location.summary() || location.object().startsWith("alloc:")) maybe++;
                else if(location.object().startsWith("alloc-instance:") && location.path().isEmpty()) valid++;
                else invalid++;
            }
            if(valid==targets.locations().size())return DeallocationValidity.VALID;
            if(invalid==targets.locations().size())return DeallocationValidity.INVALID;
            if(maybe>0 || valid>0 || invalid>0)return DeallocationValidity.MAYBE;
            return DeallocationValidity.UNKNOWN;
        }

        /** Record deallocation without erasing identity, allowing later use-after-free checks. */
        public State deallocate(String pointer) {
            require(pointer);
            Targets targets = pointers.getOrDefault(pointer, Targets.unknownTop());
            Set<Location> nextFreed = new TreeSet<>(Comparator.comparing(Location::canonical));
            nextFreed.addAll(freed);
            if (!targets.top()) nextFreed.addAll(targets.locations());
            boolean summaryTarget=!targets.top() && targets.locations().stream().anyMatch(Location::summary);
            return new State(pointers, cells, unknownWrites, nextFreed, unknownLifetime || targets.top() || summaryTarget);
        }

        /** Classify the lifetime of every possible target of a pointer. */
        public Lifetime lifetime(String pointer) {
            require(pointer);
            Targets targets = pointers.getOrDefault(pointer, Targets.unknownTop());
            if (targets.top() || targets.locations().isEmpty()) return Lifetime.UNKNOWN;
            int freedCount=0;
            for (Location target : targets.locations()) {
                boolean mayFreed=false;
                for (Location dead : freed) if (alias(target, dead) != Alias.NO_ALIAS) { mayFreed=true; break; }
                if (mayFreed) freedCount++;
            }
            if (freedCount == targets.locations().size() && freedCount > 0 && !unknownLifetime
                    && targets.locations().stream().noneMatch(Location::summary)) return Lifetime.FREED;
            if (freedCount > 0 || unknownLifetime) return Lifetime.MAYBE_FREED;
            return Lifetime.LIVE;
        }

        /** Add a possible target without discarding targets from other control-flow paths. */
        public State addTarget(String pointer, Location location) {
            require(pointer); Objects.requireNonNull(location);
            Targets current = pointers.getOrDefault(pointer, Targets.bottom());
            return withPointer(pointer, current.join(Targets.of(location)));
        }

        public State havocPointer(String pointer) { return withPointer(pointer, Targets.unknownTop()); }

        /** Conservatively invalidate every later read after an unmodeled memory effect. */
        public State havocAll() {
            Map<String, Targets> nextPointers = new TreeMap<>();
            pointers.keySet().forEach(name -> nextPointers.put(name, Targets.unknownTop()));
            return new State(nextPointers, cells, Values.unknownTop(), freed, true);
        }

        /**
         * Store with a strong update only when exactly one concrete target is known.
         * Multi-target and unknown stores are weak updates, preserving every old possibility.
         */
        public State store(String pointer, Values value) {
            require(pointer); Objects.requireNonNull(value);
            Targets targets = pointers.getOrDefault(pointer, Targets.unknownTop());
            Map<Location, Values> nextCells = new HashMap<>(cells);
            Values nextUnknown = unknownWrites;
            if (targets.top()) {
                nextUnknown = nextUnknown.join(value);
            } else if (targets.locations().size() == 1
                    && targets.locations().iterator().next().precise()) {
                // A singleton allocation-site abstraction may still denote many concrete objects.
                Location only = targets.locations().iterator().next();
                nextCells.put(only, value);
            } else {
                for (Location location : targets.locations())
                    nextCells.merge(location, value, Values::join);
            }
            return new State(pointers, nextCells, nextUnknown, freed, unknownLifetime);
        }

        /**
         * Read all cells whose abstract locations may overlap the pointer target.
         * Unknown writes are included because they may have modified any concrete cell.
         */
        public Values load(String pointer) {
            require(pointer);
            Targets targets = pointers.getOrDefault(pointer, Targets.unknownTop());
            if (targets.top() || targets.locations().isEmpty() || unknownWrites.top()) return Values.unknownTop();
            Values result = unknownWrites;
            boolean observed = !unknownWrites.atoms().isEmpty();
            for (Location target : targets.locations()) {
                if (!target.precise()) return Values.unknownTop();
                boolean exactCellObserved=false;
                for (Map.Entry<Location, Values> cell : cells.entrySet()) {
                    Alias relation=alias(target,cell.getKey());
                    if (relation == Alias.MAY_ALIAS) return Values.unknownTop();
                    if (relation == Alias.MUST_ALIAS) {
                        result = result.join(cell.getValue()); observed = true; exactCellObserved=true;
                    }
                }
                if (!exactCellObserved) return Values.unknownTop();
            }
            return observed ? result : Values.unknownTop();
        }

        /** Least upper bound at a CFG merge. A missing binding on either path becomes top. */
        public State join(State other) {
            Set<String> pointerNames = union(pointers.keySet(), other.pointers.keySet());
            Map<String, Targets> joinedPointers = new TreeMap<>();
            for (String name : pointerNames) {
                Targets left = pointers.get(name), right = other.pointers.get(name);
                joinedPointers.put(name, left == null || right == null ? Targets.unknownTop() : left.join(right));
            }
            Set<Location> locations = new TreeSet<>(Comparator.comparing(Location::canonical));
            locations.addAll(cells.keySet()); locations.addAll(other.cells.keySet());
            Map<Location, Values> joinedCells = new HashMap<>();
            for (Location location : locations) {
                Values left = cells.get(location), right = other.cells.get(location);
                joinedCells.put(location, left == null || right == null ? Values.unknownTop() : left.join(right));
            }
            Set<Location> joinedFreed = new TreeSet<>(Comparator.comparing(Location::canonical));
            joinedFreed.addAll(freed); joinedFreed.addAll(other.freed);
            return new State(joinedPointers, joinedCells, unknownWrites.join(other.unknownWrites), joinedFreed, unknownLifetime || other.unknownLifetime);
        }

        /** Component-wise lattice order used by fixed-point solvers and invariant checks. */
        public boolean lessOrEqual(State other) {
            for (String name : union(pointers.keySet(), other.pointers.keySet())) {
                Targets left = pointers.getOrDefault(name, Targets.unknownTop());
                Targets right = other.pointers.getOrDefault(name, Targets.unknownTop());
                if (!left.lessOrEqual(right)) return false;
            }
            for (Location location : unionLocations(cells.keySet(), other.cells.keySet())) {
                Values left = cells.getOrDefault(location, Values.unknownTop());
                Values right = other.cells.getOrDefault(location, Values.unknownTop());
                if (!left.lessOrEqual(right)) return false;
            }
            if (!other.unknownLifetime && unknownLifetime) return false;
            if (!other.freed.containsAll(freed)) return false;
            return unknownWrites.lessOrEqual(other.unknownWrites);
        }

        /**
         * Widen a merge to guarantee stabilization for analyses that grow finite sets.
         * The threshold is applied independently to pointer targets and cell values.
         */
        public State widen(State next, int finiteSetLimit) {
            requireLimit(finiteSetLimit);
            Set<String> pointerNames = union(pointers.keySet(), next.pointers.keySet());
            Map<String, Targets> widenedPointers = new TreeMap<>();
            for (String name : pointerNames) {
                Targets a = pointers.getOrDefault(name, Targets.unknownTop());
                Targets b = next.pointers.getOrDefault(name, Targets.unknownTop());
                widenedPointers.put(name, a.widen(b, finiteSetLimit));
            }
            Set<Location> locations = new TreeSet<>(Comparator.comparing(Location::canonical));
            locations.addAll(cells.keySet()); locations.addAll(next.cells.keySet());
            Map<Location, Values> widenedCells = new HashMap<>();
            for (Location location : locations) {
                Values a = cells.getOrDefault(location, Values.unknownTop());
                Values b = next.cells.getOrDefault(location, Values.unknownTop());
                widenedCells.put(location, a.widen(b, finiteSetLimit));
            }
            Set<Location> widenedFreed = new TreeSet<>(Comparator.comparing(Location::canonical));
            widenedFreed.addAll(freed); widenedFreed.addAll(next.freed);
            return new State(widenedPointers, widenedCells, unknownWrites.widen(next.unknownWrites, finiteSetLimit), widenedFreed, unknownLifetime || next.unknownLifetime);
        }

        private State withPointer(String pointer, Targets targets) {
            require(pointer);
            Map<String, Targets> next = new TreeMap<>(pointers);
            next.put(pointer, targets);
            return new State(next, cells, unknownWrites, freed, unknownLifetime);
        }
    }

    /**
     * Classify two finite or unknown points-to sets.
     *
     * <p>A multi-target pair is `NO_ALIAS` only if every cross-product pair is disjoint.
     * `MUST_ALIAS` is reserved for two singleton sets whose locations are identical.</p>
     */
    public static Alias alias(Targets left, Targets right) {
        Objects.requireNonNull(left);
        Objects.requireNonNull(right);
        if (left.top() || right.top()) return Alias.MAY_ALIAS;
        if (left.locations().isEmpty() || right.locations().isEmpty()) return Alias.NO_ALIAS;
        if (left.locations().size() == 1 && right.locations().size() == 1) {
            Location a = left.locations().iterator().next();
            Location b = right.locations().iterator().next();
            return alias(a, b);
        }
        for (Location a : left.locations()) {
            for (Location b : right.locations()) {
                if (alias(a, b) != Alias.NO_ALIAS) return Alias.MAY_ALIAS;
            }
        }
        return Alias.NO_ALIAS;
    }

    /**
     * Classify overlap of two object paths. Different ordinary fields and different constant
     * array indices are disjoint; wildcard indices, union members, and prefix paths may overlap.
     */
    public static Alias alias(Location left, Location right) {
        Objects.requireNonNull(left); Objects.requireNonNull(right);
        if (left.unknown() || right.unknown()) return Alias.MAY_ALIAS;
        if (!left.object().equals(right.object())) return Alias.NO_ALIAS;
        int common = Math.min(left.path().size(), right.path().size());
        for (int i = 0; i < common; i++) {
            Segment a = left.path().get(i), b = right.path().get(i);
            if (a.equals(b)) continue;
            if (a instanceof Field fa && b instanceof Field fb) {
                return fa.unionMember() || fb.unionMember() ? Alias.MAY_ALIAS : Alias.NO_ALIAS;
            }
            if (a instanceof Index ia && b instanceof Index ib) {
                if (ia.constant() != null && ib.constant() != null && !ia.constant().equals(ib.constant()))
                    return Alias.NO_ALIAS;
                return Alias.MAY_ALIAS;
            }
            // A field and an index cannot describe the same well-formed path component.
            return Alias.MAY_ALIAS;
        }
        if (left.path().size() != right.path().size()) return Alias.MAY_ALIAS;
        // An allocation-site abstraction can denote multiple runtime objects, so even an
        // identical abstract path is not a must-alias fact unless both identities are exact.
        return left.summary() || right.summary() ? Alias.MAY_ALIAS : Alias.MUST_ALIAS;
    }

    private static Map<String, Targets> immutableSorted(Map<String, Targets> input) {
        Map<String, Targets> copy = new TreeMap<>();
        if (input != null) input.forEach((k, v) -> copy.put(require(k), Objects.requireNonNull(v)));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<Location, Values> immutableLocationMap(Map<Location, Values> input) {
        Map<Location, Values> copy = new TreeMap<>(Comparator.comparing(Location::canonical));
        if (input != null) input.forEach((k, v) -> copy.put(Objects.requireNonNull(k), Objects.requireNonNull(v)));
        return Collections.unmodifiableMap(copy);
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> result = new TreeSet<>(a); result.addAll(b); return result;
    }

    private static Set<Location> unionLocations(Set<Location> a, Set<Location> b) {
        Set<Location> result = new TreeSet<>(Comparator.comparing(Location::canonical));
        result.addAll(a); result.addAll(b); return result;
    }

    private static void requireLimit(int limit) {
        if (limit < 1) throw new IllegalArgumentException("finite-set limit must be positive");
    }

    private static String require(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("identifier must be nonblank");
        return value;
    }
}
