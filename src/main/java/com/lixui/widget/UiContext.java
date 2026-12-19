package com.lixui.widget;

import com.lixui.animation.Animation;
import com.lixui.animation.Animator;
import com.lixui.animation.Easing;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.platform.Cursor;
import com.lixui.platform.CustomCursor;
import com.lixui.platform.UiPlatform;
import com.lixui.render.ImageData;
import com.lixui.render.ImageAtlas;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.render.TextureOptions;
import com.lixui.render.Viewport;
import com.lixui.text.Font;
import com.lixui.text.FontData;
import com.lixui.text.FontStyle;
import com.lixui.text.HorizontalAlignment;
import com.lixui.text.VerticalAlignment;
import com.lixui.theme.Theme;
import com.lixui.theme.WidgetState;
import com.lixui.theme.WidgetStyle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Shared services and state available to attached widgets.
 * A context is owned by a {@link WidgetManager}; it exposes the logical viewport, display scale,
 * theme, default font, clipboard, cursor, URI opening and resource factories.
 * Textures and fonts created through the context are tracked and released by {@link #close()}.
 * Resources created directly through {@link RenderManager} are owned by the caller instead.
 */
public final class UiContext implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(UiContext.class);
    private static final int MAX_TASKS_PER_UPDATE = 1024;

    private final RenderManager renderer;
    private final UiPlatform platform;
    private final WidgetManager manager;
    private final Animator animator = new Animator();
    private final Set<Texture> textures = identitySet();
    private final Set<Font> fonts = identitySet();
    private final Map<IconKey, SharedIcon> icons = new HashMap<>();
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final Set<CompletableFuture<?>> pendingLoads = identitySet();
    private DragSession dragSession;
    private DragGhost dragGhost;
    private Rect viewport = Rect.EMPTY;
    private float scaleX = 1;
    private float scaleY = 1;
    private Theme theme = Theme.dark();
    private WidgetStyle controlStyle = theme.controlStyle();
    private WidgetStyle panelStyle = theme.panelStyle();
    private Font defaultFont;
    private Cursor cursor = Cursor.DEFAULT;
    private CustomCursor customCursor;
    private CustomCursor defaultCursor;
    private boolean closed;
    private boolean iconSmoothing = true;

    UiContext(RenderManager renderer, UiPlatform platform) {
        this(renderer, platform, null);
    }

    UiContext(RenderManager renderer, UiPlatform platform, WidgetManager manager) {
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.manager = manager;
    }

    /**
     * Returns the logical viewport in UI units.
     *
     * @return the viewport, or an empty rectangle before the first resize
     */
    public Rect viewport() {
        return viewport;
    }

    /**
     * Returns the horizontal number of physical pixels per logical UI unit.
     *
     * @return the positive horizontal display scale
     */
    public float scaleX() {
        return scaleX;
    }

    /**
     * Returns the vertical number of physical pixels per logical UI unit.
     *
     * @return the positive vertical display scale
     */
    public float scaleY() {
        return scaleY;
    }

    /**
     * Returns the average display scale, suitable for icons and stroke sizes on uniform displays.
     *
     * @return the positive average number of physical pixels per logical UI unit
     */
    public float density() {
        return (scaleX + scaleY) / 2;
    }

    /**
     * Returns the active theme.
     *
     * @return the current theme
     */
    public Theme theme() {
        return theme;
    }

    /**
     * Returns the font used by widgets when no explicit font is supplied.
     *
     * @return the default font, or null when the host has not assigned one
     */
    public Font defaultFont() {
        return defaultFont;
    }

    /**
     * Returns the current pointer cursor requested by the UI.
     *
     * @return the active standard shape, or {@link Cursor#DEFAULT} while a custom image is active
     */
    public Cursor cursor() {
        return cursor;
    }

    /**
     * Returns the widget currently under the pointer.
     *
     * @return the hovered widget, or null when the pointer is outside or no manager is attached
     */
    public Widget hovered() {
        return manager == null ? null : manager.hovered();
    }

    /**
     * Returns the widget that currently owns keyboard focus.
     *
     * @return the focused widget, or null when nothing is focused or no manager is attached
     */
    public Widget focused() {
        return manager == null ? null : manager.focused();
    }

    /**
     * Exposes top-level siblings in drawing order.
     *
     * @return read-only widget view, empty without a manager
     */
    public List<Widget> topLevels() {
        return manager == null ? List.of() : manager.widgets();
    }

    /**
     * Returns the animator updated with every widget-manager frame.
     *
     * @return the shared animator
     * @throws IllegalStateException if the context is closed
     */
    public Animator animator() {
        ensureOpen();
        return animator;
    }

    /**
     * Starts an animation on the shared animator.
     *
     * @param from start value
     * @param to end value
     * @param duration duration in seconds
     * @param easing timing curve
     * @param onUpdate callback receiving the interpolated value
     * @return the started animation
     * @throws NullPointerException if {@code easing} or {@code onUpdate} is null
     * @throws IllegalStateException if the context is closed
     */
    public Animation animate(float from, float to, float duration, Easing easing,
                             Consumer<Float> onUpdate) {
        ensureOpen();
        return animator.animate(from, to, duration, easing, onUpdate);
    }

    void updateAnimations(float deltaSeconds) {
        animator.update(deltaSeconds);
    }

    /**
     * Schedules a task to run on the render thread during the next manager update.
     * Tasks posted while draining may run in the same update. After 1024 tasks, remaining
     * work is deferred in FIFO order so a self-posting task cannot stall rendering.
     *
     * @param task task to run
     * @throws NullPointerException if {@code task} is null
     * @throws IllegalStateException if the context is closed
     */
    public void post(Runnable task) {
        synchronized (tasks) {
            ensureOpen();
            tasks.add(Objects.requireNonNull(task, "task"));
        }
    }

    void runTasks() {
        if (closed) {
            return;
        }
        Runnable task;
        for (int count = 0; count < MAX_TASKS_PER_UPDATE && (task = tasks.poll()) != null; count++) {
            try {
                task.run();
            } catch (RuntimeException exception) {
                LOGGER.error("Queued UI task failed.", exception);
            }
        }
    }

    /**
     * Returns the current clipboard text.
     *
     * @return the clipboard text, or an empty string when the clipboard is unavailable or empty
     * @throws IllegalStateException if the context is closed
     */
    public String clipboardText() {
        ensureOpen();
        String text = platform.clipboardText();
        return text == null ? "" : text;
    }

    /**
     * Replaces the clipboard text.
     *
     * @param text text to copy
     * @throws NullPointerException if {@code text} is null
     * @throws IllegalStateException if the context is closed
     */
    public void setClipboardText(String text) {
        ensureOpen();
        platform.setClipboardText(Objects.requireNonNull(text, "text"));
    }

    /**
     * Changes the pointer cursor.
     * Repeated requests for the same cursor do not reach the platform.
     *
     * @param cursor requested cursor
     * @throws NullPointerException if {@code cursor} is null
     * @throws IllegalStateException if the context is closed
     */
    public void setCursor(Cursor cursor) {
        ensureOpen();
        Objects.requireNonNull(cursor, "cursor");
        if (this.cursor == cursor && customCursor == null) {
            return;
        }
        platform.setCursor(cursor);
        this.cursor = cursor;
        customCursor = null;
    }

    /**
     * Decodes an image on the supplied executor and uploads it during a UI update.
     * Cancellation before upload skips creation. Closing the context cancels pending results.
     *
     * @param executor application-owned worker executor
     * @param decode image loader, for example a call to ImageData.fromResource
     * @return future of a texture owned by this context
     * @throws NullPointerException if the executor or loader is null
     * @throws IllegalStateException if the context is closed
     */
    public CompletableFuture<Texture> loadTextureAsync(Executor executor, Supplier<ImageData> decode) {
        return loadAsync(executor, decode, this::createTexture, this::destroyTexture);
    }

    /**
     * Loads and rasterizes a new font on the supplied executor, then uploads it during a UI update.
     * The loader may preload Unicode pages. Closing the context cancels pending results.
     *
     * @param executor application-owned worker executor
     * @param bake CPU loader returning a fresh font
     * @return future of a font owned by this context
     * @throws NullPointerException if the executor or loader is null
     * @throws IllegalStateException if the context is closed
     */
    public CompletableFuture<Font> loadFontAsync(Executor executor, Supplier<Font> bake) {
        return loadAsync(executor, bake, font -> registerFont(renderer.uploadFont(font)), this::destroyFont);
    }

    private <D, T> CompletableFuture<T> loadAsync(Executor executor, Supplier<D> decode,
                                                 Function<D, T> upload, Consumer<T> dispose) {
        Objects.requireNonNull(executor);
        Objects.requireNonNull(decode);
        CompletableFuture<T> result = new CompletableFuture<>();
        synchronized (tasks) {
            ensureOpen();
            pendingLoads.add(result);
        }
        result.whenComplete((value, error) -> {
            synchronized (tasks) {
                pendingLoads.remove(result);
            }
        });
        try {
            CompletableFuture.supplyAsync(decode, executor).whenComplete((data, error) -> {
                synchronized (tasks) {
                    if (closed || result.isDone()) {
                        return;
                    }
                    tasks.add(() -> {
                        if (result.isDone()) {
                            return;
                        }
                        if (error != null) {
                            result.completeExceptionally(error);
                            return;
                        }
                        try {
                            T resource = upload.apply(data);
                            if (!result.complete(resource)) {
                                dispose.accept(resource);
                            }
                        } catch (RuntimeException | Error failure) {
                            result.completeExceptionally(failure);
                        }
                    });
                }
            });
        } catch (RuntimeException rejected) {
            result.completeExceptionally(rejected);
        }
        return result;
    }

    /**
     * Reports the focused editor's caret to the platform input method.
     *
     * @param bounds caret rectangle in logical viewport units
     * @throws IllegalStateException if the context is closed
     * @throws NullPointerException if the rectangle is null
     */
    public void setTextInputArea(Rect bounds) {
        ensureOpen();
        platform.setTextInputArea(Objects.requireNonNull(bounds, "bounds"));
    }

    /**
     * Sets the pointer used when no hovered widget requests a specific cursor.
     *
     * @param cursor custom default image, or null for the system pointer
     * @throws IllegalStateException if this context is closed
     */
    public void setDefaultCursor(CustomCursor cursor) {
        ensureOpen();
        defaultCursor = cursor;
        if (manager == null) {
            selectCursor(Cursor.DEFAULT, null);
        } else {
            refreshCursor();
        }
    }

    /**
     * Returns the active custom image requested from the platform.
     *
     * @return the selected image, or null for a standard cursor
     */
    public CustomCursor customCursor() {
        return customCursor;
    }

    void refreshCursor() {
        if (manager != null) {
            manager.refreshCursor();
        }
    }

    void selectCursor(Cursor shape, CustomCursor image) {
        if (image == null && shape == Cursor.DEFAULT) {
            image = defaultCursor;
        }
        if (image == null) {
            setCursor(shape);
        } else if (customCursor != image) {
            platform.setCustomCursor(image);
            cursor = Cursor.DEFAULT;
            customCursor = image;
        }
    }

    /**
     * Opens a URI in the platform's default handler, usually a web browser.
     *
     * @param uri absolute URI to open
     * @throws NullPointerException if {@code uri} is null
     * @throws IllegalStateException if the context is closed
     * @throws RuntimeException if the platform cannot open the URI
     */
    public void openUri(String uri) {
        ensureOpen();
        platform.openUri(Objects.requireNonNull(uri, "uri"));
    }

    /**
     * Registers a widget as a top-level overlay in the owning manager.
     * The widget is attached to this context and drawn above regular widgets when it is marked
     * {@link Widget#setAlwaysOnTop(boolean) always on top}.
     *
     * @param widget widget without a parent or manager
     * @throws NullPointerException if {@code widget} is null
     * @throws IllegalArgumentException if the widget already has a parent or manager
     * @throws IllegalStateException if the context has no manager or is closed
     */
    public void addTopLevel(Widget widget) {
        ensureOpen();
        manager().add(Objects.requireNonNull(widget, "widget"));
    }

    /**
     * Removes a top-level widget from the owning manager.
     *
     * @param widget widget to remove
     * @return true when the widget was registered
     * @throws NullPointerException if {@code widget} is null
     * @throws IllegalStateException if the context has no manager or is closed
     */
    public boolean removeTopLevel(Widget widget) {
        ensureOpen();
        return manager().remove(Objects.requireNonNull(widget, "widget"));
    }

    /**
     * Returns the active drag session.
     *
     * @return the current session, or null when no drag is running
     * @throws IllegalStateException if the context is closed
     */
    public DragSession dragSession() {
        ensureOpen();
        return dragSession;
    }

    /**
     * Reports whether a drag gesture is running in this context.
     *
     * @return true while a drag session is active
     * @throws IllegalStateException if the context is closed
     */
    public boolean isDragging() {
        ensureOpen();
        return dragSession != null;
    }

    /**
     * Starts a drag session from an attached widget and shows a non-blocking preview above the UI.
     * The preview follows the pointer and does not receive hover or pointer input. Only one drag
     * session can run at a time, and only releases of the initiating button can finish it. Widgets
     * usually call this method from
     * {@link Widget#onDragStart(float, float, MouseButton, Modifiers)}.
     *
     * @param source attached widget that owns the gesture
     * @param button pointer button that initiated the gesture
     * @param kind non-empty payload kind used by drop zones
     * @param payload value carried by the drag, possibly null
     * @param preview text shown inside the drag preview
     * @return the started session
     * @throws NullPointerException if {@code source}, {@code button}, {@code kind} or
     *                              {@code preview} is null
     * @throws IllegalArgumentException if the kind is blank or the source is not attached
     * @throws IllegalStateException if the context is closed, has no manager or another drag is
     *                               already active
     */
    public DragSession startDrag(Widget source, MouseButton button, String kind, Object payload,
                                 String preview) {
        ensureOpen();
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(button, "button");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(preview, "preview");
        if (kind.isBlank()) {
            throw new IllegalArgumentException("Drag payload kind must not be blank.");
        }
        if (dragSession != null) {
            throw new IllegalStateException("A drag session is already active.");
        }
        if (!manager().isAttached(source)) {
            throw new IllegalArgumentException("Drag source is not an attached widget.");
        }
        DragGhost ghost = new DragGhost(preview);
        try {
            manager().add(ghost);
            dragSession = new DragSession(source, button, kind, payload);
            dragGhost = ghost;
            updateDrag(manager().pointerX(), manager().pointerY(), null);
            return dragSession;
        } catch (RuntimeException | Error exception) {
            dragSession = null;
            dragGhost = null;
            if (ghost.context() != null) {
                try {
                    manager().remove(ghost);
                } catch (RuntimeException | Error cleanupFailure) {
                    if (cleanupFailure != exception) {
                        exception.addSuppressed(cleanupFailure);
                    }
                }
            }
            throw exception;
        }
    }

    /**
     * Cancels the active drag session and removes its preview without invoking a drop callback.
     * Ongoing pointer drag hooks may still receive their end event, but no drop is performed.
     *
     * @throws IllegalStateException if the context is closed
     */
    public void cancelDrag() {
        ensureOpen();
        clearDrag();
    }

    void updateDrag(float x, float y, DropZone target) {
        if (dragSession == null) {
            return;
        }
        dragSession.move(x, y, target);
        positionGhost(x, y);
    }

    boolean dropDrag(float x, float y, DropZone target) {
        DragSession session = dragSession;
        if (session == null || !session.beginDrop()) {
            return false;
        }
        session.move(x, y, target);
        boolean handled = target != null && target.accepts(session.kind())
                && target.deliver(session);
        session.markHandled(handled);
        return handled;
    }

    void finishDrag() {
        clearDrag();
    }

    DragSession activeDrag() {
        return dragSession;
    }

    private void clearDrag() {
        DragSession session = dragSession;
        DragGhost ghost = dragGhost;
        dragSession = null;
        dragGhost = null;
        if (session != null) {
            session.finish();
        }
        if (ghost != null && manager != null) {
            manager.remove(ghost);
        }
    }

    private void positionGhost(float x, float y) {
        DragGhost ghost = dragGhost;
        if (ghost == null) {
            return;
        }
        float availableWidth = Math.max(1, viewport.width());
        float availableHeight = Math.max(1, viewport.height());
        Size size = ghost.preferredSize();
        float width = size.width();
        float height = size.height();
        float left = Math.max(0, Math.min(x + DragGhost.OFFSET, availableWidth - width));
        float top = Math.max(0, Math.min(y + DragGhost.OFFSET, availableHeight - height));
        ghost.setBounds(new Rect(left, top, width, height));
    }

    /**
     * Gives keyboard focus to a widget.
     *
     * @param widget widget to focus
     * @throws NullPointerException if {@code widget} is null
     * @throws IllegalArgumentException if the widget is not focusable, not interactive or not attached
     * @throws IllegalStateException if the context has no manager or is closed
     */
    public void requestFocus(Widget widget) {
        ensureOpen();
        manager().focus(Objects.requireNonNull(widget, "widget"));
    }

    /**
     * Captures pointer button events for a widget until the button is released or the capture is
     * explicitly released.
     *
     * @param widget widget that receives captured pointer events
     * @param button captured button
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the widget is not attached
     * @throws IllegalStateException if the context has no manager or is closed
     */
    public void capturePointer(Widget widget, MouseButton button) {
        ensureOpen();
        manager().capturePointer(Objects.requireNonNull(widget, "widget"),
                Objects.requireNonNull(button, "button"));
    }

    /**
     * Releases a pointer capture for a button.
     *
     * @param button released button
     * @throws NullPointerException if {@code button} is null
     * @throws IllegalStateException if the context has no manager or is closed
     */
    public void releasePointerCapture(MouseButton button) {
        ensureOpen();
        manager().releasePointerCapture(Objects.requireNonNull(button, "button"));
    }

    void releasePointerCapture(Widget owner, MouseButton button) {
        ensureOpen();
        manager().releasePointerCapture(owner, button);
    }

    /**
     * Uploads a managed font with lazy Unicode pages beyond the default character set.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @return the uploaded font
     * @throws NullPointerException if {@code data} is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     * @throws IllegalStateException if the context is closed
     */
    public Font createFont(FontData data, float pixelSize) {
        ensureOpen();
        return registerFont(renderer.createFont(data, pixelSize));
    }

    /**
     * Creates a managed font restricted to the original default character set.
     *
     * @param data source font face
     * @param pixelSize positive logical height
     * @param style requested synthetic style
     * @return font with one fixed atlas page
     * @throws NullPointerException if the font data or style is null
     * @throws IllegalStateException if the context is closed
     * @throws IllegalArgumentException if the size or face is invalid
     */
    public Font createFixedFont(FontData data, float pixelSize, FontStyle style) {
        ensureOpen();
        return registerFont(renderer.createFont(data, pixelSize, Font.defaultCodepoints(), style));
    }

    /**
     * Creates a font with lazy Unicode pages tracked until the font or context is released.
     *
     * @param primary preferred face and source of line metrics
     * @param pixelSize positive rasterization height
     * @param fallbacks faces tried in order for missing glyphs
     * @return font owned by this context
     * @throws IllegalStateException if the context is closed
     * @throws IllegalArgumentException if the size or a face is invalid
     * @throws NullPointerException if a face or the list is null
     */
    public Font createDynamicFont(FontData primary, float pixelSize, List<FontData> fallbacks) {
        ensureOpen();
        return registerFont(renderer.createDynamicFont(primary, pixelSize, fallbacks));
    }

    /**
     * Creates a managed dynamic font with a fixed budget for extra Unicode pages.
     *
     * @param primary preferred face
     * @param pixelSize logical font height
     * @param fallbacks additional faces in lookup order
     * @param pageBudget maximum extra page bytes beyond the base page
     * @return font released by this context
     * @throws IllegalStateException if the context is closed
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if a font argument or the budget is invalid
     */
    public Font createDynamicFont(FontData primary, float pixelSize, List<FontData> fallbacks, long pageBudget) {
        ensureOpen();
        return registerFont(renderer.createDynamicFont(primary, pixelSize, fallbacks, pageBudget));
    }

    /**
     * Creates a managed dynamic font with full HarfBuzz shaping, including Latin ligatures.
     *
     * @param primary preferred face and source of the line metrics
     * @param pixelSize positive logical height
     * @param fallbacks ordered alternative faces
     * @param pageBudget maximum bytes for additional pages
     * @return font released with this context
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalStateException if the context is closed or HarfBuzz is unavailable
     * @throws IllegalArgumentException if the size, face or budget is invalid
     */
    public Font createShapedFont(FontData primary, float pixelSize, List<FontData> fallbacks, long pageBudget) {
        ensureOpen();
        return registerFont(renderer.uploadFont(Font.loadShaped(primary, pixelSize, fallbacks, pageBudget)));
    }

    /**
     * Resolves a shared weight and slant variant owned by the inherited font.
     *
     * @param base managed inherited font
     * @param style requested style, regular preserves the inherited font
     * @return shared face released with the original
     * @throws IllegalStateException if the context is closed
     * @throws NullPointerException if the style is null
     * @throws IllegalArgumentException if the base font is not registered with this renderer
     */
    public Font styledFont(Font base, FontStyle style) {
        ensureOpen();
        return renderer.styledFont(base, style);
    }

    /**
     * Uploads a styled font with the default character set and up to 8 MiB of additional Unicode pages.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param style synthetic bold or italic style
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     * @throws IllegalStateException if the context is closed
     */
    public Font createFont(FontData data, float pixelSize, FontStyle style) {
        ensureOpen();
        return registerFont(renderer.createFont(data, pixelSize, style));
    }

    /**
     * Loads the best installed face of a system font family and tracks its atlas.
     *
     * @param family family name such as {@code "Arial"}
     * @param pixelSize requested line size in logical UI units
     * @param style requested face style
     * @return the uploaded font, or empty when the family is not installed
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid or a font atlas cannot be built
     * @throws IllegalStateException if the context is closed
     */
    public Optional<Font> createFont(String family, float pixelSize, FontStyle style) {
        ensureOpen();
        return renderer.createFont(family, pixelSize, style).map(this::registerFont);
    }

    /**
     * Releases a font created by this context and its atlas texture.
     * Fonts created elsewhere, already released fonts, and calls after {@link #close()} are ignored.
     *
     * @param font font to release
     * @throws NullPointerException if {@code font} is null
     */
    public void destroyFont(Font font) {
        Objects.requireNonNull(font, "font");
        if (closed || !fonts.remove(font)) {
            return;
        }
        if (defaultFont == font) {
            defaultFont = null;
        }
        renderer.destroyFont(font);
    }

    /**
     * Creates and tracks a backend texture from CPU image data.
     *
     * @param image RGBA8 image data with a top-left origin
     * @return the created texture
     * @throws NullPointerException if {@code image} is null
     * @throws IllegalStateException if the context is closed
     */
    public Texture createTexture(ImageData image) {
        return createTexture(image, TextureOptions.DEFAULT);
    }

    /**
     * Packs images and icons into one shared managed texture.
     *
     * @param images named image data at the desired resolution
     * @return atlas released on close or by passing its backing texture to destroyTexture
     * @throws NullPointerException if the map, a key or an image is null
     * @throws IllegalArgumentException if the map is empty or the images do not fit a single page
     * @throws IllegalStateException if the context has closed
     */
    public ImageAtlas createAtlas(Map<String, ImageData> images) {
        ensureOpen();
        ImageAtlas atlas = new ImageAtlas(renderer, images);
        textures.add(atlas.texture());
        return atlas;
    }

    /**
     * Creates and tracks a backend texture with explicit sampling options.
     *
     * @param image RGBA8 image data with a top-left origin
     * @param options filtering, wrapping and mipmap settings applied to the texture
     * @return the created texture
     * @throws NullPointerException if an argument is null
     * @throws IllegalStateException if the context is closed
     * @throws UnsupportedOperationException if the backend does not support custom sampling options
     */
    public Texture createTexture(ImageData image, TextureOptions options) {
        ensureOpen();
        Texture texture = renderer.createTexture(Objects.requireNonNull(image, "image"),
                Objects.requireNonNull(options, "options"));
        textures.add(texture);
        return texture;
    }

    /**
     * Rasterizes a bundled monochrome vector icon at the requested physical size for tinting.
     * Uses the current icon smoothing setting for SVG edges and texture sampling.
     *
     * @param name SVG file name in the bundled icon set; legacy PNG names are also accepted
     * @param size requested edge length in physical pixels
     * @return a texture tracked by this context
     * @throws NullPointerException if the name is null
     * @throws IllegalArgumentException if the size is not positive or the icon is missing
     * @throws IllegalStateException if the context is closed
     */
    public Texture createBundledIcon(String name, int size) {
        ensureOpen();
        Objects.requireNonNull(name, "name");
        String svg = name.endsWith(".png") ? name.substring(0, name.length() - 4) + ".svg" : name;
        ImageData image = ImageData.fromResource("/assets/icons/" + svg, size, size, iconSmoothing);
        // With straight alpha, linear sampling must interpolate coverage without fading the tint.
        image.whiten();
        try {
            return createTexture(image, iconSmoothing ? TextureOptions.DEFAULT : TextureOptions.PIXEL_ART);
        } catch (UnsupportedOperationException unsupportedSampling) {
            return createTexture(image);
        }
    }

    /**
     * Reports whether bundled icons use antialiased edges and linear sampling.
     *
     * @return true if smoothing is enabled (the default)
     */
    public boolean iconSmoothing() {
        return iconSmoothing;
    }

    void setIconSmoothing(boolean enabled) {
        iconSmoothing = enabled;
    }

    /**
     * Acquires a shared bundled icon and increments its reference count.
     * Icons with the same name, pixel size and smoothing setting reuse one texture.
     *
     * @param name bundled icon resource name
     * @param size icon edge length in physical pixels
     * @return the shared icon texture
     * @throws NullPointerException if {@code name} is null
     * @throws IllegalArgumentException if the size is not positive or the icon is missing
     * @throws IllegalStateException if the context is closed
     */
    public Texture acquireIcon(String name, int size) {
        ensureOpen();
        IconKey key = new IconKey(name, size, iconSmoothing);
        SharedIcon icon = icons.get(key);
        if (icon == null) {
            icon = new SharedIcon(createBundledIcon(name, size));
            icons.put(key, icon);
        }
        icon.references++;
        return icon.texture;
    }

    /**
     * Releases one reference to a shared bundled icon and destroys it when no references remain.
     * Textures not acquired through {@link #acquireIcon(String, int)} are ignored.
     *
     * @param texture icon texture to release
     * @throws NullPointerException if {@code texture} is null
     */
    public void releaseIcon(Texture texture) {
        Objects.requireNonNull(texture, "texture");
        Iterator<SharedIcon> iterator = icons.values().iterator();
        while (iterator.hasNext()) {
            SharedIcon icon = iterator.next();
            if (icon.texture == texture) {
                if (--icon.references == 0) {
                    iterator.remove();
                    destroyTexture(texture);
                }
                return;
            }
        }
    }

    /**
     * Releases several shared bundled icons and suppresses later cleanup failures.
     * Every texture is attempted even when one release fails.
     *
     * @param textures icon textures to release
     * @throws NullPointerException if the collection or an element is null
     * @throws RuntimeException the first cleanup failure, with later failures suppressed
     */
    public void releaseIcons(Collection<Texture> textures) {
        Objects.requireNonNull(textures, "textures");
        RuntimeException failure = null;
        for (Texture texture : textures) {
            try {
                releaseIcon(texture);
            } catch (RuntimeException exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Releases a texture created by this context.
     * Textures created elsewhere, already released textures, and calls after {@link #close()} are
     * ignored.
     *
     * @param texture texture to release
     * @throws NullPointerException if {@code texture} is null
     */
    public void destroyTexture(Texture texture) {
        Objects.requireNonNull(texture, "texture");
        if (closed || !textures.remove(texture)) {
            return;
        }
        renderer.destroyTexture(texture);
    }

    /**
     * Releases every font and texture created through this context.
     * The graphics context that owns the backend resources must be current. Closing is idempotent.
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
        Throwable failure = null;
        try {
            clearDrag();
        } catch (RuntimeException | Error exception) {
            failure = exception;
        }
        try {
            defaultCursor = null;
            setCursor(Cursor.DEFAULT);
        } catch (RuntimeException | Error exception) {
            failure = Widget.recordFailure(failure, exception);
        }
        List<CompletableFuture<?>> pending;
        synchronized (tasks) {
            closed = true;
            tasks.clear();
            pending = List.copyOf(pendingLoads);
        }
        pending.forEach(future -> future.cancel(false));
        animator.clear();
        for (Font font : List.copyOf(fonts)) {
            try {
                renderer.destroyFont(font);
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        for (Texture texture : List.copyOf(textures)) {
            try {
                renderer.destroyTexture(texture);
            } catch (RuntimeException | Error exception) {
                failure = Widget.recordFailure(failure, exception);
            }
        }
        fonts.clear();
        textures.clear();
        icons.clear();
        defaultFont = null;
        if (failure != null) {
            Widget.rethrowFailure(failure);
        }
    }

    void setViewport(Viewport viewport) {
        Objects.requireNonNull(viewport, "viewport");
        this.viewport = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
        scaleX = viewport.scaleX();
        scaleY = viewport.scaleY();
    }

    void setTheme(Theme theme) {
        this.theme = Objects.requireNonNull(theme, "theme");
        controlStyle = theme.controlStyle();
        panelStyle = theme.panelStyle();
    }

    WidgetStyle controlStyle() {
        return controlStyle;
    }

    WidgetStyle panelStyle() {
        return panelStyle;
    }

    void setDefaultFont(Font font) {
        defaultFont = Objects.requireNonNull(font, "font");
    }

    void widgetStateChanged() {
        if (manager != null) {
            manager.pruneInteraction();
        }
    }

    boolean presentsTooltip(Widget owner, Widget tooltip) {
        return manager != null && manager.presentsTooltip(owner, tooltip);
    }

    private WidgetManager manager() {
        if (manager == null) {
            throw new IllegalStateException("UI context is not attached to a widget manager.");
        }
        return manager;
    }

    private Font registerFont(Font font) {
        fonts.add(font);
        return font;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("UI context is closed.");
        }
    }

    static <T> Set<T> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static final class DragGhost extends Panel {
        private static final float OFFSET = 14;
        private static final float PADDING = 10;
        private static final float RADIUS = 7;
        private static final float MIN_HEIGHT = 26;

        private final String text;

        private DragGhost(String text) {
            this.text = text;
            setAlwaysOnTop(true);
        }

        /**
         * Returns the panel style with compact preview padding and a small corner radius.
         *
         * @return the preview style, or null when the preview is not attached
         */
        @Override
        protected WidgetStyle defaultStyle() {
            WidgetStyle base = super.defaultStyle();
            if (base == null) {
                return null;
            }
            return new WidgetStyle(base.background(), base.hoverBackground(),
                    base.pressedBackground(), base.disabledBackground(), base.text(),
                    base.disabledText(), base.border(), base.focusBorder(), RADIUS, PADDING, 1);
        }

        /**
         * Reports the preview size derived from its text and padding.
         *
         * @return the content-based preview size, or a small square before a font is available
         */
        private Size preferredSize() {
            Font font = font();
            if (font == null || text.isEmpty()) {
                return new Size(MIN_HEIGHT, MIN_HEIGHT);
            }
            Size measured = font.measure(text);
            return new Size(measured.width() + PADDING * 2,
                    Math.max(MIN_HEIGHT, measured.height() + PADDING * 2));
        }

        /**
         * Measures the preview from its text instead of the available viewport size.
         *
         * @param constraints available and required dimensions
         * @return the content-based preview size
         */
        @Override
        protected Size onMeasure(LayoutConstraints constraints) {
            return preferredSize();
        }

        /**
         * Paints the preview surface and its label.
         *
         * @param renderer drawing manager for the current frame
         * @param frame timing information for the current frame
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            super.onDraw(renderer, frame);
            Font font = font();
            WidgetStyle style = style();
            if (font == null || style == null || text.isEmpty() || localBounds().isEmpty()) {
                return;
            }
            renderer.text(font, text, PADDING, localBounds().height() / 2,
                    style.text(WidgetState.NORMAL), HorizontalAlignment.LEFT,
                    VerticalAlignment.CENTER);
        }

        /**
         * Keeps the preview from intercepting hover or pointer input.
         *
         * @param x horizontal coordinate relative to the preview's top-left corner
         * @param y vertical coordinate relative to the preview's top-left corner
         * @return always null
         */
        @Override
        public Widget hitTest(float x, float y) {
            return null;
        }
    }

    private record IconKey(String resource, int size, boolean smooth) {
    }

    private static final class SharedIcon {
        private final Texture texture;
        private int references;

        private SharedIcon(Texture texture) {
            this.texture = texture;
        }
    }
}
