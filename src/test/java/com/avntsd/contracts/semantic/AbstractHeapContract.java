package com.avntsd.contracts.semantic;

import com.avntsd.semantic.AbstractHeap;

import java.util.Set;

/** Executable contract checks for the abstract heap lattice and update semantics. */
public final class AbstractHeapContract {
    private AbstractHeapContract() {}

    public static void main(String[] args) {
        AbstractHeap.Location object = AbstractHeap.Location.local("packet");
        AbstractHeap.Location length = object.field("length");
        AbstractHeap.Location flags = object.field("flags");
        AbstractHeap.Location item0 = AbstractHeap.Location.local("items").index(0);
        AbstractHeap.Location item1 = AbstractHeap.Location.local("items").index(1);
        AbstractHeap.Location anyItem = AbstractHeap.Location.local("items").anyIndex();

        check(AbstractHeap.alias(length, length) == AbstractHeap.Alias.MUST_ALIAS, "identical paths must alias");
        check(AbstractHeap.alias(length, flags) == AbstractHeap.Alias.NO_ALIAS, "distinct ordinary fields do not alias");
        check(AbstractHeap.alias(item0, item1) == AbstractHeap.Alias.NO_ALIAS, "distinct constant indices do not alias");
        check(AbstractHeap.alias(item0, anyItem) == AbstractHeap.Alias.MAY_ALIAS, "wildcard index may alias a constant index");
        check(AbstractHeap.alias(object, length) == AbstractHeap.Alias.MAY_ALIAS, "prefix object paths may overlap");
        check(AbstractHeap.alias(AbstractHeap.Location.unknownLocation(), length) == AbstractHeap.Alias.MAY_ALIAS,
                "unknown locations must never become no-alias");
        check(AbstractHeap.alias(object.unionField("left"), object.unionField("right")) == AbstractHeap.Alias.MAY_ALIAS,
                "different union members may overlap");
        AbstractHeap.Location allocation = AbstractHeap.Location.allocationSite("factory:line-12");
        check(allocation.summary(), "allocation-site locations must be marked as summaries");
        check(AbstractHeap.alias(allocation, allocation) == AbstractHeap.Alias.MAY_ALIAS,
                "one allocation site may summarize multiple runtime objects");
        AbstractHeap.Targets disjointA = AbstractHeap.Targets.of(length).join(AbstractHeap.Targets.of(item0));
        AbstractHeap.Targets disjointB = AbstractHeap.Targets.of(flags).join(AbstractHeap.Targets.of(item1));
        check(AbstractHeap.alias(disjointA, disjointB) == AbstractHeap.Alias.NO_ALIAS,
                "multi-target sets are disjoint only when every candidate pair is disjoint");
        AbstractHeap.Targets overlapping = disjointA.join(AbstractHeap.Targets.of(anyItem));
        check(AbstractHeap.alias(overlapping, disjointB) == AbstractHeap.Alias.MAY_ALIAS,
                "one overlapping candidate prevents a multi-target no-alias result");

        // A singleton points-to set permits a strong update.
        AbstractHeap.State strong = AbstractHeap.State.empty()
                .addressOf("p", length)
                .store("p", AbstractHeap.Values.atom("old"))
                .store("p", AbstractHeap.Values.atom("new"));
        check(strong.load("p").equals(AbstractHeap.Values.atom("new")), "singleton store must strongly update");
        AbstractHeap.State allocationSummary = AbstractHeap.State.empty()
                .addressOf("heap", allocation)
                .store("heap", AbstractHeap.Values.atom("old"))
                .store("heap", AbstractHeap.Values.atom("new"));
        check(allocationSummary.load("heap").top(),
                "allocation-site summary cannot support a precise load across distinct runtime instances");

        // A multi-target points-to set requires a weak update at every candidate cell.
        AbstractHeap.State weak = AbstractHeap.State.empty()
                .addressOf("p", length)
                .store("p", AbstractHeap.Values.atom("old"))
                .addTarget("p", flags)
                .store("p", AbstractHeap.Values.atom("new"));
        check(weak.load("p").atoms().containsAll(Set.of("old", "new")), "multi-target store must preserve old values");

        // An unknown write may affect every concrete cell; a later load must retain it.
        AbstractHeap.State unknownWrite = strong.havocPointer("external")
                .store("external", AbstractHeap.Values.atom("external-write"));
        check(unknownWrite.load("p").atoms().contains("external-write"), "unknown write must affect concrete reads conservatively");
        check(strong.havocAll().load("p").top(), "unmodeled effects must invalidate every later abstract read");

        AbstractHeap.State left = AbstractHeap.State.empty().addressOf("p", length);
        AbstractHeap.State right = AbstractHeap.State.empty().addressOf("p", flags);
        AbstractHeap.State joinLR = left.join(right);
        AbstractHeap.State joinRL = right.join(left);
        check(joinLR.equals(joinRL), "state join must be commutative");
        check(left.join(left).equals(left), "state join must be idempotent");
        check(left.lessOrEqual(joinLR) && right.lessOrEqual(joinLR), "join must be an upper bound");
        check(left.join(right).join(strong).equals(left.join(right.join(strong))), "state join must be associative");

        AbstractHeap.State missingPath = left.join(AbstractHeap.State.empty());
        check(missingPath.pointers().get("p").top(), "missing pointer binding on one path must become top");

        AbstractHeap.Targets growing = AbstractHeap.Targets.of(length)
                .join(AbstractHeap.Targets.of(flags));
        check(growing.widen(AbstractHeap.Targets.of(item0), 2).top(), "widening must cap finite target growth");
        check(AbstractHeap.Values.atom("a").widen(AbstractHeap.Values.atom("b"), 1).top(),
                "value widening must cap finite value growth");
        AbstractHeap.Targets widenedTargets = growing.widen(AbstractHeap.Targets.of(item0), 2);
        check(growing.lessOrEqual(widenedTargets) && AbstractHeap.Targets.of(item0).lessOrEqual(widenedTargets),
                "widening must be an upper bound of both inputs");

        // Exhaustively check the finite-set join laws over a small location universe.
        Set<AbstractHeap.Location> universe = Set.of(length, flags, item0);
        java.util.List<AbstractHeap.Targets> powerset = new java.util.ArrayList<>();
        powerset.add(AbstractHeap.Targets.bottom());
        for (AbstractHeap.Location a : universe) powerset.add(AbstractHeap.Targets.of(a));
        for (AbstractHeap.Targets a : powerset) {
            check(a.join(a).equals(a), "target join must be idempotent");
            for (AbstractHeap.Targets b : powerset) {
                check(a.join(b).equals(b.join(a)), "target join must be commutative");
                for (AbstractHeap.Targets c : powerset)
                    check(a.join(b).join(c).equals(a.join(b.join(c))), "target join must be associative");
            }
        }

        System.out.println("ABSTRACT HEAP CONTRACT: completed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
