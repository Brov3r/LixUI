package com.lixui.widget;

import com.lixui.animation.Animator;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.input.event.CharTyped;
import com.lixui.input.event.FocusChanged;
import com.lixui.input.event.InputEvent;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.KeyReleased;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.PointerEntered;
import com.lixui.input.event.PointerExited;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.input.event.PointerScrolled;
import com.lixui.input.event.TextComposition;
import com.lixui.platform.Cursor;
import com.lixui.platform.UiPlatform;
import com.lixui.render.Antialiasing;
import com.lixui.render.RenderBackend;
import com.lixui.render.RenderManager;
import com.lixui.render.Viewport;
import com.lixui.text.Font;
import com.lixui.theme.Theme;
import com.lixui.widget.tooltip.TooltipSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Registers an input queue and a render backend, owns top-level widgets, and drives their logic,
 * layout and drawing.
 * Widgets added to this manager have no parent and are positioned relative to the viewport. Add a
 * widget to another widget to build a hierarchy with parent-relative coordinates.
 * Top-level widgets are drawn in insertion order and hit-tested in reverse order, so the last
 * widget is visually on top. Added widgets receive a shared {@link UiContext} and are detached
 * when removed or when the manager is closed. Instances are single-threaded and are intended to be
 * updated once per frame.
 * Window focus loss preserves widget focus but suppresses input until focus returns.
 */
public final class WidgetManager implements AutoCloseable {
    private static final float DRAG_THRESHOLD = 4;
    private static final float CLICK_SLOP = 4;
    private static final double DOUBLE_CLICK_SECONDS = 0.4;
    private static final double LONG_PRESS_SECONDS = 0.5;

    private final InputState input;
    private final RenderManager renderer;
    private final UiContext context;
    private final CommandRegistry commands = new CommandRegistry();
    private final List<Widget> widgets = new ArrayList<>();
    private final List<Widget> overlays = new ArrayList<>();
    private final List<Widget> widgetView = Collections.unmodifiableList(widgets);
    private List<Widget> widgetSnapshot = List.of();
    private final EnumMap<MouseButton, Widget> captures = new EnumMap<>(MouseButton.class);
    private final EnumMap<MouseButton, PressState> presses = new EnumMap<>(MouseButton.class);
    private final EnumMap<MouseButton, Boolean> buttonOwners = new EnumMap<>(MouseButton.class);
    private final EnumMap<Key, Boolean> keyOwners = new EnumMap<>(Key.class);
    private final TooltipOverlay tooltips = new TooltipOverlay();
    private Viewport appliedViewport;
    private Widget hovered;
    private Widget focused;
    private Widget lastClickTarget;
    private MouseButton lastClickButton;
    private FrameInfo frame = FrameInfo.ZERO;
    private float pointerX;
    private float pointerY;
    private float lastClickX;
    private float lastClickY;
    private double eventTime;
    private double lastClickTime = Double.NEGATIVE_INFINITY;
    private TooltipSettings tooltipSettings = TooltipSettings.defaults();
    private boolean tooltipsEnabled = true;
    private boolean pointerInside;
    private boolean pointerExited;
    private boolean windowFocused = true;
    private long focusRevision;
    private long hoverRevision;
    private boolean closed;
    private boolean updating;
    private boolean layingOut;
    private boolean rendering;

    /**
     * Creates a manager for the supplied input queue and backend without clipboard or cursor
     * integration.
     *
     * @param input queue drained by {@link #update(float)}
     * @param backend backend that receives completed draw lists
     * @throws NullPointerException if {@code input} or {@code backend} is null
     */
    public WidgetManager(InputState input, RenderBackend backend) {
        this(input, backend, UiPlatform.NONE);
    }

    /**
     * Creates a manager for the supplied input queue, backend and platform adapter.
     *
     * @param input queue drained by {@link #update(float)}
     * @param backend backend that receives completed draw lists
     * @param platform host adapter used for clipboard access, cursor changes and URI opening
     * @throws NullPointerException if any argument is null
     */
    public WidgetManager(InputState input, RenderBackend backend, UiPlatform platform) {
        this.input = Objects.requireNonNull(input, "input");
        renderer = new RenderManager(Objects.requireNonNull(backend, "backend"));
        renderer.setScaleAwareRasterization(true);
        context = new UiContext(renderer, Objects.requireNonNull(platform, "platform"), this);
    }

    /**
     * Returns the drawing manager used by widgets and custom draw code.
     *
     * @return the render manager registered with this widget manager
     */
    public RenderManager renderer() {
        return renderer;
    }

    /**
     * Returns the context shared by all attached widgets.
     *
     * @return the manager context
     */
    public UiContext context() {
        return context;
    }

    /**
     * Returns global commands for this UI. Focused controls take precedence; modal windows
     * and controls reserving keyboard input suppress global shortcuts.
     *
     * @return this manager's independent command registry
     */
    public CommandRegistry commands() {
        return commands;
    }

    /**
     * Selects smoothing for bundled icons and refreshes icons managed by attached widgets.
     * Caller-owned textures keep the settings they were created with.
     *
     * @param enabled true for antialiased edges and linear sampling (the default)
     * @throws IllegalStateException if the manager is closed
     */
    public void setIconSmoothing(boolean enabled) {
        ensureOpen();
        if (context.iconSmoothing() != enabled) {
            context.setIconSmoothing(enabled);
            notifyContextChanged();
        }
    }

    /**
     * Returns the animator that advances with every {@link #update(float)} call.
     *
     * @return the shared animator
     * @throws IllegalStateException if the manager is closed
     */
    public Animator animator() {
        ensureOpen();
        return context.animator();
    }

    /**
     * Replaces the active theme and notifies every attached widget.
     * Nothing happens when the theme is equal to the current one.
     *
     * @param theme new theme
     * @throws NullPointerException if {@code theme} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void setTheme(Theme theme) {
        Objects.requireNonNull(theme, "theme");
        ensureOpen();
        if (context.theme().equals(theme)) {
            return;
        }
        context.setTheme(theme);
        notifyContextChanged();
    }

    /**
     * Replaces the font used by widgets when no explicit font is supplied and notifies every
     * attached widget.
     *
     * @param font default font
     * @throws NullPointerException if {@code font} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void setDefaultFont(Font font) {
        Objects.requireNonNull(font, "font");
        ensureOpen();
        if (context.defaultFont() == font) {
            return;
        }
        context.setDefaultFont(font);
        notifyContextChanged();
    }

    /**
     * Returns the current antialiasing setting used by widget drawing.
     *
     * @return the current antialiasing setting
     */
    public Antialiasing antialiasing() {
        return renderer.antialiasing();
    }

    /**
     * Reports whether tooltips are shown for hovered widgets.
     *
     * @return true when tooltips are enabled
     */
    public boolean areTooltipsEnabled() {
        return tooltipsEnabled;
    }

    /**
     * Enables or disables tooltips for every widget.
     * Disabling hides a visible tooltip immediately; assignments and per-widget settings are kept.
     *
     * @param enabled true to show tooltips
     * @throws IllegalStateException if the manager is closed
     */
    public void setTooltipsEnabled(boolean enabled) {
        ensureOpen();
        tooltipsEnabled = enabled;
        if (!enabled) {
            tooltips.hide();
        }
    }

    /**
     * Returns the manager tooltip defaults used when a widget has no local override.
     *
     * @return the current tooltip settings
     */
    public TooltipSettings tooltipSettings() {
        return tooltipSettings;
    }

    /**
     * Replaces the manager tooltip defaults.
     *
     * @param settings new tooltip settings
     * @throws NullPointerException if {@code settings} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void setTooltipSettings(TooltipSettings settings) {
        Objects.requireNonNull(settings, "settings");
        ensureOpen();
        tooltipSettings = settings;
    }

    /**
     * Sets tessellation quality and geometry feathering for widget drawing.
     * Smoothing does not depend on MSAA being enabled in the host window.
     *
     * @param antialiasing antialiasing setting
     * @throws NullPointerException if {@code antialiasing} is null
     */
    public void setAntialiasing(Antialiasing antialiasing) {
        renderer.setAntialiasing(antialiasing);
    }

    /**
     * Returns the top-level widgets in drawing order.
     *
     * @return an unmodifiable view of the top-level widgets
     */
    public List<Widget> widgets() {
        return widgetView;
    }

    /**
     * Adds a top-level widget.
     * The widget must not already have a parent or belong to a manager.
     *
     * @param widget widget to add
     * @return this manager
     * @throws NullPointerException if {@code widget} is null
     * @throws IllegalArgumentException if the widget has a parent or is already attached to a manager
     * @throws IllegalStateException if the manager is closed
     */
    public WidgetManager add(Widget widget) {
        Objects.requireNonNull(widget, "widget");
        ensureOpen();
        if (widget.parent() != null) {
            throw new IllegalArgumentException("Only widgets without a parent can be added.");
        }
        if (widget.context() != null || Widget.indexOfIdentity(widgets, widget) >= 0) {
            throw new IllegalArgumentException("Widget is already registered.");
        }
        widgets.add(widget);
        widgetSnapshot = null;
        try {
            widget.attach(context);
        } catch (RuntimeException | Error exception) {
            widgets.removeIf(candidate -> candidate == widget);
            widgetSnapshot = null;
            try {
                pruneInteraction();
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != exception) {
                    exception.addSuppressed(cleanupFailure);
                }
            }
            throw exception;
        }
        return this;
    }

    /**
     * Removes a top-level widget.
     * Hover, focus and pointer capture that refer to the removed subtree are cleared.
     *
     * @param widget widget to remove
     * @return true when the widget was registered
     * @throws NullPointerException if {@code widget} is null
     * @throws RuntimeException the first cleanup failure, after interaction state is pruned
     * @throws Error the first cleanup failure when it is an error, after interaction state is pruned
     */
    public boolean remove(Widget widget) {
        Objects.requireNonNull(widget, "widget");
        for (int index = 0; index < widgets.size(); index++) {
            if (widgets.get(index) == widget) {
                widgets.remove(index);
                widgetSnapshot = null;
                Throwable failure = null;
                try {
                    widget.detach();
                } catch (RuntimeException | Error exception) {
                    failure = exception;
                }
                try {
                    pruneInteraction();
                } catch (RuntimeException | Error exception) {
                    failure = Widget.recordFailure(failure, exception);
                }
                if (failure != null) {
                    Widget.rethrowFailure(failure);
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Sets the logical viewport and delegates the physical viewport to the backend.
     * Attached widgets are notified only when the viewport differs from the last applied one.
     *
     * @param viewport target viewport
     * @throws NullPointerException if {@code viewport} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void resize(Viewport viewport) {
        Objects.requireNonNull(viewport, "viewport");
        ensureOpen();
        renderer.resize(viewport);
        if (viewport.equals(appliedViewport)) {
            return;
        }
        context.setViewport(viewport);
        notifyContextChanged();
        appliedViewport = viewport;
    }

    /**
     * Returns the logical viewport used by widgets.
     *
     * @return the current logical viewport, or an empty rectangle before the first resize
     */
    public Rect viewport() {
        return renderer.viewport();
    }

    /**
     * Runs a layout pass over every top-level widget and its subtree.
     * Top-level widgets with {@link Widget#isFillViewport()} cover the viewport, auto-sized widgets
     * are measured against it at their current position, and all others keep their current bounds.
     * Containers rearrange their children through {@link Widget#layout(Rect)}.
     * Visible top-level widgets that end up completely outside the viewport are removed, because the
     * user cannot reach them anymore.
     * {@link #render()} calls this method automatically before drawing.
     *
     * @throws IllegalStateException if the manager is closed or a layout pass is already in progress
     */
    public void layout() {
        ensureOpen();
        if (layingOut) {
            throw new IllegalStateException("Recursive layout is not supported.");
        }
        layingOut = true;
        try {
            layoutWidgets();
        } finally {
            layingOut = false;
        }
    }

    private void layoutWidgets() {
        Rect viewport = renderer.viewport();
        for (Widget widget : widgetSnapshot()) {
            if (widget.context() != context) {
                continue;
            }
            if (!viewport.isEmpty() && widget.isFillViewport()) {
                widget.layout(viewport);
            } else if (!viewport.isEmpty() && widget.isAutoSize()) {
                widget.layout(new Rect(widget.bounds().x(), widget.bounds().y(),
                        viewport.width(), viewport.height()));
            } else {
                widget.layout(widget.bounds());
            }
        }
        pruneOffscreenWidgets(viewport);
        refreshDragTarget();
        updateHover();
        refreshCursor();
    }

    /**
     * Removes visible top-level widgets that lie completely outside the viewport.
     * Bounds are final after the layout pass, so a widget that cannot be reached or shown is
     * meaningless and would only keep resources alive.
     */
    private void pruneOffscreenWidgets(Rect viewport) {
        if (viewport.isEmpty()) {
            return;
        }
        Throwable failure = null;
        for (Widget widget : widgetSnapshot()) {
            if (widget.context() != context || !widget.isVisible() || widget.bounds().isEmpty()
                    || !widget.bounds().intersect(viewport).isEmpty()) {
                continue;
            }
            try {
                widget.onOffscreen();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
            try {
                remove(widget);
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    /**
     * Returns timing information for the current frame.
     * The value advances on each {@link #update(float)} call and is also passed to widget drawing.
     *
     * @return the current frame timing, or {@link FrameInfo#ZERO} before the first update
     */
    public FrameInfo frame() {
        return frame;
    }

    /**
     * Drains queued input events, then updates every top-level widget and its children.
     *
     * @param deltaSeconds elapsed time in seconds
     * @throws IllegalArgumentException if {@code deltaSeconds} is negative or non-finite
     * @throws IllegalStateException if the manager is closed or an update is already in progress
     */
    public void update(float deltaSeconds) {
        ensureOpen();
        if (updating) {
            throw new IllegalStateException("Recursive updates are not supported.");
        }
        updating = true;
        try {
            updateWidgets(deltaSeconds);
        } finally {
            updating = false;
        }
    }

    private void updateWidgets(float deltaSeconds) {
        frame = new FrameInfo(deltaSeconds, frame.elapsedSeconds() + deltaSeconds, frame.frameIndex() + 1);
        eventTime = frame.elapsedSeconds();
        pruneInteraction();
        InputEvent event;
        while (!closed && (event = input.poll()) != null) {
            dispatch(event);
        }
        if (closed) {
            return;
        }
        context.updateAnimations(deltaSeconds);
        context.runTasks();
        updatePresses();
        for (Widget widget : widgetSnapshot()) {
            if (widget.context() == context) {
                widget.update(frame);
            }
        }
        refreshDragTarget();
        updateHover();
        if (tooltipsEnabled) {
            tooltips.update(hovered, frame, pointerX, pointerY, tooltipSettings);
        }
        refreshCursor();
    }

    /**
     * Dispatches a single input event without draining the registered queue.
     * Invalid character and pointer samples are ignored. A release with invalid coordinates
     * cancels the corresponding capture without triggering a click or drop.
     *
     * @param event event to dispatch
     * @throws NullPointerException if {@code event} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void handle(InputEvent event) {
        Objects.requireNonNull(event, "event");
        ensureOpen();
        pruneInteraction();
        dispatch(event);
    }

    /**
     * Dispatches one event synchronously and tells the host whether to suppress its own handler.
     * Use this for the entire input stream instead of also queueing the same events. Each release
     * belongs to the side that received its press, even if a dialog closed or focus changed.
     * Window focus and pointer enter/leave notifications are shared with the host.
     *
     * @param event input event in logical viewport units
     * @return true if the host should skip this event
     * @throws IllegalStateException if the manager is closed
     * @throws NullPointerException if the event is null
     */
    public boolean processInput(InputEvent event) {
        Objects.requireNonNull(event, "event");
        ensureOpen();
        pruneInteraction();
        if (event instanceof FocusChanged || !windowFocused) {
            dispatch(event);
            return false;
        }
        boolean modal = hasModal();
        if (event instanceof PointerPressed press) {
            boolean owned = modal || finite(press.x(), press.y()) && blocksPointer(press.x(), press.y());
            buttonOwners.put(press.button(), owned);
            dispatch(event);
            return owned;
        }
        if (event instanceof PointerReleased release) {
            Boolean owner = buttonOwners.remove(release.button());
            boolean owned = owner != null ? owner : modal || captures.containsKey(release.button());
            dispatch(event);
            return owned;
        }
        if (event instanceof KeyPressed press) {
            Boolean previous = press.repeat() ? keyOwners.get(press.key()) : null;
            if (previous != null) {
                if (previous) {
                    dispatch(event);
                }
                return previous;
            }
            boolean reserved = modal || keyboardReserved();
            boolean owned = dispatch(event) || reserved;
            keyOwners.put(press.key(), owned);
            return owned;
        }
        if (event instanceof KeyReleased release) {
            Boolean owner = keyOwners.remove(release.key());
            if (Boolean.FALSE.equals(owner)) {
                return false;
            }
            boolean reserved = owner != null || modal || keyboardReserved();
            return dispatch(event) || reserved;
        }
        if (event instanceof CharTyped || event instanceof TextComposition) {
            boolean reserved = modal || keyboardReserved();
            return dispatch(event) || reserved;
        }
        if (event instanceof PointerScrolled) {
            boolean reserved = modal || !captures.isEmpty() || buttonOwners.containsValue(true);
            return dispatch(event) || reserved;
        }
        dispatch(event);
        return event instanceof PointerMoved && (modal || wantsMouse());
    }

    /**
     * Reports whether the UI owns pointer motion at the last dispatched position.
     *
     * @return true during a UI drag, over UI, or while a modal is open
     */
    public boolean wantsMouse() {
        return !closed && windowFocused && (hasModal() || !captures.isEmpty()
                || buttonOwners.containsValue(true) || !buttonOwners.containsValue(false) && hovered != null);
    }

    /**
     * Reports whether the host should suspend general keyboard shortcuts.
     * Individual navigation and activation keys can also be consumed by {@link #processInput(InputEvent)}.
     *
     * @return true during modal interaction, editing or shortcut capture
     */
    public boolean wantsKeyboard() {
        return !closed && windowFocused && (hasModal() || keyboardReserved());
    }

    /**
     * Reports whether the focused editor requests text or input method events.
     *
     * @return true for an interactive, writable text target in the active window
     */
    public boolean wantsTextInput() {
        return !closed && windowFocused && focused != null && isInteractive(focused) && focused.acceptsTextInput();
    }

    private boolean keyboardReserved() {
        return focused != null && isInteractive(focused) && focused.reservesKeyboard();
    }

    private boolean hasModal() {
        for (int i = widgets.size() - 1; i >= 0; i--) {
            Widget widget = widgets.get(i);
            if (widget.blocksHostInput() && isInteractive(widget)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lays out, draws every top-level widget and submits the completed list to the backend.
     * Widgets receive the current {@link #frame()} in their draw callbacks.
     *
     * @throws IllegalStateException if the viewport has not been set with
     *                               {@link #resize(Viewport)}, the manager is closed or rendering is recursive
     */
    public void render() {
        ensureOpen();
        if (rendering) {
            throw new IllegalStateException("Recursive rendering is not supported.");
        }
        rendering = true;
        try {
            pruneInteraction();
            layout();
            ensureOpen();
            renderer.begin();
        } catch (RuntimeException | Error exception) {
            rendering = false;
            throw exception;
        }
        try {
            for (Widget widget : widgetSnapshot()) {
                if (widget.context() == context && widget.parent() == null) {
                    if (widget.isAlwaysOnTop()) {
                        overlays.add(widget);
                    } else {
                        widget.draw(renderer, frame);
                    }
                }
            }
            for (Widget overlay : overlays) {
                if (overlay.context() == context && overlay.parent() == null) {
                    overlay.draw(renderer, frame);
                }
            }
            if (tooltipsEnabled) {
                tooltips.draw(renderer, frame, pointerX, pointerY);
            }
            renderer.end();
        } catch (RuntimeException | Error exception) {
            renderer.abort();
            throw exception;
        } finally {
            overlays.clear();
            rendering = false;
        }
    }

    /**
     * Detaches every widget and releases resources created through the manager context.
     * Hover, focus and pointer captures are cleared. The render backend and platform adapter are
     * owned by the host and are not closed by this method.
     *
     * @throws RuntimeException the first cleanup failure, after the remaining resources have been
     *                          released
     * @throws Error the first cleanup failure when it is an error, after the remaining resources have
     *               been released
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Throwable failure = null;
        try {
            clearCaptures();
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        try {
            tooltips.hide();
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        try {
            clearHover();
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        try {
            focus(null);
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        resetClickSequence();
        pointerInside = false;
        pointerExited = false;
        for (Widget widget : widgetSnapshot()) {
            try {
                widget.detach();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        widgets.clear();
        widgetSnapshot = List.of();
        try {
            context.close();
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    /**
     * Returns the widget currently under the pointer.
     *
     * @return the hovered widget, or null when the pointer is outside
     */
    public Widget hovered() {
        return hovered;
    }

    /**
     * Reports whether UI currently owns the pointer at the supplied viewport position.
     * Hosts should skip their own hit testing and click handling while this method returns true,
     * then pass the same event to {@link #handle(InputEvent)}. The check also covers an active
     * pointer capture, so a drag that leaves the UI still blocks the host until release.
     *
     * @param x horizontal viewport coordinate in logical UI units
     * @param y vertical viewport coordinate in logical UI units
     * @return true when a visible, enabled widget or an active pointer capture would handle the input
     * @throws IllegalArgumentException if a coordinate is non-finite
     */
    public boolean blocksPointer(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Pointer coordinates must be finite.");
        }
        if (closed) {
            return false;
        }
        return !captures.isEmpty() || hitTest(x, y) != null;
    }

    /**
     * Moves the top-level ancestor of a widget to the top of its stacking layer.
     * Always-on-top widgets stay above regular widgets regardless of this call.
     *
     * @param widget registered widget
     * @return this manager for chaining
     * @throws NullPointerException if {@code widget} is null
     * @throws IllegalArgumentException if the widget does not belong to this manager
     * @throws IllegalStateException if the manager is closed
     */
    public WidgetManager bringToFront(Widget widget) {
        Objects.requireNonNull(widget, "widget");
        ensureOpen();
        Widget top = topLevel(widget);
        if (top.context() != context || Widget.indexOfIdentity(widgets, top) < 0) {
            throw new IllegalArgumentException("Widget is not registered with this manager.");
        }
        moveToFront(top);
        return this;
    }

    /**
     * Returns the widget that owns keyboard focus.
     *
     * @return the focused widget, or null when nothing is focused
     */
    public Widget focused() {
        return focused;
    }

    /**
     * Moves keyboard focus to the supplied widget or clears it.
     * The widget must belong to a registered top-level subtree.
     *
     * @param widget widget to focus, or null to clear focus
     * @throws IllegalArgumentException if the widget is not focusable or is not registered
     * @throws IllegalStateException if a non-null widget is supplied after the manager is closed
     */
    public void focus(Widget widget) {
        if (closed && widget != null) {
            throw new IllegalStateException("Widget manager is closed.");
        }
        if (widget == focused) {
            return;
        }
        if (widget != null) {
            if (!widget.isFocusable()) {
                throw new IllegalArgumentException("Widget is not focusable.");
            }
            if (!isAttached(widget) || !isInteractive(widget)) {
                throw new IllegalArgumentException("Widget is not an interactive registered widget.");
            }
        }
        Widget previous = focused;
        long revision = ++focusRevision;
        focused = null;
        if (previous != null) {
            previous.setFocused(false);
            previous.onFocusChanged(false);
        }
        if (revision != focusRevision) {
            return;
        }
        if (widget != null && (!isAttached(widget) || !isInteractive(widget) || !widget.isFocusable())) {
            return;
        }
        focused = widget;
        if (widget != null) {
            widget.setFocused(true);
            widget.onFocusChanged(true);
            if (focused == widget) {
                raiseIfEnabled(widget);
            }
        }
    }

    /**
     * Moves focus to the next or previous focusable widget in depth-first tree order.
     *
     * @param forward true to move forward, false to move backward
     * @throws IllegalStateException if the manager is closed
     */
    public void focusNext(boolean forward) {
        ensureOpen();
        List<Widget> order = new ArrayList<>();
        Widget scope = focusScope(focused);
        if (scope != null) {
            collectFocusable(scope, order);
        } else {
            for (Widget widget : widgets) {
                collectFocusable(widget, order);
            }
        }
        if (order.isEmpty()) {
            focus(null);
            return;
        }
        int current = Widget.indexOfIdentity(order, focused);
        int next;
        if (current < 0) {
            next = forward ? 0 : order.size() - 1;
        } else {
            int step = forward ? 1 : -1;
            next = Math.floorMod(current + step, order.size());
        }
        focus(order.get(next));
    }

    /**
     * Captures pointer button events for a widget until the button is released or the capture is
     * released explicitly.
     * Recapturing the same button for the same widget preserves its active gesture.
     *
     * @param widget widget that receives captured pointer events
     * @param button captured button
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the widget is not an interactive registered widget
     * @throws IllegalStateException if the manager is closed
     */
    public void capturePointer(Widget widget, MouseButton button) {
        Objects.requireNonNull(widget, "widget");
        Objects.requireNonNull(button, "button");
        ensureOpen();
        if (!isAttached(widget) || !isInteractive(widget)) {
            throw new IllegalArgumentException("Widget is not an interactive registered widget.");
        }
        Widget previous = captures.put(button, widget);
        if (previous != widget) {
            presses.remove(button);
        }
        if (previous != null && previous != widget) {
            clearPressedIfUncaptured(previous);
            cancelDragForCapture(button, previous);
        }
        widget.setPressed(true);
        if (previous != null && previous != widget) {
            previous.onPointerCaptureCancelled(button);
        }
    }

    /**
     * Releases a pointer capture and clears the pressed state when no other button is captured.
     *
     * @param button captured button
     * @throws NullPointerException if {@code button} is null
     * @throws IllegalStateException if the manager is closed
     */
    public void releasePointerCapture(MouseButton button) {
        Objects.requireNonNull(button, "button");
        ensureOpen();
        DragSession session = context.activeDrag();
        Widget dragSource = session != null && session.button() == button
                ? session.source() : null;
        cancelDragForCapture(button, null);
        Widget target = captures.remove(button);
        presses.remove(button);
        resetClickSequence();
        if (target != null) {
            clearPressedIfUncaptured(target);
        }
        if (dragSource != null) {
            dragSource.onPointerCaptureCancelled(button);
        }
    }

    void releasePointerCapture(Widget owner, MouseButton button) {
        Objects.requireNonNull(button, "button");
        ensureOpen();
        if (captures.get(button) == owner) {
            releasePointerCapture(button);
        }
    }

    private void notifyContextChanged() {
        for (Widget widget : widgetSnapshot()) {
            if (widget.context() == context) {
                widget.contextChanged();
            }
        }
        tooltips.contextChanged();
    }

    private List<Widget> widgetSnapshot() {
        if (widgetSnapshot == null) {
            widgetSnapshot = List.copyOf(widgets);
        }
        return widgetSnapshot;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Widget manager is closed.");
        }
    }

    private boolean dispatch(InputEvent event) {
        if (!windowFocused && !(event instanceof FocusChanged)) {
            return false;
        }
        if ((event instanceof KeyPressed || event instanceof KeyReleased
                || event instanceof CharTyped || event instanceof TextComposition)
                && intercept(focused, event)) {
            return true;
        }
        switch (event) {
            case PointerMoved moved -> {
                if (finite(moved.x(), moved.y())) {
                    pointerMoved(moved);
                }
            }
            case PointerEntered entered -> {
                if (finite(entered.x(), entered.y())) {
                    pointerEntered(entered.x(), entered.y());
                }
            }
            case PointerExited exited -> {
                if (finite(exited.x(), exited.y())) {
                    pointerExited(exited.x(), exited.y());
                } else {
                    pointerExited(pointerX, pointerY);
                }
            }
            case PointerPressed pressed -> {
                if (finite(pressed.x(), pressed.y())) {
                    pointerPressed(pressed);
                }
            }
            case PointerReleased released -> pointerReleased(released);
            case PointerScrolled scrolled -> {
                if (finite(scrolled.x(), scrolled.y()) && finite(scrolled.deltaX(), scrolled.deltaY())) {
                    return pointerScrolled(scrolled);
                }
            }
            case KeyPressed pressed -> {
                if (pressed.key() == Key.ESCAPE && context.activeDrag() != null) {
                    cancelActiveDrag();
                    return true;
                }
                boolean consumed = focused != null && bubbleKeyPressed(pressed);
                if (!consumed && pressed.key() == Key.TAB) {
                    focusNext(!pressed.modifiers().shift());
                    return focused != null;
                }
                return consumed || !hasModal() && !keyboardReserved() && commands.handle(pressed);
            }
            case KeyReleased released -> {
                if (focused != null) {
                    return bubbleKeyReleased(released);
                }
            }
            case CharTyped typed -> {
                int code = typed.codepoint();
                if (focused != null && Character.isValidCodePoint(code)
                        && (code < Character.MIN_SURROGATE || code > Character.MAX_SURROGATE)) {
                    return bubbleCharTyped(code);
                }
            }
            case TextComposition composition -> {
                if (focused != null) {
                    focused.onTextComposition(composition);
                }
            }
            case FocusChanged focus -> focusChanged(focus.focused());
        }
        return false;
    }

    private static boolean finite(float x, float y) {
        return Float.isFinite(x) && Float.isFinite(y);
    }

    private void pointerEntered(float x, float y) {
        pointerExited = false;
        pointerInside = windowFocused;
        pointerX = x;
        pointerY = y;
        updateHover();
        updateDragSession(x, y);
    }

    private void pointerExited(float x, float y) {
        pointerX = x;
        pointerY = y;
        pointerInside = false;
        pointerExited = true;
        context.updateDrag(x, y, null);
        for (PressState state : presses.values()) {
            state.leftWindow = true;
        }
        updateHover();
    }

    private static boolean intercept(Widget target, InputEvent event) {
        return target != null && target.observes(WidgetInputEvent.class)
                && new WidgetInputEvent(target, event).dispatch();
    }

    private void pointerMoved(PointerMoved moved) {
        float x = moved.x();
        float y = moved.y();
        if (pointerExited) {
            return;
        }
        pointerX = x;
        pointerY = y;
        pointerInside = true;
        Widget target = updateHover();
        if (intercept(target, moved)) {
            return;
        }
        if (captures.isEmpty()) {
            if (target != null) {
                bubblePointerMove(target, x, y, null);
            }
            return;
        }
        Set<Widget> delivered = UiContext.identitySet();
        if (target != null) {
            bubblePointerMove(target, x, y, delivered);
        }
        for (Widget widget : List.copyOf(captures.values())) {
            if (!delivered.contains(widget) && isAttached(widget) && isInteractive(widget)
                    && !intercept(widget, moved)) {
                bubblePointerMove(widget, x, y, delivered);
            }
        }
        updateDrag(x, y);
    }

    private void pointerPressed(PointerPressed pressed) {
        if (pointerExited && !captures.isEmpty()) {
            return;
        }
        pointerInside = true;
        pointerExited = false;
        pointerX = pressed.x();
        pointerY = pressed.y();
        Widget target = updateHover();
        tooltips.hide();
        if (target == null) {
            resetClickSequence();
            focus(null);
            return;
        }
        if (intercept(target, pressed) || !isInteractive(target)) {
            return;
        }
        if (pressed.button() == MouseButton.RIGHT
                && target.openContextMenu(context, pointerX, pointerY)) {
            return;
        }
        focus(focusTarget(target));
        if (!isAttached(target) || !isInteractive(target)) {
            return;
        }
        raiseIfEnabled(target);
        Widget previous = captures.put(pressed.button(), target);
        if (previous != null && previous != target) {
            presses.remove(pressed.button());
            clearPressedIfUncaptured(previous);
            cancelDragForCapture(pressed.button(), previous);
        }
        presses.put(pressed.button(), new PressState(target, pointerX, pointerY,
                eventTime, pressed.modifiers()));
        target.setPressed(true);
        if (previous != null && previous != target) {
            previous.onPointerCaptureCancelled(pressed.button());
        }
        bubblePointerPress(target, pressed);
    }

    private void pointerReleased(PointerReleased released) {
        if (!finite(released.x(), released.y())) {
            MouseButton button = released.button();
            Widget target = captures.remove(button);
            presses.remove(button);
            resetClickSequence();
            if (target != null) {
                clearPressedIfUncaptured(target);
                try {
                    cancelDragForCapture(button, target);
                } finally {
                    target.onPointerCaptureCancelled(button);
                }
            }
            return;
        }
        if (!pointerExited) {
            pointerInside = true;
        }
        pointerX = released.x();
        pointerY = released.y();
        updateHover();
        PressState pending = presses.get(released.button());
        if (pending != null && hovered == pending.target
                && distance(pending.x, pending.y, pointerX, pointerY) <= CLICK_SLOP) {
            checkLongPress(released.button(), pending);
        }
        Widget target = captures.remove(released.button());
        PressState state = presses.remove(released.button());
        DragSession session = context.activeDrag();
        boolean dragButton = session != null && session.isActive()
                && session.button() == released.button();
        if (target == null) {
            if (dragButton) {
                context.finishDrag();
            }
            resetClickSequence();
            return;
        }
        boolean clicked = false;
        try {
            if (intercept(target, released)) {
                target.onPointerCaptureCancelled(released.button());
                return;
            }
            bubblePointerRelease(target, released);
            if (state != null && isAttached(target) && isInteractive(target)) {
                if (state.dragging) {
                    if (dragButton) {
                        context.dropDrag(pointerX, pointerY,
                                findDropZone(pointerX, pointerY));
                    }
                    bubbleDragEnd(target, pointerX, pointerY, released.button(), state.modifiers);
                } else if (!state.leftWindow && !state.longPressed && hovered == target
                        && distance(state.x, state.y, pointerX, pointerY) <= CLICK_SLOP
                        && eventTime - state.time < LONG_PRESS_SECONDS) {
                    completeClick(target, released.button(), released.modifiers());
                    clicked = true;
                }
            }
        } finally {
            if (dragButton) {
                context.finishDrag();
            }
            clearPressedIfUncaptured(target);
            if (!clicked) {
                resetClickSequence();
            }
        }
    }

    private boolean pointerScrolled(PointerScrolled scrolled) {
        if (windowFocused && !pointerExited) {
            pointerInside = true;
        }
        pointerX = scrolled.x();
        pointerY = scrolled.y();
        Widget target = updateHover();
        if (target != null && !intercept(target, scrolled)) {
            bubblePointerScroll(target, scrolled);
        }
        // An exhausted scroll range may bubble to another panel, never to the game.
        return target != null;
    }

    private void updateDrag(float x, float y) {
        for (MouseButton button : List.copyOf(presses.keySet())) {
            PressState state = presses.get(button);
            if (state == null || captures.get(button) != state.target) {
                continue;
            }
            DragSession active = context.activeDrag();
            if (!state.dragging && active != null && active.button() != button) {
                continue;
            }
            if (!state.dragging && distance(state.x, state.y, x, y) >= DRAG_THRESHOLD) {
                state.dragging = true;
                resetClickSequence();
                tooltips.hide();
                bubbleDragStart(state.target, x, y, button, state.modifiers);
                updateDragSession(x, y, button);
            }
            if (state.dragging && presses.get(button) == state && captures.get(button) == state.target) {
                bubbleDrag(state.target, x, y, button, state.modifiers);
                updateDragSession(x, y, button);
            }
        }
    }

    private void updateDragSession(float x, float y) {
        DragSession session = context.activeDrag();
        if (session != null) {
            context.updateDrag(x, y, findDropZone(x, y));
        }
    }

    /**
     * Re-evaluates the drop target at the last pointer position.
     * Layout and scroll animations can move zones under a stationary pointer, so the cached target
     * would otherwise stay stale until the next pointer move.
     */
    private void refreshDragTarget() {
        if (pointerInside && context.activeDrag() != null) {
            updateDragSession(pointerX, pointerY);
        }
    }

    private void updateDragSession(float x, float y, MouseButton button) {
        DragSession session = context.activeDrag();
        if (session != null && session.button() == button) {
            context.updateDrag(x, y, findDropZone(x, y));
        }
    }

    private DropZone findDropZone(float x, float y) {
        if (!pointerInside) {
            return null;
        }
        Widget hit = hitTest(x, y);
        for (Widget widget = hit; widget != null; widget = widget.parent()) {
            if (widget instanceof DropZone zone) {
                return zone;
            }
        }
        return null;
    }

    private void cancelDragForCapture(MouseButton button, Widget source) {
        DragSession session = context.activeDrag();
        if (session != null && session.button() == button
                && (source == null || session.source() == source)) {
            context.cancelDrag();
        }
    }

    private void cancelActiveDrag() {
        DragSession session = context.activeDrag();
        if (session == null) {
            return;
        }
        MouseButton button = session.button();
        try {
            PressState state = presses.get(button);
            if (state != null) {
                if (state.dragging && captures.get(button) == state.target
                        && isAttached(state.target) && isInteractive(state.target)) {
                    bubbleDragEnd(state.target, pointerX, pointerY, button, state.modifiers);
                }
                releasePointerCapture(button);
            }
        } finally {
            context.cancelDrag();
        }
    }

    private void updatePresses() {
        if (presses.isEmpty()) {
            return;
        }
        for (MouseButton button : List.copyOf(presses.keySet())) {
            PressState state = presses.get(button);
            if (state != null) {
                checkLongPress(button, state);
            }
        }
    }

    private void checkLongPress(MouseButton button, PressState state) {
        if (captures.get(button) == state.target && !state.dragging && !state.longPressed
                && !state.leftWindow && eventTime - state.time >= LONG_PRESS_SECONDS) {
            state.longPressed = true;
            resetClickSequence();
            bubbleLongPress(state.target, state.x, state.y, button, state.modifiers);
        }
    }

    private void completeClick(Widget target, MouseButton button, Modifiers modifiers) {
        boolean doubleClick = target == lastClickTarget
                && button == lastClickButton
                && eventTime - lastClickTime <= DOUBLE_CLICK_SECONDS
                && distance(lastClickX, lastClickY, pointerX, pointerY) <= CLICK_SLOP;
        if (doubleClick) {
            if (!interceptClick(target, button, modifiers, 2)) {
                bubbleDoubleClick(target, pointerX, pointerY, button, modifiers);
            }
            lastClickTarget = null;
            lastClickButton = null;
            lastClickTime = Double.NEGATIVE_INFINITY;
            return;
        }
        lastClickTarget = target;
        lastClickButton = button;
        lastClickTime = eventTime;
        lastClickX = pointerX;
        lastClickY = pointerY;
        if (!interceptClick(target, button, modifiers, 1)) {
            bubbleClick(target, pointerX, pointerY, button, modifiers);
        }
    }

    private boolean interceptClick(Widget target, MouseButton button, Modifiers modifiers, int count) {
        return target.observes(ClickEvent.class)
                && new ClickEvent(target, pointerX, pointerY, button, modifiers, count).dispatch();
    }

    private void focusChanged(boolean focusedWindow) {
        windowFocused = focusedWindow;
        if (!focusedWindow) {
            buttonOwners.clear();
            keyOwners.clear();
            pointerInside = false;
            Throwable failure = null;
            if (focused != null) {
                try {
                    focused.onWindowFocusLost();
                } catch (RuntimeException | Error exception) {
                    failure = exception;
                }
            }
            try {
                clearHover();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
            try {
                clearCaptures();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
            if (failure != null) {
                Widget.rethrowFailure(failure);
            }
        }
    }

    private Widget updateHover() {
        Widget hit = pointerInside ? hitTest(pointerX, pointerY) : null;
        if (hit == hovered) {
            return hovered;
        }
        Widget previous = hovered;
        long revision = ++hoverRevision;
        hovered = null;
        if (previous != null) {
            previous.setHovered(false);
            previous.onPointerExit();
        }
        if (revision != hoverRevision) {
            tooltips.hoverChanged(hovered);
            return hovered;
        }
        hit = pointerInside ? hitTest(pointerX, pointerY) : null;
        hovered = hit;
        if (hit != null) {
            hit.setHovered(true);
            hit.onPointerEnter();
        }
        tooltips.hoverChanged(hovered);
        refreshCursor();
        return hovered;
    }

    private static Point localPoint(Widget widget, float x, float y) {
        Point origin = widget.absolutePosition();
        return new Point(x - origin.x(), y - origin.y());
    }

    private static Widget focusScope(Widget widget) {
        for (Widget current = widget; current != null; current = current.parent()) {
            if (current.isFocusScope()) {
                return current;
            }
        }
        return null;
    }

    private static void collectFocusable(Widget widget, List<Widget> order) {
        if (!isInteractive(widget)) {
            return;
        }
        if (widget.isFocusable()) {
            order.add(widget);
        }
        for (Widget child : widget.children()) {
            collectFocusable(child, order);
        }
    }

    private static Widget focusTarget(Widget target) {
        for (Widget widget = target; widget != null; widget = widget.parent()) {
            if (widget.isFocusable() && isInteractive(widget)) {
                return widget;
            }
        }
        return null;
    }

    private static boolean isInteractive(Widget widget) {
        for (Widget current = widget; current != null; current = current.parent()) {
            if (!current.isVisible() || !current.isEnabled()) {
                return false;
            }
        }
        return true;
    }

    private static float distance(float firstX, float firstY, float secondX, float secondY) {
        return (float) Math.hypot(secondX - firstX, secondY - firstY);
    }

    private boolean bubblePointerMove(Widget target, float x, float y, Set<Widget> delivered) {
        return bubblePointer(target, x, y, delivered,
                (widget, local) -> widget.onPointerMove(local.x(), local.y()));
    }

    private boolean bubblePointerPress(Widget target, PointerPressed pressed) {
        return bubblePointer(target, pressed.x(), pressed.y(), null,
                (widget, local) -> widget.onPointerPress(local.x(), local.y(),
                        pressed.button(), pressed.modifiers()));
    }

    private boolean bubblePointerRelease(Widget target, PointerReleased released) {
        return bubblePointer(target, released.x(), released.y(), null,
                (widget, local) -> widget.onPointerRelease(local.x(), local.y(),
                        released.button(), released.modifiers()));
    }

    private boolean bubblePointerScroll(Widget target, PointerScrolled scrolled) {
        return bubblePointer(target, scrolled.x(), scrolled.y(), null,
                (widget, local) -> widget.onPointerScroll(local.x(), local.y(),
                        scrolled.deltaX(), scrolled.deltaY()));
    }

    private boolean bubbleClick(Widget target, float x, float y, MouseButton button,
                                Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onClick(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleDoubleClick(Widget target, float x, float y, MouseButton button,
                                      Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onDoubleClick(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleDragStart(Widget target, float x, float y, MouseButton button,
                                    Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onDragStart(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleDrag(Widget target, float x, float y, MouseButton button,
                               Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onDrag(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleDragEnd(Widget target, float x, float y, MouseButton button,
                                  Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onDragEnd(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleLongPress(Widget target, float x, float y, MouseButton button,
                                    Modifiers modifiers) {
        return bubblePointer(target, x, y, null,
                (widget, local) -> widget.onLongPress(local.x(), local.y(), button, modifiers));
    }

    private boolean bubbleKeyPressed(KeyPressed pressed) {
        return bubbleKey(widget -> widget.onKeyPressed(pressed.key(), pressed.modifiers(),
                pressed.repeat()));
    }

    private boolean bubbleKeyReleased(KeyReleased released) {
        return bubbleKey(widget -> widget.onKeyReleased(released.key(), released.modifiers()));
    }

    private boolean bubbleCharTyped(int codepoint) {
        return bubbleKey(widget -> widget.onCharTyped(codepoint));
    }

    private boolean bubblePointer(Widget target, float x, float y, Set<Widget> delivered,
                                  PointerHandler handler) {
        for (Widget widget = target; widget != null && isAttached(target) && isInteractive(target);
                widget = widget.parent()) {
            if (delivered != null && !delivered.add(widget)) {
                continue;
            }
            Point local = localPoint(widget, x, y);
            if (handler.handle(widget, local)) {
                return true;
            }
        }
        return false;
    }

    private boolean bubbleKey(WidgetEventHandler handler) {
        Widget target = focused;
        for (Widget widget = target; widget != null && isAttached(target) && isInteractive(target);
                widget = widget.parent()) {
            if (handler.handle(widget)) {
                return true;
            }
        }
        return false;
    }

    @FunctionalInterface
    private interface PointerHandler {
        /**
         * Delivers a pointer event in the recipient's coordinate system.
         *
         * @param widget event recipient
         * @param local pointer position relative to the recipient
         * @return true to stop propagation
         */
        boolean handle(Widget widget, Point local);
    }

    @FunctionalInterface
    private interface WidgetEventHandler {
        /**
         * Delivers an event to one widget in the propagation path.
         *
         * @param widget event recipient
         * @return true to stop propagation
         */
        boolean handle(Widget widget);
    }

    private Widget hitTest(float x, float y) {
        Widget hit = hitTestLayer(x, y, true);
        return hit != null ? hit : hitTestLayer(x, y, false);
    }

    private Widget hitTestLayer(float x, float y, boolean alwaysOnTop) {
        List<Widget> snapshot = widgetSnapshot();
        for (int index = snapshot.size() - 1; index >= 0; index--) {
            Widget widget = snapshot.get(index);
            if (widget.context() != context || widget.parent() != null || widget.isAlwaysOnTop() != alwaysOnTop) {
                continue;
            }
            Widget hit = widget.hitTest(x - widget.bounds().x(), y - widget.bounds().y());
            if (hit != null && isAttached(hit) && isInteractive(hit)) {
                return hit;
            }
            // A modal can open between two callbacks, before its first viewport layout.
            if (widget.blocksHostInput() && isAttached(widget) && isInteractive(widget)) {
                return widget;
            }
        }
        return null;
    }

    void pruneInteraction() {
        Throwable failure = null;
        DragSession session = context.activeDrag();
        if (session != null && (!isAttached(session.source())
                || !isInteractive(session.source()))) {
            try {
                context.cancelDrag();
            } catch (RuntimeException | Error exception) {
                failure = exception;
            }
        }
        if (lastClickTarget != null && (!isAttached(lastClickTarget) || !isInteractive(lastClickTarget))) {
            resetClickSequence();
        }
        if (hovered != null && (!isAttached(hovered) || !isInteractive(hovered))) {
            try {
                clearHover();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        if (focused != null && (!isAttached(focused) || !isInteractive(focused)
                || !focused.isFocusable())) {
            try {
                focus(null);
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        try {
            if (!captures.isEmpty()) {
                pruneCaptures();
            }
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        try {
            refreshCursor();
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    private void pruneCaptures() {
        Map<MouseButton, Widget> cancelled = null;
        Iterator<Map.Entry<MouseButton, Widget>> iterator = captures.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<MouseButton, Widget> entry = iterator.next();
            if (!isAttached(entry.getValue()) || !isInteractive(entry.getValue())) {
                presses.remove(entry.getKey());
                if (cancelled == null) {
                    cancelled = new EnumMap<>(MouseButton.class);
                }
                cancelled.put(entry.getKey(), entry.getValue());
                iterator.remove();
            }
        }
        if (cancelled == null) {
            return;
        }
        for (Widget widget : cancelled.values()) {
            clearPressedIfUncaptured(widget);
        }
        Throwable failure = null;
        for (Map.Entry<MouseButton, Widget> entry : cancelled.entrySet()) {
            try {
                entry.getValue().onPointerCaptureCancelled(entry.getKey());
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    private void clearHover() {
        Throwable failure = null;
        try {
            tooltips.hide();
        } catch (RuntimeException | Error exception) {
            failure = exception;
        }
        Widget previous = hovered;
        if (previous != null) {
            hoverRevision++;
            hovered = null;
            previous.setHovered(false);
            try {
                previous.onPointerExit();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
            try {
                refreshCursor();
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    private void clearCaptures() {
        Throwable failure = null;
        try {
            context.cancelDrag();
        } catch (RuntimeException | Error exception) {
            failure = exception;
        }
        presses.clear();
        resetClickSequence();
        if (!captures.isEmpty()) {
            Map<MouseButton, Widget> cancelled = new EnumMap<>(captures);
            Set<Widget> pressedWidgets = UiContext.identitySet();
            pressedWidgets.addAll(cancelled.values());
            captures.clear();
            for (Widget widget : pressedWidgets) {
                widget.setPressed(false);
            }
            for (Map.Entry<MouseButton, Widget> entry : cancelled.entrySet()) {
                try {
                    entry.getValue().onPointerCaptureCancelled(entry.getKey());
                } catch (RuntimeException | Error exception) {
                    failure = Widget.recordFailure(failure, exception);
                }
            }
        }
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    private void resetClickSequence() {
        lastClickTarget = null;
        lastClickButton = null;
        lastClickTime = Double.NEGATIVE_INFINITY;
    }

    void refreshCursor() {
        if (closed) {
            return;
        }
        Cursor cursor = Cursor.DEFAULT;
        for (Widget widget = hovered; widget != null; widget = widget.parent()) {
            if (widget.customCursor() != null) {
                context.selectCursor(Cursor.DEFAULT, widget.customCursor());
                return;
            }
            Cursor candidate = widget.cursor();
            if (candidate != null && candidate != Cursor.DEFAULT) {
                cursor = candidate;
                break;
            }
        }
        context.selectCursor(cursor, null);
    }

    private void clearPressedIfUncaptured(Widget widget) {
        for (Widget captured : captures.values()) {
            if (captured == widget) {
                return;
            }
        }
        widget.setPressed(false);
    }

    boolean presentsTooltip(Widget owner, Widget tooltip) {
        return tooltips.isAvailableTo(owner, tooltip);
    }

    boolean isAttached(Widget widget) {
        if (widget.context() != context) {
            return false;
        }
        return Widget.indexOfIdentity(widgets, topLevel(widget)) >= 0;
    }

    float pointerX() {
        return pointerX;
    }

    float pointerY() {
        return pointerY;
    }

    private void raiseIfEnabled(Widget widget) {
        Widget top = topLevel(widget);
        if (top.context() == context && top.isRaiseOnFocus()) {
            moveToFront(top);
        }
    }

    private void moveToFront(Widget top) {
        int index = Widget.indexOfIdentity(widgets, top);
        if (index >= 0 && index != widgets.size() - 1) {
            widgets.remove(index);
            widgets.add(top);
            widgetSnapshot = null;
        }
    }

    private static Widget topLevel(Widget widget) {
        Widget top = widget;
        while (top.parent() != null) {
            top = top.parent();
        }
        return top;
    }

    private static final class PressState {
        private final Widget target;
        private final float x;
        private final float y;
        private final double time;
        private final Modifiers modifiers;
        private boolean dragging;
        private boolean longPressed;
        private boolean leftWindow;

        PressState(Widget target, float x, float y, double time, Modifiers modifiers) {
            this.target = target;
            this.x = x;
            this.y = y;
            this.time = time;
            this.modifiers = modifiers;
        }
    }
}
