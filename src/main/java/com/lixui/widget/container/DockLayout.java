package com.lixui.widget.container;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Immutable workspace snapshot containing stable panel IDs and no widget references.
 *
 * @param root docked split tree
 * @param floating floating windows from back to front
 */
public record DockLayout(Node root, List<Floating> floating) {
    /**
     * Copies the window order and verifies that every panel occurs once.
     *
     * @param root docked layout, possibly an empty tab group
     * @param floating detached groups in stacking order
     * @throws NullPointerException if a node or list is null
     * @throws IllegalArgumentException if a panel ID is repeated
     */
    public DockLayout {
        floating = List.copyOf(floating);
        List<String> ids = collect(root, floating);
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Repeated panel ID.");
        }
    }

    /** A layout branch or a group of tabs. */
    public sealed interface Node permits Branch, Tabs {
    }

    /**
     * A pair of panels divided along an axis.
     *
     * @param axis direction of the split
     * @param fraction position of the divider from the start
     * @param first left or upper node
     * @param second right or lower node
     */
    public record Branch(SplitPanel.Orientation axis, float fraction, Node first, Node second) implements Node {
        /**
         * Checks both child nodes and the divider position.
         *
         * @param axis split direction
         * @param fraction normalized divider position
         * @param first left or upper subtree
         * @param second right or lower subtree
         * @throws NullPointerException if any reference is null
         * @throws IllegalArgumentException if a child is empty or the divider lies outside zero to one
         */
        public Branch {
            Objects.requireNonNull(axis);
            Objects.requireNonNull(first);
            Objects.requireNonNull(second);
            if (!(fraction >= 0 && fraction <= 1) || first instanceof Tabs a && a.ids().isEmpty()
                    || second instanceof Tabs b && b.ids().isEmpty()) {
                throw new IllegalArgumentException("Invalid split.");
            }
        }
    }

    /**
     * Ordered tabs and selection.
     *
     * @param ids panel identifiers
     * @param selected active identifier or null for an empty root
     */
    public record Tabs(List<String> ids, String selected) implements Node {
        /**
         * Copies tab order and verifies the active identifier.
         *
         * @param ids identifiers in display order
         * @param selected identifier of the active panel
         * @throws NullPointerException if the list or any ID is null
         * @throws IllegalArgumentException if selection is inconsistent
         */
        public Tabs {
            ids = List.copyOf(ids);
            if (selected == null ? !ids.isEmpty() : !ids.contains(selected)) {
                throw new IllegalArgumentException("Invalid tab selection.");
            }
        }
    }

    /**
     * A group detached from the split tree.
     *
     * @param placement window state in workspace coordinates
     * @param tabs nonempty group
     */
    public record Floating(Window.Placement placement, Tabs tabs) {
        /**
         * Checks that the window contains at least one panel.
         *
         * @param placement saved geometry
         * @param tabs saved contents
         * @throws NullPointerException if either argument is null
         * @throws IllegalArgumentException if the group is empty
         */
        public Floating {
            Objects.requireNonNull(placement);
            if (tabs.ids().isEmpty()) {
                throw new IllegalArgumentException("Empty floating group.");
            }
        }
    }

    List<String> ids() {
        return collect(root, floating);
    }

    private static List<String> collect(Node root, List<Floating> floating) {
        List<String> ids = new ArrayList<>();
        append(root, ids);
        floating.forEach(window -> ids.addAll(window.tabs().ids()));
        return ids;
    }

    private static void append(Node node, List<String> ids) {
        if (node instanceof Branch branch) {
            append(branch.first(), ids);
            append(branch.second(), ids);
        } else {
            ids.addAll(((Tabs) node).ids());
        }
    }
}
