package com.lixui.widget.container;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.PointerPressed;
import com.lixui.render.RenderManager;
import com.lixui.widget.DragSession;
import com.lixui.widget.DropZone;
import com.lixui.widget.FrameInfo;
import com.lixui.widget.Panel;
import com.lixui.widget.Widget;
import com.lixui.widget.WidgetInputEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A workspace of resizable, nested tab groups. Drag a tab to the center of another
 * group to join it, or to an edge of the content area to split it. Escape cancels a
 * transfer. Shift-drag creates a floating window inside the workspace. Moving a panel
 * reparents its content and may run detach and attach hooks.
 * Use the panel methods to manage content; the internal split and tab nodes are owned
 * by the workspace.
 */
public final class DockSpace extends Panel {
    /** Placement relative to a target tab group. */
    public enum Side {
        /** Join the target group as its selected tab. */
        CENTER,
        /** Create a pane to the left. */
        LEFT,
        /** Create a pane to the right. */
        RIGHT,
        /** Create a pane above the target. */
        TOP,
        /** Create a pane below the target. */
        BOTTOM
    }

    private static final String DRAG_KIND = "lixui.dock";
    private final Overlay overlay = new Overlay();
    private Widget root = new Group();
    private boolean closable;
    private final Map<Widget, String> ids = new IdentityHashMap<>();
    private final Map<String, Widget> panels = new HashMap<>();
    private boolean floatingDrag;

    /** Creates an empty workspace with movable tabs and closing disabled. */
    public DockSpace() {
        setClipToBounds(true);
        add(root);
        add(overlay);
    }

    /**
     * Adds a panel to the first group in layout order. The first tab is selected automatically.
     *
     * @param title title shown on the tab
     * @param content unattached panel content, used as its identity
     * @throws NullPointerException if either argument is null
     * @throws IllegalArgumentException if the content already belongs to a tree or would form a cycle
     */
    public void addPanel(String title, Widget content) {
        String id = title;
        for (int i = 2; panels.containsKey(id); i++) {
            id = title + "#" + i;
        }
        addPanel(id, title, content);
    }

    /**
     * Registers content with a persistent identifier independent of its title.
     *
     * @param id unique panel identifier
     * @param title visible tab text
     * @param content unattached panel
     * @throws NullPointerException if any argument is null
     * @throws IllegalArgumentException if the ID is taken or the panel cannot be attached
     */
    public void addPanel(String id, String title, Widget content) {
        if (panels.containsKey(Objects.requireNonNull(id))) {
            throw new IllegalArgumentException("Duplicate panel ID: " + id);
        }
        Widget first = root;
        while (first instanceof SplitPanel split) {
            first = split.first();
        }
        ((Group) first).addTab(title, Objects.requireNonNull(content, "content"));
        panels.put(id, content);
        ids.put(content, id);
    }

    /**
     * Moves a panel into a movable, resizable window within the workspace.
     *
     * @param content registered panel
     * @param bounds initial window geometry in workspace units
     * @return window containing the panel
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the panel is unknown or the bounds are empty
     */
    public Window floatPanel(Widget content, Rect bounds) {
        if (bounds.isEmpty()) {
            throw new IllegalArgumentException("Empty floating bounds.");
        }
        Group from = group(content);
        TabPanel.Tab tab = from.tab(content);
        from.removeTab(tab);
        collapse(from);
        Group group = new Group();
        group.addTab(tab.title(), tab.icon(), content);
        return floating(group, new Window.Placement(bounds, false, false, false));
    }

    /**
     * Captures split ratios, tab order, selection and floating window positions.
     *
     * @return immutable application-owned layout data
     */
    public DockLayout saveLayout() {
        List<DockLayout.Floating> windows = new ArrayList<>();
        for (Widget child : children()) {
            if (child instanceof Floating window) {
                windows.add(new DockLayout.Floating(window.savePlacement(), snapshot((Group) window.content())));
            }
        }
        return new DockLayout(snapshot(root), windows);
    }

    /**
     * Rebuilds the workspace with the currently registered panel instances.
     *
     * @param layout snapshot with exactly the registered IDs
     * @throws NullPointerException if the snapshot is null
     * @throws IllegalArgumentException if panel IDs differ
     */
    public void restoreLayout(DockLayout layout) {
        List<String> saved = layout.ids();
        if (saved.size() != panels.size() || !panels.keySet().containsAll(saved)) {
            throw new IllegalArgumentException("Layout and workspace panel IDs differ.");
        }
        Map<String, TabPanel.Tab> tabs = new HashMap<>();
        for (String id : saved) {
            Widget panel = panels.get(id);
            Group group = group(panel);
            TabPanel.Tab tab = group.tab(panel);
            tabs.put(id, tab);
            group.removeTab(tab);
        }
        removeAll();
        root = restore(layout.root(), tabs);
        add(root);
        add(overlay);
        for (DockLayout.Floating window : layout.floating()) {
            floating((Group) restore(window.tabs(), tabs), window.placement());
        }
    }

    private Widget restore(DockLayout.Node node, Map<String, TabPanel.Tab> tabs) {
        if (node instanceof DockLayout.Branch branch) {
            SplitPanel split = new SplitPanel(branch.axis());
            split.setMinimumPaneSize(54);
            split.setDividerPosition(branch.fraction());
            split.setFirst(restore(branch.first(), tabs));
            split.setSecond(restore(branch.second(), tabs));
            return split;
        }
        DockLayout.Tabs leaf = (DockLayout.Tabs) node;
        Group group = new Group();
        for (String id : leaf.ids()) {
            TabPanel.Tab tab = tabs.get(id);
            TabPanel.Tab added = group.addTab(tab.title(), tab.icon(), tab.content());
            if (id.equals(leaf.selected())) {
                group.select(added);
            }
        }
        return group;
    }

    private DockLayout.Node snapshot(Widget node) {
        if (node instanceof SplitPanel split) {
            return new DockLayout.Branch(split.orientation(), split.dividerPosition(),
                    snapshot(split.first()), snapshot(split.second()));
        }
        return snapshot((Group) node);
    }

    private DockLayout.Tabs snapshot(Group group) {
        return new DockLayout.Tabs(group.tabs().stream().map(tab -> ids.get(tab.content())).toList(),
                group.selected() == null ? null : ids.get(group.selected().content()));
    }

    private Window floating(Group group, Window.Placement placement) {
        Floating window = new Floating();
        window.setTitle(group.selected().title());
        group.setOnChange(tab -> window.setTitle(tab == null ? "" : tab.title()));
        window.setContent(group);
        window.restorePlacement(placement);
        insertChild(children().size() - 1, window);
        return window;
    }

    /**
     * Moves an existing panel to another group or splits a group in half.
     * The moving panel and target may share a group.
     *
     * @param content panel to move
     * @param target panel identifying the destination group
     * @param side desired position within the destination
     * @throws NullPointerException if any argument is null
     * @throws IllegalArgumentException if a panel is unknown or a floating target would be split
     */
    public void dock(Widget content, Widget target, Side side) {
        Objects.requireNonNull(side, "side");
        Group from = group(content);
        Group to = group(target);
        if (to.parent() instanceof Floating && side != Side.CENTER) {
            throw new IllegalArgumentException("Floating groups accept center docking only.");
        }
        TabPanel.Tab tab = from.tab(content);
        if (from == to && (side == Side.CENTER || from.tabs().size() == 1)) {
            from.select(tab);
            return;
        }
        from.removeTab(tab);
        collapse(from);
        Group destination = side == Side.CENTER ? to : split(to, side);
        destination.select(destination.addTab(tab.title(), tab.icon(), content));
        invalidateMeasure();
    }

    /**
     * Reveals a panel in its current group.
     *
     * @param content panel to select
     * @throws NullPointerException if the content is null
     * @throws IllegalArgumentException if the panel is outside this workspace
     */
    public void selectPanel(Widget content) {
        Group group = group(content);
        group.select(group.tab(content));
    }

    /**
     * Removes a panel and merges an empty group with its sibling.
     *
     * @param content panel to detach
     * @return true if this workspace contained the panel
     * @throws NullPointerException if the content is null
     */
    public boolean removePanel(Widget content) {
        if (!(content.parent() instanceof Group group) || group.owner() != this) {
            return false;
        }
        group.removeTab(group.tab(content));
        panels.remove(ids.remove(content));
        collapse(group);
        return true;
    }

    /**
     * Enables or hides the close buttons in existing and future groups.
     *
     * @param closable true to allow users to remove panels
     */
    public void setPanelsClosable(boolean closable) {
        this.closable = closable;
        updateClosing(root);
        for (Widget child : children()) {
            if (child instanceof Floating window) {
                updateClosing(window.content());
            }
        }
        invalidateMeasure();
    }

    /**
     * Sets the nearest divider surrounding the panel's group.
     *
     * @param content panel identifying a group
     * @param position fraction from the left or top, clamped to the available range
     * @throws NullPointerException if the content is null
     * @throws IllegalArgumentException if the panel is outside this workspace or the fraction is non-finite
     * @throws IllegalStateException if the workspace has no split
     */
    public void setDividerPosition(Widget content, float position) {
        if (!(group(content).parent() instanceof SplitPanel split)) {
            throw new IllegalStateException("The panel has no divider.");
        }
        split.setDividerPosition(position);
    }

    /** Fits the split tree and its nonblocking drop preview to the workspace. */
    @Override
    protected void onLayout() {
        root.layout(localBounds());
        for (Widget child : List.copyOf(children())) {
            if (child instanceof Floating window) {
                window.layout(window.bounds());
            }
        }
        overlay.layout(localBounds());
    }

    private Group group(Widget content) {
        if (content.parent() instanceof Group group && group.owner() == this) {
            return group;
        }
        throw new IllegalArgumentException("Expected a panel in this workspace.");
    }

    private void updateClosing(Widget node) {
        if (node instanceof Group group) {
            group.setTabsClosable(closable);
        } else if (node instanceof SplitPanel split) {
            updateClosing(split.first());
            updateClosing(split.second());
        }
    }

    private Group split(Group target, Side side) {
        boolean horizontal = side == Side.LEFT || side == Side.RIGHT;
        SplitPanel split = new SplitPanel(horizontal
                ? SplitPanel.Orientation.HORIZONTAL : SplitPanel.Orientation.VERTICAL);
        split.setMinimumPaneSize(54);
        Group created = new Group();
        replace(target, split);
        boolean before = side == Side.LEFT || side == Side.TOP;
        split.setFirst(before ? created : target);
        split.setSecond(before ? target : created);
        return created;
    }

    private void collapse(Group group) {
        if (group.selected() == null && group.parent() instanceof Floating window) {
            remove(window);
        }
        if (group.selected() == null && group.parent() instanceof SplitPanel split) {
            Widget sibling = split.first() == group ? split.second() : split.first();
            split.remove(sibling);
            replace(split, sibling);
        }
    }

    private void replace(Widget old, Widget replacement) {
        if (old == root) {
            remove(root);
            root = replacement;
            insertChild(0, root);
        } else {
            SplitPanel parent = (SplitPanel) old.parent();
            if (parent.first() == old) {
                parent.setFirst(replacement);
            } else {
                parent.setSecond(replacement);
            }
        }
    }

    private final class Group extends TabPanel {
        Group() {
            setClipToBounds(true);
            setTabsClosable(closable);
            setLayoutHiddenPages(false);
            setOnClose(tab -> {
                panels.remove(ids.remove(tab.content()));
                collapse(this);
            });
        }

        DockSpace owner() {
            return DockSpace.this;
        }

        Tab tab(Widget content) {
            for (Tab tab : tabs()) {
                if (tab.content() == content) {
                    return tab;
                }
            }
            throw new IllegalArgumentException("Unknown panel.");
        }

        @Override
        boolean beginTabTransfer(Widget source, Tab tab, Modifiers modifiers) {
            if (context() == null || context().isDragging()) {
                return false;
            }
            floatingDrag = modifiers.shift();
            context().startDrag(source, MouseButton.LEFT, DRAG_KIND, tab, tab.title());
            return true;
        }
    }

    private final class Floating extends Window {
        Floating() {
            setPinnable(false);
            setClosable(false);
            setScrollEnabled(false);
            setHorizontalScrollBarVisible(false);
            setVerticalScrollBarVisible(false);
            setSnapDistance(8);
            onCapture(WidgetInputEvent.class, event -> {
                if (event.input() instanceof PointerPressed) {
                    DockSpace.this.moveChild(this, DockSpace.this.children().size() - 2);
                }
            });
        }

        /** Keeps the header reachable and fits the tabs to the available body. */
        @Override
        protected void onLayout() {
            Rect area = DockSpace.this.localBounds();
            setPosition(Math.clamp(bounds().x(), 0, Math.max(0, area.width() - 48)),
                    Math.clamp(bounds().y(), 0, Math.max(0, area.height() - headerHeight())));
            super.onLayout();
            if (!isCollapsed()) {
                content().layout(new Rect(contentInsetLeft(), contentInsetTop(),
                        Math.max(0, bounds().width() - contentInsetLeft() - contentInsetRight()),
                        Math.max(0, bounds().height() - contentInsetTop() - contentInsetBottom())));
            }
        }
    }

    private record Drop(Group group, Side side, Rect preview) {
    }

    private final class Overlay extends DropZone {
        Overlay() {
            super(DRAG_KIND);
            setOnDrop((source, kind, payload) -> {
                Drop drop = destination();
                if (drop == null) {
                    return false;
                }
                TabPanel.Tab tab = (TabPanel.Tab) payload;
                if (floatingDrag) {
                    floatPanel(tab.content(), drop.preview());
                } else if (drop.group().selected() == null) {
                    Group from = group(tab.content());
                    from.removeTab(tab);
                    collapse(from);
                    drop.group().addTab(tab.title(), tab.icon(), tab.content());
                } else {
                    dock(tab.content(), drop.group().selected().content(), drop.side());
                }
                return true;
            });
        }

        /**
         * Intercepts only transfers originating in this workspace.
         *
         * @param x local horizontal pointer position
         * @param y local vertical pointer position
         * @return this overlay during a local transfer, otherwise null
         */
        @Override
        public Widget hitTest(float x, float y) {
            DragSession drag = context() == null ? null : context().dragSession();
            return drag != null && DRAG_KIND.equals(drag.kind()) && contains(x, y)
                    && drag.payload() instanceof TabPanel.Tab tab && tab.content() != null
                    && tab.content().parent() instanceof Group group && group.owner() == DockSpace.this
                    && group.indexOf(tab) >= 0 ? this : null;
        }

        /**
         * Highlights the proposed placement above the destination content.
         *
         * @param renderer active frame recorder
         * @param frame current frame timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            Drop drop = destination();
            if (drop != null) {
                Color accent = context().theme().primary();
                renderer.roundedRect(drop.preview(), 4, accent.withAlpha(0.24f));
                renderer.strokeRoundedRect(drop.preview(), 4, 2, Paint.solid(accent));
            }
        }

        private Drop destination() {
            if (!isDropAccepted()) {
                return null;
            }
            DragSession drag = context().dragSession();
            Point origin = absolutePosition();
            float x = drag.x() - origin.x();
            float y = drag.y() - origin.y();
            if (floatingDrag) {
                float w = Math.min(360, bounds().width());
                float h = Math.min(240, bounds().height());
                return new Drop(null, Side.CENTER, new Rect(Math.clamp(x - 48, 0, bounds().width() - w),
                        Math.clamp(y - 16, 0, bounds().height() - h), w, h));
            }
            List<Widget> siblings = DockSpace.this.children();
            for (int i = siblings.size() - 2; i > 0; i--) {
                if (siblings.get(i) instanceof Floating window && window.bounds().contains(x, y)) {
                    Group group = (Group) window.content();
                    return drag.source().parent() == group ? null : new Drop(group, Side.CENTER, window.bounds());
                }
            }
            Widget node = root;
            while (node instanceof SplitPanel split) {
                x -= split.bounds().x();
                y -= split.bounds().y();
                if (split.first().bounds().contains(x, y)) {
                    node = split.first();
                } else if (split.second().bounds().contains(x, y)) {
                    node = split.second();
                } else {
                    return null;
                }
            }
            Group target = (Group) node;
            float w = target.bounds().width();
            float h = target.bounds().height();
            Point position = target.absolutePosition();
            float left = position.x() - origin.x();
            float top = position.y() - origin.y();
            Side side = target.selected() == null ? Side.CENTER
                    : placement(target, x - target.bounds().x(), y - target.bounds().y());
            if (drag.source().parent() == target && (side == Side.CENTER || target.tabs().size() == 1)) {
                return null;
            }
            Rect preview = switch (side) {
                case CENTER -> new Rect(left, top, w, h);
                case LEFT -> new Rect(left, top, w / 2, h);
                case RIGHT -> new Rect(left + w / 2, top, w / 2, h);
                case TOP -> new Rect(left, top, w, h / 2);
                case BOTTOM -> new Rect(left, top + h / 2, w, h / 2);
            };
            return new Drop(target, side, preview);
        }

        private Side placement(Group target, float x, float y) {
            if (y < target.tabHeight()) {
                return Side.CENTER;
            }
            float u = x / target.bounds().width();
            float v = (y - target.tabHeight()) / (target.bounds().height() - target.tabHeight());
            float horizontal = Math.min(u, 1 - u);
            float vertical = Math.min(v, 1 - v);
            if (Math.min(horizontal, vertical) >= 0.25f) {
                return Side.CENTER;
            }
            if (horizontal < vertical) {
                return u < 0.5f ? Side.LEFT : Side.RIGHT;
            }
            return v < 0.5f ? Side.TOP : Side.BOTTOM;
        }
    }
}
