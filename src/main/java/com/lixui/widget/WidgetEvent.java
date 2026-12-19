package com.lixui.widget;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** A single-use notification routed along the original widget path before the default action. */
public class WidgetEvent {
    /** Position of a listener in the event route. */
    public enum Phase {
        /** Ancestors from root to parent. */
        CAPTURE,
        /** The originating widget. */
        TARGET,
        /** Ancestors from parent to root. */
        BUBBLE
    }

    private final Widget target;
    private Widget current;
    private Phase phase;
    private boolean consumed;

    /**
     * Creates a notification for a widget.
     *
     * @param target original source of the event
     * @throws NullPointerException if the target is null
     */
    protected WidgetEvent(Widget target) {
        this.target = Objects.requireNonNull(target, "target");
    }

    /**
     * Returns the source throughout propagation.
     *
     * @return widget that initiated the event
     */
    public final Widget target() {
        return target;
    }

    /**
     * Returns the widget receiving the event.
     *
     * @return current listener owner, or null outside dispatch
     */
    public final Widget currentTarget() {
        return current;
    }

    /**
     * Returns the propagation phase.
     *
     * @return current or last phase, or null before dispatch
     */
    public final Phase phase() {
        return phase;
    }

    /** Stops further listeners and suppresses the pending default action. */
    public final void consume() {
        consumed = true;
    }

    /**
     * Reports whether propagation was stopped.
     *
     * @return true after a call to consume
     */
    public final boolean isConsumed() {
        return consumed;
    }

    /**
     * Delivers the event synchronously. Removing the target from its original tree ends dispatch.
     *
     * @return true if the default action should be skipped
     * @throws IllegalStateException if this event was already dispatched
     */
    public final boolean dispatch() {
        if (phase != null) {
            throw new IllegalStateException("An event can only be dispatched once.");
        }
        UiContext owner = target.context();
        List<Widget> path = new ArrayList<>();
        for (Widget node = target; node != null; node = node.parent()) {
            path.add(node);
        }
        try {
            for (int i = path.size() - 1; i >= 0 && !consumed; i--) {
                deliver(path, i, owner, true);
            }
            for (int i = 0; i < path.size() && !consumed; i++) {
                deliver(path, i, owner, false);
            }
            return consumed;
        } finally {
            current = null;
        }
    }

    private void deliver(List<Widget> path, int index, UiContext owner, boolean capture) {
        current = path.get(index);
        phase = index == 0 ? Phase.TARGET : capture ? Phase.CAPTURE : Phase.BUBBLE;
        if (current.deliver(this, capture)) {
            if (target.context() != owner) {
                consume();
            }
            for (int i = 1; i < path.size(); i++) {
                if (path.get(i - 1).parent() != path.get(i)) {
                    consume();
                    break;
                }
            }
        }
    }
}
