package com.avntsd.analysis;

import java.util.*;

/** Small conservative may-points-to/heap abstraction for address, copy, load and store events. */
public final class PointsToAnalysis {
    private PointsToAnalysis() {}
    public enum Alias { MUST_ALIAS, NO_ALIAS, MAY_ALIAS }
    public static final String UNKNOWN = "<unknown-location>";

    public static final class State {
        private final Map<String, Set<String>> pointsTo = new TreeMap<>();
        private final Map<String, Set<String>> heapValues = new TreeMap<>();
        private final Set<String> unknownMemory = new TreeSet<>();

        public void addressOf(String pointer, String location) {
            require(pointer); require(location);
            pointsTo.put(pointer, new TreeSet<>(Set.of(location)));
        }
        public void assignPointer(String destination, String source) {
            require(destination); require(source);
            pointsTo.put(destination, new TreeSet<>(targets(source)));
        }
        public void havocPointer(String pointer) {
            require(pointer); pointsTo.put(pointer, new TreeSet<>(Set.of(UNKNOWN)));
        }
        public Set<String> targets(String pointer) {
            Set<String> s = pointsTo.get(pointer);
            return s == null ? Set.of(UNKNOWN) : Collections.unmodifiableSet(s);
        }
        public Alias alias(String left, String right) {
            Set<String> a = targets(left), b = targets(right);
            if (a.size() == 1 && b.size() == 1 && a.equals(b) && !a.contains(UNKNOWN)) return Alias.MUST_ALIAS;
            if (!a.contains(UNKNOWN) && !b.contains(UNKNOWN) && Collections.disjoint(a, b)) return Alias.NO_ALIAS;
            return Alias.MAY_ALIAS;
        }
        public void store(String pointer, String abstractValue) {
            require(abstractValue);
            Set<String> targets = targets(pointer);
            if (targets.contains(UNKNOWN)) unknownMemory.add(abstractValue);
            for (String location : targets) if (!UNKNOWN.equals(location))
                heapValues.computeIfAbsent(location, k -> new TreeSet<>()).add(abstractValue);
        }
        public Set<String> load(String pointer) {
            Set<String> values = new TreeSet<>();
            Set<String> pointerTargets = targets(pointer);
            boolean mayReferToAnyLocation = pointerTargets.contains(UNKNOWN);
            for (String location : pointerTargets) {
                if (UNKNOWN.equals(location)) values.addAll(unknownMemory);
                else values.addAll(heapValues.getOrDefault(location, Set.of()));
            }
            // An unknown read may observe every concrete store, not just previous unknown stores.
            if (mayReferToAnyLocation)
                for (Set<String> stored : heapValues.values()) values.addAll(stored);
            // An unknown write may have modified every concrete location.
            if (!unknownMemory.isEmpty()) values.addAll(unknownMemory);
            if (values.isEmpty()) values.add(UNKNOWN);
            return Collections.unmodifiableSet(values);
        }
        public Map<String, Set<String>> snapshot() {
            Map<String, Set<String>> r = new TreeMap<>();
            pointsTo.forEach((k,v) -> r.put(k, Set.copyOf(v)));
            return Collections.unmodifiableMap(r);
        }
        private static void require(String s) { if (s == null || s.isBlank()) throw new IllegalArgumentException("name must not be blank"); }
    }
}
