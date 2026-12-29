package org.jruby.runtime.opto;

import java.lang.invoke.SwitchPoint;
import java.lang.ref.Reference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;

/**
 * SwitchPoint that is invalidated together with the ones it was {@link #link linked} from,
 * so a single guard can stand for a whole chain (e.g. every module a method lookup walked).
 *
 * @implNote We're assuming linking and invalidation are both rare (lookup misses and hierarchy changes),
 * so one lock guards the dependents of all linked switch points (both operations span several of them)
 */
public final class LinkedSwitchPoint extends SwitchPoint {
    private static final Object LOCK = new Object();

    private static final int PRUNE_MIN = 16;

    private final LinkedSwitchPoint parent, source;
    private final Reference<?> owner; // once GCd nothing guards on this anymore

    private ArrayList<LinkedSwitchPoint> dependents;
    private int pruneAt = PRUNE_MIN;

    LinkedSwitchPoint() {
        this(null, null, null);
    }

    private LinkedSwitchPoint(LinkedSwitchPoint parent, LinkedSwitchPoint source, Reference<?> owner) {
        this.parent = parent;
        this.source = source;
        this.owner = owner;
    }

    /**
     * @param parent switch point to link to
     * @param source switch point to link to
     * @param owner referent of whatever guards on the result (e.g. the receiver class), dead links get pruned
     * @return a new switch point invalidated when parent or source is
     */
    public static LinkedSwitchPoint link(LinkedSwitchPoint parent, LinkedSwitchPoint source, Reference<?> owner) {
        LinkedSwitchPoint linked = new LinkedSwitchPoint(parent, source, owner);

        synchronized (LOCK) {
            if (parent.hasBeenInvalidated() || source.hasBeenInvalidated()) {
                SwitchPoint.invalidateAll(new SwitchPoint[] { linked });
            } else {
                parent.addDependent(linked);
                source.addDependent(linked);
            }
        }

        return linked;
    }

    public boolean isLinkOf(LinkedSwitchPoint parent, LinkedSwitchPoint source) {
        return this.parent == parent && this.source == source;
    }

    /**
     * Invalidate this and everything linked from it, in one batch.
     */
    public void invalidate() {
        synchronized (LOCK) {
            if (hasBeenInvalidated()) return;

            HashSet<LinkedSwitchPoint> invalidated = new HashSet<>();
            ArrayDeque<LinkedSwitchPoint> pending = new ArrayDeque<>();
            pending.push(this);
            while (!pending.isEmpty()) {
                LinkedSwitchPoint next = pending.pop();
                if (next.hasBeenInvalidated() || !invalidated.add(next)) continue;

                if (next.dependents != null) {
                    next.dependents.forEach(pending::push);
                    next.dependents = null;
                }
            }

            SwitchPoint.invalidateAll(invalidated.toArray(new SwitchPoint[invalidated.size()]));
        }
    }

    private void addDependent(final LinkedSwitchPoint linked) {
        ArrayList<LinkedSwitchPoint> dependents = this.dependents;
        if (dependents == null) {
            this.dependents = dependents = new ArrayList<>(4);
        } else if (dependents.size() >= pruneAt) {
            dependents.removeIf(LinkedSwitchPoint::isDead);
            pruneAt = Math.max(PRUNE_MIN, dependents.size() * 2);
        }
        dependents.add(linked);
    }

    private boolean isDead() {
        return hasBeenInvalidated() || owner.refersTo(null);
    }

    /**
     * Hands out a {@link LinkedSwitchPoint} root until invalidated, then a fresh one.
     */
    public static final class Invalidator {
        private LinkedSwitchPoint switchPoint;

        public synchronized LinkedSwitchPoint getSwitchPoint() {
            final LinkedSwitchPoint switchPoint = this.switchPoint;
            return switchPoint == null || switchPoint.hasBeenInvalidated() ?
                    this.switchPoint = new LinkedSwitchPoint() : switchPoint;
        }

        public synchronized void invalidate() {
            final LinkedSwitchPoint switchPoint = this.switchPoint;
            if (switchPoint != null) {
                this.switchPoint = null;
                switchPoint.invalidate();
            }
        }
    }
}
