package com.avntsd.analysis;

import java.util.*;

/** Conservative single-inheritance model for exception routing and closed-world virtual dispatch. */
public final class CxxControlEffects {
    private CxxControlEffects() {}
    public record ClassInfo(String name, String parent, Map<String,String> methods,
                            boolean isAbstract, boolean isFinal) {
        public ClassInfo {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("class name is required");
            methods = Map.copyOf(methods);
        }
    }
    public record Dispatch(Set<String> targets, boolean complete, String reason) {}
    public record Handler(String catchType, String label) {}
    public record ExceptionRoute(List<String> handlers, boolean escapes, boolean complete, String reason) {}

    public static final class Hierarchy {
        private final Map<String, ClassInfo> classes = new TreeMap<>();
        private final List<String> issues = new ArrayList<>();

        public Hierarchy(Collection<ClassInfo> infos) {
            for (ClassInfo info : infos) {
                if (classes.putIfAbsent(info.name(), info) != null)
                    issues.add("duplicate class definition: " + info.name());
            }
            for (ClassInfo info : classes.values()) {
                if (info.isAbstract() && info.isFinal()) issues.add("class is both abstract and final: " + info.name());
                if (info.parent() != null) {
                    ClassInfo parent = classes.get(info.parent());
                    if (parent == null) issues.add("missing parent '" + info.parent() + "' for " + info.name());
                    else if (parent.isFinal()) issues.add("class " + info.name() + " derives from final class " + parent.name());
                }
                Set<String> seen = new LinkedHashSet<>();
                String cursor = info.name();
                while (cursor != null && seen.add(cursor)) {
                    ClassInfo current = classes.get(cursor);
                    cursor = current == null ? null : current.parent();
                }
                if (cursor != null) issues.add("inheritance cycle reachable from " + info.name());
            }
            issues.sort(String::compareTo);
        }

        public List<String> issues() { return List.copyOf(issues); }

        public boolean isA(String child, String base) {
            if (child == null || base == null || !classes.containsKey(child) || !classes.containsKey(base)) return false;
            Set<String> seen = new HashSet<>(); String x=child;
            while (x != null && seen.add(x)) {
                if (x.equals(base)) return true;
                ClassInfo i=classes.get(x); x=i==null?null:i.parent();
            }
            return false;
        }

        public Dispatch resolveVirtual(String staticType, String method, boolean closedWorld) {
            ClassInfo base = classes.get(staticType);
            if (base == null) return new Dispatch(Set.of(), false, "static class is unknown");
            if (!issues.isEmpty()) return new Dispatch(Set.of(), false,
                    "supplied hierarchy is invalid or incomplete: " + String.join("; ", issues));
            String staticImplementation = implementation(staticType, method);
            if (staticImplementation == null)
                return new Dispatch(Set.of(), false, "virtual method is not present in the static class or its bases");
            if (base.isFinal()) return new Dispatch(Set.of(staticImplementation), true, "final static class");

            Set<String> targets = new TreeSet<>();
            for (ClassInfo c : classes.values()) {
                if (c.isAbstract() || !isA(c.name(), staticType)) continue;
                String implementation = implementation(c.name(), method);
                if (implementation == null)
                    return new Dispatch(Set.copyOf(targets), false, "missing override metadata in derived type " + c.name());
                targets.add(implementation);
            }
            if (targets.isEmpty() && !base.isAbstract()) targets.add(staticImplementation);
            return new Dispatch(Set.copyOf(targets), closedWorld,
                    closedWorld ? "all known concrete subclasses considered" :
                            "open-world hierarchy: unseen derived classes may override the method");
        }

        private String implementation(String className, String method) {
            Set<String> seen = new HashSet<>();
            String cursor = className;
            while (cursor != null && seen.add(cursor)) {
                ClassInfo info = classes.get(cursor);
                if (info == null) return null;
                String implementation = info.methods().get(method);
                if (implementation != null) return implementation;
                cursor = info.parent();
            }
            return null;
        }

        public ExceptionRoute routeException(String thrownType, List<Handler> handlers, boolean exactDynamicType) {
            if (!issues.isEmpty())
                return new ExceptionRoute(handlers.stream().map(Handler::label).toList(), true, false,
                        "supplied class hierarchy is invalid or incomplete: " + String.join("; ", issues));
            if (thrownType == null || thrownType.isBlank() || !classes.containsKey(thrownType))
                return new ExceptionRoute(handlers.stream().map(Handler::label).toList(), true, false,
                        "thrown dynamic type is unknown to the supplied hierarchy; handler selection and escape are inconclusive");
            List<String> matches = new ArrayList<>();
            if (exactDynamicType) {
                for (Handler h : handlers) {
                    if (h.catchType() == null || h.catchType().equals("...")) {
                        matches.add(h.label());
                        return new ExceptionRoute(List.copyOf(matches), false, true, "catch-all handler selected");
                    }
                    if (!classes.containsKey(h.catchType())) {
                        matches.add(h.label());
                        return new ExceptionRoute(List.copyOf(matches), true, false,
                                "handler type '" + h.catchType() + "' is absent from the supplied hierarchy");
                    }
                    if (isA(thrownType, h.catchType())) {
                        matches.add(h.label());
                        return new ExceptionRoute(List.copyOf(matches), false, true, "first matching handler selected");
                    }
                }
                return new ExceptionRoute(List.of(), true, true, "no supplied handler matches the known dynamic type");
            }
            for (Handler h : handlers) {
                if (h.catchType() == null || h.catchType().equals("...")) {
                    matches.add(h.label());
                    continue;
                }
                if (!classes.containsKey(h.catchType())) {
                    matches.add(h.label());
                    continue;
                }
                if (isA(thrownType, h.catchType()) || isA(h.catchType(), thrownType)) matches.add(h.label());
            }
            return new ExceptionRoute(List.copyOf(matches), true, false,
                    "dynamic type uncertainty: compatible handlers retained and propagation remains possible");
        }
    }
}
