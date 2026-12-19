package com.lixui.render;

import com.lixui.geometry.Insets;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ShapeCommand;
import com.lixui.text.Font;
import com.lixui.text.FontData;
import com.lixui.text.FontStyle;
import com.lixui.text.Glyph;
import com.lixui.text.HorizontalAlignment;
import com.lixui.text.SystemFonts;
import com.lixui.text.TextDecoration;
import com.lixui.text.TextGlyph;
import com.lixui.text.TextLayout;
import com.lixui.text.TextStyle;
import com.lixui.text.VerticalAlignment;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Backend-specific drawing manager used by widgets and custom draw code.
 * It owns a {@link DrawList}, exposes raw primitives, gradients, transforms, text and stencil masks,
 * and submits the completed list to the registered {@link RenderBackend}.
 * Drawing methods are valid only between {@link #begin()} and {@link #end()}.
 * Masks require a stencil buffer in OpenGL or a depth/stencil attachment in Vulkan.
 */
public final class RenderManager {
    private static final Rect FULL_UV = new Rect(0, 0, 1, 1);
    private static final Paint MASK_PAINT = Paint.solid(Color.WHITE);
    private final RenderBackend backend;
    private final RasterCache rasters;
    private boolean scaleAware;
    private boolean msdf = true;
    private boolean msdfUnavailable;
    private final DrawList drawList = new DrawList(Rect.EMPTY);
    private final Deque<Transform> transforms = new ArrayDeque<>();
    private final Map<Font, Texture> fontAtlases = new IdentityHashMap<>();
    private final Map<List<TextGlyph>, PositionedRun> snappedRuns = new IdentityHashMap<>();
    private final Map<Font, Map<FontStyle, Font>> styles = new IdentityHashMap<>();
    private final Map<Font, Map<ImageData, Texture>> dynamicPages = new IdentityHashMap<>();
    private final MaskMesh<Rect> rectangularMask = new MaskMesh<>();
    private final MaskMesh<Rect> roundedMask = new MaskMesh<>();
    private final MaskMesh<Point> ellipticalMask = new MaskMesh<>();
    private final LinkedHashMap<Curve, List<MeshVertex>> curves = new LinkedHashMap<>(32, 0.75f, true);
    private Polyline lastPolyline;
    private Viewport viewport;
    private Rect logicalViewport = Rect.EMPTY;
    private Antialiasing antialiasing = Antialiasing.LOW;
    private ShapeTessellator tessellator = Antialiasing.LOW.tessellator();
    private float opacity = 1;
    private Paint gradientSource;
    private Paint fadedGradient;
    private float gradientOpacity;
    private boolean drawing;
    private long resourceRevision;

    /** Reusable drawing commands for one static element. Record only balanced rendering scopes. */
    public static final class PaintCache {
        private RenderManager owner;
        private long revision;
        private Transform transform;
        private Rect clip;
        private Viewport viewport;
        private Antialiasing edges;
        private float opacity;
        private List<DrawCommand> commands;

        /** Creates an empty recording. */
        public PaintCache() {
        }

        /** Discards recorded commands and releases references to their resources. */
        public void invalidate() {
            owner = null;
            commands = null;
        }
    }

    /**
     * Replays a stable drawing or records it at the current transform, clip and opacity.
     * The action must balance all scopes and have no required side effects. Invalidate the
     * cache when its contents change. Children can be drawn independently after this call.
     *
     * @param cache recording owned by a single element
     * @param paint drawing to execute on a cache miss
     * @throws IllegalStateException if no frame is active
     * @throws NullPointerException if either argument is null
     */
    public void drawCached(PaintCache cache, Runnable paint) {
        Objects.requireNonNull(paint, "paint");
        if (!drawing) {
            throw new IllegalStateException("A frame must be active.");
        }
        if (cache.owner == this && cache.commands != null && cache.revision == resourceRevision
                && cache.opacity == opacity && cache.edges == antialiasing && cache.viewport.equals(viewport)
                && cache.transform.equals(currentTransform()) && cache.clip.equals(clip())) {
            drawList.replay(cache.commands);
            return;
        }
        cache.commands = null;
        cache.owner = this;
        cache.revision = resourceRevision;
        cache.transform = currentTransform();
        cache.clip = clip();
        cache.viewport = viewport;
        cache.edges = antialiasing;
        cache.opacity = opacity;
        List<DrawCommand> commands = drawList.commands();
        int start = commands.size();
        paint.run();
        if (cache.owner == this) {
            cache.commands = List.copyOf(commands.subList(start, commands.size()));
        }
    }

    /**
     * Creates a render manager for the supplied backend.
     *
     * @param backend backend that receives completed draw lists
     * @throws NullPointerException if {@code backend} is null
     */
    public RenderManager(RenderBackend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
        rasters = new RasterCache(backend);
        transforms.push(Transform.IDENTITY);
    }

    /**
     * Rasterizes text and non-repeated SVG images at their physical display size.
     * WidgetManager enables this by default. Direct rendering keeps fixed textures by default.
     * Variants are cached across frames and released with their original resources.
     *
     * @param enabled true to follow viewport density and affine scaling
     */
    public void setScaleAwareRasterization(boolean enabled) {
        if (scaleAware != enabled) {
            scaleAware = enabled;
            resourceRevision++;
        }
    }

    /**
     * Selects multichannel distance fields for enlarged text of at least 36 physical pixels.
     * Enabled by default when scale-aware rasterization and backend support are both available.
     *
     * @param enabled false to always rasterize bitmap variants
     */
    public void setMsdfEnabled(boolean enabled) {
        if (msdf != enabled) {
            msdf = enabled;
            resourceRevision++;
        }
    }

    /**
     * Sets the physical framebuffer and logical UI viewport.
     *
     * @param viewport target viewport
     * @throws NullPointerException if {@code viewport} is null
     */
    public void resize(Viewport viewport) {
        Objects.requireNonNull(viewport, "viewport");
        backend.resize(viewport);
        snappedRuns.clear();
        this.viewport = viewport;
        logicalViewport = new Rect(0, 0, viewport.logicalWidth(), viewport.logicalHeight());
    }

    /**
     * Returns the logical viewport used by drawing commands.
     *
     * @return the current logical viewport, or an empty rectangle before the first resize
     */
    public Rect viewport() {
        return logicalViewport;
    }

    /**
     * Starts a new frame and resets the command list.
     *
     * @throws IllegalStateException if {@link #resize(Viewport)} has not been called or a frame is
     *                               already in progress
     */
    public void begin() {
        if (viewport == null) {
            throw new IllegalStateException("resize must be called before begin.");
        }
        if (drawing) {
            throw new IllegalStateException("A frame is already in progress.");
        }
        if (rasters.trim()) {
            resourceRevision++;
        }
        transforms.clear();
        transforms.push(Transform.IDENTITY);
        tessellator = antialiasing.tessellator();
        drawList.reset(logicalViewport);
        drawList.setSmoothEdges(antialiasing != Antialiasing.OFF);
        drawing = true;
    }

    /**
     * Submits the current command list to the backend and finishes the frame.
     *
     * @throws IllegalStateException if no frame is active or a mask scope is still open
     */
    public void end() {
        if (!drawing) {
            throw new IllegalStateException("begin must be called before end.");
        }
        drawing = false;
        if (drawList.hasActiveMasks()) {
            throw new IllegalStateException("Every mask must be popped before ending the frame.");
        }
        backend.draw(drawList);
    }

    /**
     * Discards the current frame without submitting it to the backend.
     * Calling this method without an active frame is harmless.
     */
    public void abort() {
        drawing = false;
        drawList.reset(logicalViewport);
        transforms.clear();
        transforms.push(Transform.IDENTITY);
    }

    /**
     * Appends a rectangle with sharp corners.
     *
     * @param bounds rectangle to fill
     * @param color fill color
     * @throws NullPointerException if {@code bounds} or {@code color} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void rect(Rect bounds, Color color) {
        fillRect(bounds, Paint.solid(color));
    }

    /**
     * Appends a rounded rectangle.
     *
     * @param bounds rectangle to fill
     * @param radius corner radius in logical UI units
     * @param color fill color
     * @throws NullPointerException if {@code bounds} or {@code color} is null
     * @throws IllegalArgumentException if the radius is negative or non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void roundedRect(Rect bounds, float radius, Color color) {
        fillRoundedRect(bounds, radius, Paint.solid(color));
    }

    /**
     * Appends a texture with the full normalized UV range and no tint.
     * The current transform is applied to the destination rectangle.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @throws NullPointerException if {@code texture} or {@code bounds} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void image(Texture texture, Rect bounds) {
        image(texture, bounds, FULL_UV, ImageStyle.FILL, 0, Color.WHITE);
    }

    /**
     * Appends a texture region with no tint.
     * The UV region selects a normalized top-left sub-rectangle, which makes the overload suitable
     * for sampling sprites from an atlas. The current transform is applied to the destination
     * rectangle.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param uv sampled texture region
     * @throws NullPointerException if any argument is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void image(Texture texture, Rect bounds, Rect uv) {
        image(texture, bounds, uv, ImageStyle.FILL, 0, Color.WHITE);
    }

    /**
     * Appends a textured rounded rectangle.
     * The current transform is applied to the destination rectangle.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param radius corner radius in logical UI units
     * @param uv sampled texture region
     * @param tint straight-alpha tint multiplied with the sampled texel
     * @throws NullPointerException if any reference argument is null
     * @throws IllegalArgumentException if the radius is negative or non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void image(Texture texture, Rect bounds, float radius, Rect uv, Color tint) {
        image(texture, bounds, uv, ImageStyle.FILL, radius, tint);
    }

    /**
     * Draws a Gaussian-filtered image fitted to the destination. The filter samples up to
     * nine points per axis, increasing their spacing for wider blurs.
     *
     * @param source standalone texture with a top-left origin
     * @param bounds destination in local units
     * @param sigma positive standard deviation in source texels
     * @throws IllegalArgumentException if sigma is invalid or the source is an atlas region
     * @throws IllegalStateException outside a frame
     * @throws NullPointerException if the source or bounds are null
     */
    public void gaussianBlur(Texture source, Rect bounds, float sigma) {
        list().blur(Objects.requireNonNull(source), bounds, 0, sigma, false, applyOpacity(Color.WHITE),
                currentTransform());
    }

    /**
     * Draws a blurred part of a separate full-viewport scene texture behind a panel.
     * The snapshot stays aligned with the viewport as the panel moves. It must be readable
     * during this pass and must not be the active render target.
     *
     * @param scene standalone snapshot with a top-left origin
     * @param bounds panel rectangle in local units
     * @param radius panel corner radius
     * @param sigma positive standard deviation in snapshot texels
     * @throws IllegalArgumentException for an atlas region or an invalid radius or sigma
     * @throws IllegalStateException outside a frame
     * @throws NullPointerException if the scene or bounds are null
     */
    public void backgroundBlur(Texture scene, Rect bounds, float radius, float sigma) {
        list().blur(Objects.requireNonNull(scene), bounds, radius, sigma, true, applyOpacity(Color.WHITE),
                currentTransform());
    }

    /**
     * Draws a soft shadow around and inside a rounded rectangle. Draw the caster afterwards.
     *
     * @param bounds local caster bounds including the desired offset
     * @param radius caster corner radius
     * @param sigma positive falloff width in local units
     * @param color shadow color and peak opacity
     * @throws IllegalArgumentException if radius or sigma is invalid
     * @throws IllegalStateException outside a frame
     * @throws NullPointerException if bounds or color is null
     */
    public void softShadow(Rect bounds, float radius, float sigma, Color color) {
        list().blur(null, bounds, radius, sigma, false, applyOpacity(color), currentTransform());
    }

    /**
     * Appends a texture region with explicit layout settings and no tint.
     * The style controls aspect-preserving fits, anchoring and tiled repetition.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param uv sampled texture region
     * @param style placement and repetition settings
     * @throws NullPointerException if any argument is null
     * @throws IllegalArgumentException if the style repeats an axis clamped by the texture
     * @throws IllegalStateException if no frame is in progress
     */
    public void image(Texture texture, Rect bounds, Rect uv, ImageStyle style) {
        image(texture, bounds, uv, style, 0, Color.WHITE);
    }

    /**
     * Appends a textured rounded rectangle with explicit layout settings.
     * The current transform is applied to the resolved destination rectangle.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param uv sampled texture region
     * @param style placement and repetition settings
     * @param radius corner radius in logical UI units
     * @param tint straight-alpha tint multiplied with the sampled texel
     * @throws NullPointerException if any reference argument is null
     * @throws IllegalArgumentException if the radius is invalid or the style repeats a clamped axis
     * @throws IllegalStateException if no frame is in progress
     */
    public void image(Texture texture, Rect bounds, Rect uv, ImageStyle style, float radius, Color tint) {
        if (scaleAware && rasters.vector(texture) && FULL_UV.equals(uv)
                && style.repeat() == ImageRepeat.NONE && !bounds.isEmpty()) {
            DrawList target = list();
            Transform transform = currentTransform();
            var quad = ImageLayout.resolve(bounds, uv, texture.width(), texture.height(), style);
            Rect tile = quad.bounds();
            float scale = rasterScale(transform);
            int width = Math.round(tile.width() * scale / quad.uv().width());
            int height = Math.round(tile.height() * scale / quad.uv().height());
            if (width > 0 && height > 0 && width <= 4096 && height <= 4096) {
                Texture physical = rasters.vector(texture, width, height);
                if (pixelAligned(transform)) {
                    tile = new Rect(tile.x(), tile.y(), width * quad.uv().width() / scale,
                            height * quad.uv().height() / scale);
                    tile = snapToPixel(tile, transform);
                }
                target.image(physical, tile, radius, quad.uv(), applyOpacity(tint), transform);
                return;
            }
        }
        list().image(texture, bounds, radius, uv, applyOpacity(tint), currentTransform(), style);
    }

    /**
     * Draws a tinted icon, aligning its slot to physical pixels under translation.
     *
     * @param texture icon texture to sample
     * @param bounds icon slot in logical units
     * @param style image placement in the slot
     * @param tint color multiplied with the sampled texels
     * @throws NullPointerException if any argument is null
     * @throws IllegalStateException if no frame is in progress
     * @throws IllegalArgumentException if the style repeats a clamped axis
     */
    public void icon(Texture texture, Rect bounds, ImageStyle style, Color tint) {
        if (scaleAware && rasters.vector(texture)) {
            image(texture, bounds, FULL_UV, style, 0, tint);
            return;
        }
        DrawList target = list();
        Transform transform = currentTransform();
        Rect slot = snapToPixel(bounds, transform);
        if (isTranslation(transform) && texture.width() == Math.round(slot.width() * viewport.scaleX())
                && texture.height() == Math.round(slot.height() * viewport.scaleY())) {
            // A native-size icon must span whole texels even when the display scale is fractional.
            slot = new Rect(slot.x(), slot.y(), texture.width() / viewport.scaleX(),
                    texture.height() / viewport.scaleY());
        }
        target.image(texture, slot, 0, FULL_UV, applyOpacity(tint), transform, style);
    }

    /**
     * Appends a nine-patch texture with the full normalized UV range and no tint.
     * Corners keep their source pixel size, edges stretch along one axis and the center stretches
     * along both. Insets are measured in source pixels from the sampled region's edges.
     * The current transform is applied to every patch.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param insets source pixel insets that separate corners from edges and center
     * @throws NullPointerException if any argument is null
     * @throws IllegalArgumentException if the insets leave no positive center region
     * @throws IllegalStateException if no frame is in progress
     */
    public void ninePatch(Texture texture, Rect bounds, Insets insets) {
        ninePatch(texture, bounds, insets, FULL_UV, Color.WHITE);
    }

    /**
     * Appends a nine-patch texture sampled from an explicit UV region with a tint.
     * Corners keep their source pixel size, edges stretch along one axis and the center stretches
     * along both. The current transform is applied to every patch.
     *
     * @param texture texture to draw
     * @param bounds destination rectangle
     * @param insets source pixel insets inside the sampled region
     * @param uv sampled texture region
     * @param tint straight-alpha tint multiplied with the sampled texels
     * @throws NullPointerException if any reference argument is null
     * @throws IllegalArgumentException if the insets leave no positive center region
     * @throws IllegalStateException if no frame is in progress
     */
    public void ninePatch(Texture texture, Rect bounds, Insets insets, Rect uv, Color tint) {
        list().ninePatch(texture, bounds, insets, uv, applyOpacity(tint), currentTransform());
    }

    /**
     * Rasterizes a TrueType font and uploads its glyph atlas to the backend.
     * The default page covers printable ASCII, Latin-1 and Cyrillic. Additional pages are loaded
     * on demand up to 8 MiB. Pass an explicit code point array for fixed coverage. The returned font is
     * bound to this render manager and must be released with {@link #destroyFont(Font)} when it is
     * no longer needed, unless the backend is closed first.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @return the uploaded font
     * @throws NullPointerException if {@code data} is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     */
    public Font createFont(FontData data, float pixelSize) {
        return uploadFont(Font.load(data, pixelSize));
    }

    /**
     * Creates a regular font with additional Unicode pages uploaded when first drawn.
     * Release all pages together with {@link #destroyFont(Font)}.
     *
     * @param primary preferred face and source of line metrics
     * @param pixelSize positive rasterization height
     * @param fallbacks ordered list of faces for unsupported characters
     * @return font owned by this manager
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if the size or a face is invalid
     */
    public Font createDynamicFont(FontData primary, float pixelSize, List<FontData> fallbacks) {
        return createDynamicFont(primary, pixelSize, fallbacks, Long.MAX_VALUE);
    }

    /**
     * Creates a dynamic font with a budget for additional Unicode pages.
     *
     * @param primary preferred font face
     * @param pixelSize logical font height
     * @param fallbacks faces tried when a glyph is missing
     * @param pageBudget maximum additional RGBA page bytes beyond the base atlas
     * @return managed font, released through destroyFont
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if the size, budget or a face is invalid
     */
    public Font createDynamicFont(FontData primary, float pixelSize, List<FontData> fallbacks, long pageBudget) {
        return uploadFont(Font.loadDynamic(primary, pixelSize, fallbacks, pageBudget));
    }

    /**
     * Rasterizes a TrueType font with letter spacing and uploads its glyph atlas to the backend.
     * The default character set covers printable ASCII, Latin-1 and Cyrillic.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the uploaded font
     * @throws NullPointerException if {@code data} is null
     * @throws IllegalArgumentException if the size or spacing is invalid, or the data has no
     *                                  TrueType outlines
     */
    public Font createFont(FontData data, float pixelSize, float letterSpacing) {
        return uploadFont(Font.load(data, pixelSize, letterSpacing));
    }

    /**
     * Rasterizes a styled TrueType font and uploads its glyph atlas to the backend.
     * The default character set covers printable ASCII, Latin-1 and Cyrillic. Bold and italic are
     * synthetic: coverage is thickened and glyphs are sheared while the atlas is baked.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param style synthetic bold or italic style
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     */
    public Font createFont(FontData data, float pixelSize, FontStyle style) {
        return uploadFont(Font.load(data, pixelSize, style));
    }

    /**
     * Rasterizes a styled TrueType font with letter spacing and uploads its glyph atlas.
     * The default character set covers printable ASCII, Latin-1 and Cyrillic.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param style synthetic bold or italic style
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or spacing is invalid, or the data has no
     *                                  TrueType outlines
     */
    public Font createFont(FontData data, float pixelSize, FontStyle style, float letterSpacing) {
        return uploadFont(Font.load(data, pixelSize, style, letterSpacing));
    }

    /**
     * Rasterizes a TrueType font for an explicit set of Unicode code points and uploads its atlas.
     * Kerning pairs are baked when at most 512 code points are requested.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or a code point is invalid, the data has no
     *                                  TrueType outlines, or the atlas is too large
     */
    public Font createFont(FontData data, float pixelSize, int[] codepoints) {
        return createFont(data, pixelSize, codepoints, FontStyle.REGULAR, 0);
    }

    /**
     * Rasterizes a styled TrueType font for an explicit set of Unicode code points and uploads its atlas.
     * Kerning pairs are baked when at most 512 code points are requested.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @param style synthetic bold or italic style
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or a code point is invalid, the data has no
     *                                  TrueType outlines, or the atlas is too large
     */
    public Font createFont(FontData data, float pixelSize, int[] codepoints, FontStyle style) {
        return createFont(data, pixelSize, codepoints, style, 0);
    }

    /**
     * Rasterizes a styled TrueType font with letter spacing for explicit code points and uploads its atlas.
     * Kerning pairs are baked when at most 512 code points are requested.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @param style synthetic bold or italic style
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the uploaded font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or spacing is invalid, a code point is out of
     *                                  range, the data has no TrueType outlines, or the atlas is too large
     */
    public Font createFont(FontData data, float pixelSize, int[] codepoints,
                           FontStyle style, float letterSpacing) {
        return uploadFont(Font.load(data, pixelSize, codepoints, style, letterSpacing));
    }

    /**
     * Uploads a font prepared on a worker thread. Call this on the render thread.
     *
     * @param font CPU font with a baked base page
     * @return the same font registered with this renderer
     * @throws NullPointerException if the font is null
     * @throws IllegalArgumentException if the font is already registered
     */
    public Font uploadFont(Font font) {
        if (fontAtlases.containsKey(font)) {
            throw new IllegalArgumentException("Font already registered.");
        }
        fontAtlases.put(font, backend.createTexture(font.atlas()));
        if (font.isDynamic()) {
            dynamicPages.put(font, new IdentityHashMap<>());
        }
        return font;
    }

    /**
     * Loads the best installed face of a system font family and uploads its glyph atlas.
     * A real bold or italic face is used when the system provides one; otherwise the regular face is
     * rasterized with the synthetic style. The result is empty when the family is not installed.
     *
     * @param family family name such as {@code "Arial"}
     * @param pixelSize requested line size in logical UI units
     * @param style requested face style
     * @return the uploaded font, or empty when the family is not installed
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid or a font atlas cannot be built
     */
    public Optional<Font> createFont(String family, float pixelSize, FontStyle style) {
        return createFont(family, pixelSize, style, 0);
    }

    /**
     * Loads the best installed face of a system font family with letter spacing and uploads its atlas.
     * A real bold or italic face is used when the system provides one; otherwise the regular face is
     * rasterized with the synthetic style. The result is empty when the family is not installed.
     *
     * @param family family name such as {@code "Arial"}
     * @param pixelSize requested line size in logical UI units
     * @param style requested face style
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the uploaded font, or empty when the family is not installed
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or spacing is invalid, or a font atlas cannot be built
     */
    public Optional<Font> createFont(String family, float pixelSize, FontStyle style,
                                     float letterSpacing) {
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(style, "style");
        Optional<FontData> regular = SystemFonts.find(family);
        if (regular.isEmpty()) {
            return Optional.empty();
        }
        Optional<FontData> face = style == FontStyle.REGULAR
                ? regular : SystemFonts.find(family, style);
        Font font = face
                .map(data -> Font.load(data, pixelSize, FontStyle.REGULAR, letterSpacing))
                .orElseGet(() -> Font.load(regular.get(), pixelSize, style, letterSpacing));
        return Optional.of(uploadFont(font));
    }

    /**
     * Resolves a managed synthetic face for labels without an explicit family.
     * Variants are shared and released automatically when the original font is destroyed.
     *
     * @param base inherited font
     * @param style requested style, regular preserves the inherited face
     * @return managed face for this style
     * @throws NullPointerException if the style is null
     * @throws IllegalArgumentException if the base font is not registered with this renderer
     */
    public Font styledFont(Font base, FontStyle style) {
        requireAtlas(base);
        if (style == FontStyle.REGULAR || base.style() == style) {
            return base;
        }
        Map<FontStyle, Font> family = styles.computeIfAbsent(base, ignored -> new EnumMap<>(FontStyle.class));
        Font result = family.get(style);
        if (result == null || !fontAtlases.containsKey(result)) {
            result = uploadFont(base.styled(style));
            family.put(style, result);
        }
        return result;
    }

    /**
     * Releases the atlas texture of a font created by this render manager.
     * Fonts that were already released, or that belong to another render manager, are ignored.
     *
     * @param font font to release
     * @throws NullPointerException if {@code font} is null
     */
    public void destroyFont(Font font) {
        resourceRevision++;
        Objects.requireNonNull(font, "font");
        Map<FontStyle, Font> family = styles.remove(font);
        if (family != null) {
            family.values().forEach(this::destroyFont);
        }
        rasters.remove(font);
        snappedRuns.clear();
        Texture atlas = fontAtlases.remove(font);
        Map<ImageData, Texture> pages = dynamicPages.remove(font);
        if (pages != null) {
            pages.values().forEach(backend::destroyTexture);
        }
        if (atlas != null) {
            backend.destroyTexture(atlas);
        }
    }

    /**
     * Draws a text block with its top-left corner at the supplied point.
     * Newlines start a new line, tabs advance by four spaces and unsupported code points are
     * skipped. The current transform and clip apply to every glyph.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position top-left corner of the first line
     * @param color straight-alpha text color
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Color color) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), Paint.solid(color));
    }

    /**
     * Draws a text block with its top-left corner at the supplied coordinates.
     * Newlines start a new line, tabs advance by four spaces and unsupported code points are
     * skipped. The current transform and clip apply to every glyph.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal origin in logical UI units
     * @param y vertical origin in logical UI units
     * @param color straight-alpha text color
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Color color) {
        Objects.requireNonNull(color, "color");
        text(font, text, x, y, Paint.solid(color));
    }

    /**
     * Draws a text block filled with a paint.
     * The paint is evaluated in layout coordinates, before the current transform, and sampled at
     * each glyph center, so gradients transition between glyphs. Newlines start a new line, tabs
     * advance by four spaces and unsupported code points are skipped.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position top-left corner of the first line
     * @param paint text paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Paint paint) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), paint);
    }

    /**
     * Draws a text block filled with a paint.
     * The paint is evaluated in layout coordinates, before the current transform, and sampled at
     * each glyph center, so gradients transition between glyphs. Newlines start a new line, tabs
     * advance by four spaces and unsupported code points are skipped.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal origin in logical UI units
     * @param y vertical origin in logical UI units
     * @param paint text paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Paint paint) {
        text(font, text, x, y, paint, HorizontalAlignment.LEFT, VerticalAlignment.TOP);
    }

    /**
     * Draws a color-filled text block aligned against the supplied anchor point.
     * Multiline text aligns every line horizontally; the block is aligned vertically as a whole.
     * The current transform and clip apply to every glyph.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position text anchor
     * @param color straight-alpha text color
     * @param horizontal horizontal alignment relative to the anchor
     * @param vertical vertical alignment relative to the anchor
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Color color,
                     HorizontalAlignment horizontal, VerticalAlignment vertical) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), Paint.solid(color), horizontal, vertical);
    }

    /**
     * Draws a color-filled text block aligned against the supplied anchor coordinates.
     * Multiline text aligns every line horizontally; the block is aligned vertically as a whole.
     * The current transform and clip apply to every glyph.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param color straight-alpha text color
     * @param horizontal horizontal alignment relative to the anchor
     * @param vertical vertical alignment relative to the anchor
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Color color,
                     HorizontalAlignment horizontal, VerticalAlignment vertical) {
        Objects.requireNonNull(color, "color");
        text(font, text, x, y, Paint.solid(color), horizontal, vertical);
    }

    /**
     * Draws a paint-filled text block aligned against the supplied anchor point.
     * Multiline text aligns every line horizontally; the block is aligned vertically as a whole.
     * The paint is evaluated in layout coordinates, before the current transform.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position text anchor
     * @param paint text paint
     * @param horizontal horizontal alignment relative to the anchor
     * @param vertical vertical alignment relative to the anchor
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Paint paint,
                     HorizontalAlignment horizontal, VerticalAlignment vertical) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), paint, horizontal, vertical);
    }

    /**
     * Draws a paint-filled text block aligned against the supplied anchor coordinates.
     * Multiline text aligns every line horizontally; the block is aligned vertically as a whole.
     * The paint is evaluated in layout coordinates, before the current transform, and sampled at
     * each glyph center, so gradients transition between glyphs.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param paint text paint
     * @param horizontal horizontal alignment relative to the anchor
     * @param vertical vertical alignment relative to the anchor
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Paint paint,
                     HorizontalAlignment horizontal, VerticalAlignment vertical) {
        Objects.requireNonNull(horizontal, "horizontal");
        Objects.requireNonNull(vertical, "vertical");
        drawText(font, text, x, y, paint, font.layoutRelative(text, horizontal, vertical));
    }

    /**
     * Draws a text block with wrapping and truncation options.
     * The anchor and alignments are taken from {@code style}. The current transform and clip apply
     * to every glyph.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param paint text paint
     * @param style layout options
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Paint paint, TextStyle style) {
        Objects.requireNonNull(style, "style");
        drawText(font, text, x, y, paint, font.layoutBlockRelative(text, style).glyphs());
    }

    /**
     * Draws a text block with wrapping and truncation options at a point anchor.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position text anchor
     * @param paint text paint
     * @param style layout options
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Paint paint, TextStyle style) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), paint, style);
    }

    /**
     * Draws a color-filled text block with wrapping and truncation options.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param color straight-alpha text color
     * @param style layout options
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, float x, float y, Color color, TextStyle style) {
        Objects.requireNonNull(color, "color");
        text(font, text, x, y, Paint.solid(color), style);
    }

    /**
     * Draws a color-filled text block with wrapping and truncation options at a point anchor.
     *
     * @param font font created by this render manager
     * @param text text to draw
     * @param position text anchor
     * @param color straight-alpha text color
     * @param style layout options
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the font was not created by this render manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void text(Font font, String text, Point position, Color color, TextStyle style) {
        Objects.requireNonNull(position, "position");
        text(font, text, position.x(), position.y(), color, style);
    }

    /**
     * Draws a positioned layout with colors selected by UTF-16 source index.
     * The current opacity, clip and transform apply to all glyphs.
     *
     * @param layout text positioned relative to the anchor
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param colorAt color for each drawn glyph, using the truncation index for an ellipsis
     * @throws NullPointerException if the layout, callback or a returned color is null
     * @throws IllegalArgumentException if the layout font belongs to another manager
     * @throws IllegalStateException if no frame is in progress
     */
    public void textLayout(TextLayout layout, float x, float y, IntFunction<Color> colorAt) {
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(colorAt, "colorAt");
        DrawList target = list();
        Texture atlas = requireAtlas(layout.font());
        Rect clip = target.clip();
        if (clip.isEmpty() || layout.glyphs().isEmpty()) {
            return;
        }
        Transform transform = currentTransform();
        Rect area = null;
        if (isTranslation(transform)) {
            // Snapping can move an edge into the clip by half a physical pixel.
            float dx = (scaleAware ? 1.5f : 0.5f) / viewport.scaleX();
            float dy = (scaleAware ? 1.5f : 0.5f) / viewport.scaleY();
            area = new Rect(clip.x() - transform.m02() - x - dx, clip.y() - transform.m12() - y - dy,
                    clip.width() + 2 * dx, clip.height() + 2 * dy);
        }
        List<TextGlyph> glyphs = new ArrayList<>();
        List<Color> colors = new ArrayList<>();
        float height = rasterHeight(layout.font(), transform);
        layout.forEachGlyph(area, (glyph, index) -> {
            glyphs.add(positionGlyph(glyph, x, y, transform, height));
            colors.add(applyOpacity(Objects.requireNonNull(colorAt.apply(index), "color")));
        });
        submitText(target, layout.font(), atlas, glyphs, colors, transform, height);
    }

    private Texture requireAtlas(Font font) {
        Texture atlas = fontAtlases.get(font);
        if (atlas == null) {
            throw new IllegalArgumentException("Font was not created by this render manager.");
        }
        return atlas;
    }

    private float rasterScale(Transform pose) {
        double a = pose.m00() * viewport.scaleX();
        double b = pose.m01() * viewport.scaleX();
        double c = pose.m10() * viewport.scaleY();
        double d = pose.m11() * viewport.scaleY();
        if (b == 0 && c == 0) {
            return (float) Math.max(Math.abs(a), Math.abs(d));
        }
        // The largest singular value stays constant for a rotating plane. Column lengths
        // vary with tilt and would repeatedly reshape SVG view boxes and rebuild font pages.
        return (float) ((Math.hypot(a + d, b - c) + Math.hypot(a - d, b + c)) * 0.5);
    }

    private float scaleY(Transform transform) {
        return (float) Math.hypot(transform.m01() * viewport.scaleX(), transform.m11() * viewport.scaleY());
    }

    private float rasterHeight(Font font, Transform transform) {
        if (!scaleAware) {
            return 0;
        }
        float scale = rasterScale(transform);
        if (Math.abs(scale - 1) < 0.0001f || scale == 0) {
            return 0;
        }
        float height = Math.clamp(Math.round(font.pixelSize() * scale * 4) * 0.25f, 1, 192);
        if (scale > 1 && height >= 36 && msdf && !msdfUnavailable && backend.supportsMsdf()) {
            return -height;
        }
        return height == font.pixelSize() ? 0 : height;
    }

    private TextGlyph positionGlyph(TextGlyph glyph, float x, float y, Transform transform, float height) {
        Rect bounds = glyph.bounds();
        if (height != 0) {
            return new TextGlyph(new Rect(bounds.x() + x, bounds.y() + y, bounds.width(), bounds.height()),
                    glyph.uv());
        }
        Rect snapped = snapToPixel(bounds, transform, x, y);
        return bounds == snapped ? glyph : new TextGlyph(snapped, glyph.uv());
    }

    private void drawText(Font font, String text, float x, float y, Paint paint,
                          List<TextGlyph> relative) {
        Objects.requireNonNull(font, "font");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        Objects.requireNonNull(relative, "relative");
        DrawList target = list();
        Texture atlas = requireAtlas(font);
        if (relative.isEmpty()) {
            return;
        }
        Transform transform = currentTransform();
        Color solid = paint instanceof Paint.Solid value ? value.color() : null;
        float height = rasterHeight(font, transform);
        if (solid != null && height == 0 && isTranslation(transform) && relative.size() <= 512
                && font.usesBaseAtlas(relative)) {
            target.solidText(atlas, snappedRun(relative, x, y, transform), solid, transform);
            return;
        }
        List<TextGlyph> glyphs = new ArrayList<>(relative.size());
        List<Color> colors = new ArrayList<>(relative.size());
        for (TextGlyph glyph : relative) {
            TextGlyph positioned = positionGlyph(glyph, x, y, transform, height);
            glyphs.add(positioned);
            colors.add(solid != null ? solid : paint.colorAt(positioned.bounds().center()));
        }
        submitText(target, font, atlas, glyphs, colors, transform, height);
    }

    private record PositionedRun(float x, float y, float fractionX, float fractionY, List<TextGlyph> glyphs) {
    }

    private List<TextGlyph> snappedRun(List<TextGlyph> relative, float x, float y, Transform pose) {
        float sx = pose.m02() * viewport.scaleX();
        float sy = pose.m12() * viewport.scaleY();
        float fx = sx - (float) Math.floor(sx);
        float fy = sy - (float) Math.floor(sy);
        PositionedRun cached = snappedRuns.get(relative);
        if (cached != null && cached.x == x && cached.y == y && cached.fractionX == fx && cached.fractionY == fy) {
            return cached.glyphs;
        }
        List<TextGlyph> positioned = new ArrayList<>(relative.size());
        for (TextGlyph glyph : relative) {
            positioned.add(positionGlyph(glyph, x, y, pose, 0));
        }
        if (snappedRuns.size() >= 512) {
            snappedRuns.clear();
        }
        List<TextGlyph> result = List.copyOf(positioned);
        snappedRuns.put(relative, new PositionedRun(x, y, fx, fy, result));
        return result;
    }

    private void submitText(DrawList target, Font font, Texture atlas, List<TextGlyph> glyphs,
                            List<Color> colors, Transform transform, float height) {
        Map<ImageData, Texture> pages = dynamicPages.get(font);
        if (height == 0 && font.usesBaseAtlas(glyphs)) {
            target.text(atlas, glyphs, colors, transform);
            return;
        }
        // Only adjacent glyphs may be batched together: combining marks can overlap.
        int start = 0;
        int end = 0;
        while (start < glyphs.size()) {
            ImageData image = font.atlas(glyphs.get(start));
            if (start == end) {
                end++;
                while (end < glyphs.size() && font.atlas(glyphs.get(end)) == image) {
                    end++;
                }
            }
            if (height < 0) {
                try {
                    var field = rasters.field(font, glyphs, start, end);
                    int next = start;
                    do {
                        TextGlyph original = glyphs.get(next);
                        Glyph glyph = Objects.requireNonNull(field.glyphs().get(original.uv()));
                        Rect rect = new Rect(original.bounds().x() + glyph.offsetX(),
                                original.bounds().y() + glyph.offsetY(), glyph.width(), glyph.height());
                        glyphs.set(next++, new TextGlyph(rect, glyph.uv()));
                    }
                    while (next < end && field.glyphs().containsKey(glyphs.get(next).uv()));
                    target.msdfText(field.texture(), glyphs.subList(start, next), colors.subList(start, next),
                            transform);
                    start = next;
                    continue;
                } catch (LinkageError unavailable) {
                    LoggerFactory.getLogger(RenderManager.class).warn("MSDF unavailable; using bitmaps.", unavailable);
                    msdfUnavailable = true;
                    height = -height;
                }
            }
            Texture texture;
            if (height > 0) {
                var variant = rasters.font(font, glyphs.get(start), height);
                texture = variant.texture();
                for (int i = start; i < end; i++) {
                    TextGlyph original = glyphs.get(i);
                    Glyph replacement = variant.glyphs().get(original.uv());
                    Rect rect = new Rect(original.bounds().x() + replacement.offsetX(),
                            original.bounds().y() + replacement.offsetY(), replacement.width(), replacement.height());
                    glyphs.set(i, new TextGlyph(snapToPixel(rect, transform), replacement.uv()));
                }
            } else {
                texture = image == font.atlas() ? atlas : pages.computeIfAbsent(image, backend::createTexture);
            }
            target.text(texture, glyphs.subList(start, end), colors.subList(start, end), transform);
            start = end;
        }
    }

    /**
     * Draws the requested text rules across one run. Axis-aligned rules have integral physical
     * edges and a minimum thickness of one framebuffer pixel.
     *
     * @param font face defining the rule positions
     * @param decoration requested lines
     * @param x start of the run
     * @param baseline logical baseline of this line
     * @param width advance of the decorated run
     * @param color rule tint
     */
    public void textDecoration(Font font, TextDecoration decoration, float x, float baseline,
                               float width, Color color) {
        float thickness = font.pixelSize() * 0.065f;
        if (decoration.hasUnderline()) {
            textRule(x, baseline + font.pixelSize() * 0.08f, width, thickness, color);
        }
        if (decoration.hasStrikethrough()) {
            textRule(x, baseline - font.ascent() * 0.32f, width, thickness, color);
        }
    }

    private void textRule(float x, float y, float width, float thickness, Color color) {
        Transform pose = currentTransform();
        if (pixelAligned(pose)) {
            float sy = scaleY(pose);
            thickness = Math.max(1, Math.round(thickness * sy)) / sy;
            Rect aligned = snapToPixel(new Rect(x, y, width, thickness), pose);
            float right = (Math.round(((x + width) * pose.m00() + pose.m02()) * viewport.scaleX())
                    / viewport.scaleX() - pose.m02()) / pose.m00();
            if (right > aligned.x()) {
                rect(new Rect(aligned.x(), aligned.y(), right - aligned.x(), thickness), color);
            }
        } else {
            rect(new Rect(x, y, width, thickness), color);
        }
    }

    private Rect snapToPixel(Rect bounds, Transform transform) {
        return snapToPixel(bounds, transform, 0, 0);
    }

    private Rect snapToPixel(Rect bounds, Transform transform, float dx, float dy) {
        float x = bounds.x() + dx;
        float y = bounds.y() + dy;
        if (pixelAligned(transform)) {
            x = (Math.round((x * transform.m00() + transform.m02()) * viewport.scaleX())
                    / viewport.scaleX() - transform.m02()) / transform.m00();
            y = (Math.round((y * transform.m11() + transform.m12()) * viewport.scaleY())
                    / viewport.scaleY() - transform.m12()) / transform.m11();
        }
        if (x == bounds.x() && y == bounds.y()) {
            return bounds;
        }
        return new Rect(x, y, bounds.width(), bounds.height());
    }

    /**
     * Measures a text block with the baked advances, kerning and line height of a font.
     * This is the same measurement used by text alignment and does not require an active frame.
     *
     * @param font font created by this render manager
     * @param text text to measure
     * @return the non-negative width and height in logical UI units
     * @throws NullPointerException if an argument is null
     */
    public Size measureText(Font font, String text) {
        Objects.requireNonNull(font, "font");
        Objects.requireNonNull(text, "text");
        return font.measure(text);
    }

    /**
     * Measures a wrapped or truncated text block.
     *
     * @param font font created by this render manager
     * @param text text to measure
     * @param style layout options
     * @return the measured width and height in logical UI units
     * @throws NullPointerException if an argument is null
     */
    public Size measureText(Font font, String text, TextStyle style) {
        Objects.requireNonNull(font, "font");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(style, "style");
        return font.measure(text, style);
    }

    /**
     * Runs a drawing action with every color and paint multiplied by an opacity.
     * Nested calls multiply their opacities, and the previous opacity is restored when the action
     * completes. Masks are geometry-only and are not affected.
     *
     * @param opacity opacity in {@code [0, 1]}
     * @param action drawing action
     * @throws NullPointerException if {@code action} is null
     * @throws IllegalArgumentException if the opacity is outside {@code [0, 1]} or non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void withOpacity(float opacity, Runnable action) {
        Objects.requireNonNull(action, "action");
        if (!Float.isFinite(opacity) || opacity < 0 || opacity > 1) {
            throw new IllegalArgumentException("Opacity must be finite and in [0, 1].");
        }
        list();
        float previous = this.opacity;
        this.opacity = previous * opacity;
        try {
            action.run();
        } finally {
            this.opacity = previous;
        }
    }

    /**
     * Returns the current tessellation quality and sample-count hint.
     *
     * @return the current antialiasing setting
     */
    public Antialiasing antialiasing() {
        return antialiasing;
    }

    /**
     * Sets tessellation quality and the sample-count hint for future frames.
     * The sample count is not applied to an existing render target; use
     * {@link Antialiasing#samples()} when creating the window or render pass.
     *
     * @param antialiasing antialiasing setting
     * @throws NullPointerException if {@code antialiasing} is null
     */
    public void setAntialiasing(Antialiasing antialiasing) {
        this.antialiasing = Objects.requireNonNull(antialiasing, "antialiasing");
    }

    /**
     * Returns the current composed transform.
     *
     * @return the current transform, or identity before the first frame
     */
    public Transform currentTransform() {
        return transforms.peek();
    }

    /**
     * Returns the current intersection of all active clips.
     *
     * @return the active clip rectangle in logical viewport coordinates
     * @throws IllegalStateException if no frame is in progress
     */
    public Rect clip() {
        return list().clip();
    }

    /**
     * Pushes a transform that applies to subsequent shape, mesh, image and texture-mask commands.
     * Transforms compose with the current transform; the new transform is applied first.
     *
     * @param transform transform to push
     * @throws NullPointerException if {@code transform} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushTransform(Transform transform) {
        list();
        Objects.requireNonNull(transform, "transform");
        transforms.push(transforms.peek().multiply(transform));
    }

    /**
     * Restores the transform that was active before the matching {@link #pushTransform(Transform)}.
     *
     * @throws IllegalStateException if no frame is in progress or only the identity transform remains
     */
    public void popTransform() {
        list();
        if (transforms.size() == 1) {
            throw new IllegalStateException("Cannot pop the identity transform.");
        }
        transforms.pop();
    }

    /**
     * Runs an action with an additional transform and always restores the previous transform.
     *
     * @param transform transform to apply
     * @param action drawing action
     * @throws NullPointerException if {@code transform} or {@code action} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void withTransform(Transform transform, Runnable action) {
        Objects.requireNonNull(action, "action");
        pushTransform(transform);
        try {
            action.run();
        } finally {
            popTransform();
        }
    }

    /**
     * Appends a raw triangle mesh using per-vertex colors.
     *
     * @param vertices triangle vertices in submission order
     * @throws NullPointerException if {@code vertices} or a vertex is null
     * @throws IllegalArgumentException if the vertex count is not a non-zero multiple of three
     * @throws IllegalStateException if no frame is in progress
     */
    public void mesh(List<MeshVertex> vertices) {
        Objects.requireNonNull(vertices, "vertices");
        drawMesh(fadeVertices(vertices));
    }

    /**
     * Fills a rectangle.
     * Supporting backends evaluate gradients and transformed shapes on the GPU.
     * Other backends and paints use the tessellated path, except for translated solid rectangles.
     *
     * @param bounds rectangle to fill
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillRect(Rect bounds, Paint paint) {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        DrawList drawList = list();
        Transform transform = currentTransform();
        if (paint instanceof Paint.Solid solid && isTranslation(transform)) {
            drawList.rect(translatedBounds(bounds, transform), solid.color());
        } else if (backend.supportsAnalyticShapes() && ShapeCommand.supportsPaint(paint)) {
            drawList.shape(bounds, 0, false, paint, transform);
        } else if (backend.supportsRectContours()) {
            drawList.contour(bounds, 0, 0, paint, transform);
        } else {
            drawMesh(tessellator.fillRect(bounds, meshPaint(paint)), paint);
        }
    }

    /**
     * Fills a rounded rectangle.
     * Supporting backends evaluate gradients and transformed shapes on the GPU.
     * Other backends and paints use the tessellated path, except for translated solid rectangles.
     *
     * @param bounds rectangle to fill
     * @param radius corner radius in logical UI units
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the radius is negative or non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillRoundedRect(Rect bounds, float radius, Paint paint) {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateRadius(radius);
        DrawList drawList = list();
        Transform transform = currentTransform();
        if (paint instanceof Paint.Solid solid && isTranslation(transform)) {
            drawList.roundedRect(translatedBounds(bounds, transform), radius, solid.color());
        } else if (backend.supportsAnalyticShapes() && ShapeCommand.supportsPaint(paint)) {
            drawList.shape(bounds, radius, false, paint, transform);
        } else if (backend.supportsRectContours()) {
            drawList.contour(bounds, radius, 0, paint, transform);
        } else {
            drawMesh(tessellator.fillRoundedRect(bounds, radius, meshPaint(paint)), paint);
        }
    }

    /**
     * Fills a circle.
     *
     * @param center circle center
     * @param radius circle radius
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the radius is not positive or is non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillCircle(Point center, float radius, Paint paint) {
        fillEllipse(center, radius, radius, paint);
    }

    /**
     * Fills an ellipse.
     *
     * @param center ellipse center
     * @param radiusX horizontal radius
     * @param radiusY vertical radius
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if a radius is not positive or is non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillEllipse(Point center, float radiusX, float radiusY, Paint paint) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateEllipse(center, radiusX, radiusY);
        DrawList target = list();
        if (backend.supportsAnalyticShapes() && ShapeCommand.supportsPaint(paint)) {
            target.shape(new Rect(center.x() - radiusX, center.y() - radiusY, radiusX * 2, radiusY * 2),
                    0, true, paint, currentTransform());
        } else {
            drawMesh(tessellator.fillEllipse(center, radiusX, radiusY, meshPaint(paint)), paint);
        }
    }

    /**
     * Fills a circular or elliptical sector.
     * Angles are in radians; zero points along positive X and positive angles move toward positive Y.
     *
     * @param center arc center
     * @param radiusX horizontal radius
     * @param radiusY vertical radius
     * @param startAngle start angle in radians
     * @param sweepAngle signed sweep in radians, at most one full turn
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if a radius or angle is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillArc(Point center, float radiusX, float radiusY,
                        float startAngle, float sweepAngle, Paint paint) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateArc(center, radiusX, radiusY, startAngle, sweepAngle);
        drawCurve(Primitive.ARC, center, radiusX, radiusY, startAngle, sweepAngle, 0, paint);
    }

    /**
     * Fills a ring sector between two concentric arcs.
     * The band is tessellated directly instead of ear-clipping a polygon, so sub-pixel sectors
     * remain stable at large viewport coordinates. The area inside the inner radius is not painted.
     * Angles are in radians; zero points along positive X and positive angles move toward positive Y.
     *
     * @param center shared arc center
     * @param innerRadius inner arc radius, or zero to fill up to the center
     * @param outerRadius outer arc radius
     * @param startAngle start angle in radians
     * @param sweepAngle signed sweep in radians, at most one full turn
     * @param paint fill paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if a radius or angle is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillRingSector(Point center, float innerRadius, float outerRadius,
                               float startAngle, float sweepAngle, Paint paint) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateRingSector(center, innerRadius, outerRadius,
                startAngle, sweepAngle);
        drawCurve(Primitive.SECTOR, center, innerRadius, outerRadius, startAngle, sweepAngle, 0, paint);
    }

    /**
     * Fills a polygon using ear-clipping triangulation.
     * Empty polygons and polygons with no measurable area are skipped instead of throwing.
     *
     * @param points polygon vertices in order
     * @param paint fill paint
     * @throws NullPointerException if an argument or point is null
     * @throws IllegalArgumentException if a coordinate is not finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void fillPolygon(List<Point> points, Paint paint) {
        Objects.requireNonNull(points, "points");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        drawMesh(tessellator.fillPolygon(points, meshPaint(paint)), paint);
    }

    /**
     * Strokes a rectangle with round joins.
     *
     * @param bounds rectangle outline
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the width is not positive or is non-finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeRect(Rect bounds, float width, Paint paint) {
        strokeRoundedRect(bounds, 0, width, paint);
    }

    /**
     * Strokes a rounded rectangle with round joins.
     *
     * @param bounds rectangle outline
     * @param radius corner radius
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the radius or width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeRoundedRect(Rect bounds, float radius, float width, Paint paint) {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateRadius(radius);
        ShapeTessellator.validateWidth(width);
        DrawList target = list();
        if (bounds.isEmpty()) {
            return;
        }
        if (backend.supportsRectContours()) {
            target.contour(bounds, radius, width, paint, currentTransform());
        } else if (radius == 0) {
            drawMesh(tessellator.strokeRect(bounds, width, meshPaint(paint)), paint);
        } else {
            drawMesh(tessellator.strokeRoundedRect(bounds, radius, width, meshPaint(paint)), paint);
        }
    }

    /**
     * Strokes a line segment with round caps.
     *
     * @param start segment start
     * @param end segment end
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeLine(Point start, Point end, float width, Paint paint) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateWidth(width);
        drawMesh(tessellator.strokeLine(start, end, width, meshPaint(paint)), paint);
    }

    /**
     * Strokes a circle.
     *
     * @param center circle center
     * @param radius circle radius
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the radius or width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeCircle(Point center, float radius, float width, Paint paint) {
        strokeEllipse(center, radius, radius, width, paint);
    }

    /**
     * Strokes an ellipse.
     *
     * @param center ellipse center
     * @param radiusX horizontal radius
     * @param radiusY vertical radius
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if a radius or width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeEllipse(Point center, float radiusX, float radiusY, float width, Paint paint) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateEllipse(center, radiusX, radiusY);
        ShapeTessellator.validateWidth(width);
        drawCurve(Primitive.ELLIPSE_OUTLINE, center, radiusX, radiusY, 0, 0, width, paint);
    }

    /**
     * Strokes an open circular or elliptical arc with round caps.
     * Angles are in radians; zero points along positive X and positive angles move toward positive Y.
     *
     * @param center arc center
     * @param radiusX horizontal radius
     * @param radiusY vertical radius
     * @param startAngle start angle in radians
     * @param sweepAngle signed sweep in radians, at most one full turn
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if a radius, angle or width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokeArc(Point center, float radiusX, float radiusY,
                          float startAngle, float sweepAngle, float width, Paint paint) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateArc(center, radiusX, radiusY, startAngle, sweepAngle);
        ShapeTessellator.validateWidth(width);
        drawCurve(Primitive.ARC_OUTLINE, center, radiusX, radiusY, startAngle, sweepAngle, width, paint);
    }

    private enum Primitive {
        /** Filled elliptical arc. */
        ARC,
        /** Band between two arcs. */
        SECTOR,
        /** Closed ellipse stroke. */
        ELLIPSE_OUTLINE,
        /** Open arc stroke. */
        ARC_OUTLINE
    }

    private record Curve(Primitive type, Point center, float a, float b, float start, float sweep,
                         float width, Paint paint, float quality) {
    }

    private void drawCurve(Primitive type, Point center, float a, float b, float start, float sweep,
                           float width, Paint paint) {
        list();
        ShapeTessellator builder = curveTessellator();
        Paint fill = meshPaint(paint);
        // A circular arc with a solid fill can rotate without changing the tessellation or paint.
        boolean rotate = type == Primitive.ARC_OUTLINE && a == b && start != 0
                && paint instanceof Paint.Solid && backend.supportsGradientMeshes();
        Transform pose = currentTransform();
        if (rotate) {
            pose = pose.multiply(Transform.rotation(start).around(center));
            start = 0;
        }
        Curve key = new Curve(type, center, a, b, start, sweep, width, fill, builder.quality());
        List<MeshVertex> vertices = curves.get(key);
        if (vertices == null) {
            vertices = switch (type) {
                case ARC -> builder.fillArc(center, a, b, start, sweep, fill);
                case SECTOR -> builder.fillRingSector(center, a, b, start, sweep, fill);
                case ELLIPSE_OUTLINE -> builder.strokeEllipse(center, a, b, width, fill);
                case ARC_OUTLINE -> builder.strokeArc(center, a, b, start, sweep, width, fill);
            };
            // Animated shapes and unusually dense gradients must not grow the cache indefinitely.
            if (vertices.size() <= 1024) {
                curves.put(key, vertices);
                if (curves.size() > 64) {
                    curves.pollFirstEntry();
                }
            }
        }
        if (rotate) {
            list().gradientMesh(vertices, null, pose);
        } else {
            drawMesh(vertices, paint);
        }
    }

    private record Polyline(List<Point> points, float width, Paint paint, float quality, List<MeshVertex> mesh) {
    }

    /**
     * Strokes an open polyline with round caps and round joins.
     *
     * @param points path vertices in order
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument or point is null
     * @throws IllegalArgumentException if the path has fewer than two distinct points or the width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokePolyline(List<Point> points, float width, Paint paint) {
        Objects.requireNonNull(points, "points");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateWidth(width);
        Paint fill = meshPaint(paint);
        if (points.size() > 128) {
            drawMesh(tessellator.strokePolyline(points, width, fill), paint);
            return;
        }
        Polyline line = lastPolyline;
        if (line == null || width != line.width || line.quality != tessellator.quality()
                || !fill.equals(line.paint) || !line.points.equals(points)) {
            line = new Polyline(List.copyOf(points), width, fill, tessellator.quality(),
                    tessellator.strokePolyline(points, width, fill));
            lastPolyline = line;
        }
        drawMesh(line.mesh, paint);
    }

    /**
     * Strokes a closed polygon with round joins.
     *
     * @param points polygon vertices in order
     * @param width stroke width
     * @param paint stroke paint
     * @throws NullPointerException if an argument or point is null
     * @throws IllegalArgumentException if the polygon has fewer than three distinct points or the width is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void strokePolygon(List<Point> points, float width, Paint paint) {
        Objects.requireNonNull(points, "points");
        Objects.requireNonNull(paint, "paint");
        paint = applyOpacity(paint);
        ShapeTessellator.validateWidth(width);
        drawMesh(tessellator.strokePolygon(points, width, meshPaint(paint)), paint);
    }

    /**
     * Pushes a rectangular stencil mask.
     * Content submitted until the matching {@link #popMask()} is clipped to the mask.
     *
     * @param bounds mask rectangle
     * @throws NullPointerException if {@code bounds} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskRect(Rect bounds) {
        Objects.requireNonNull(bounds, "bounds");
        DrawList target = list();
        target.pushMask(rectangularMask.vertices(bounds, 0, 0, tessellator,
                () -> tessellator.fillRect(bounds, MASK_PAINT)));
    }

    /**
     * Pushes a rounded rectangular stencil mask.
     *
     * @param bounds mask rectangle
     * @param radius corner radius
     * @throws NullPointerException if {@code bounds} is null
     * @throws IllegalArgumentException if the radius is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskRoundedRect(Rect bounds, float radius) {
        Objects.requireNonNull(bounds, "bounds");
        ShapeTessellator.validateRadius(radius);
        DrawList target = list();
        ShapeTessellator curves = curveTessellator();
        target.pushMask(roundedMask.vertices(bounds, radius, radius, curves,
                () -> curves.fillRoundedRect(bounds, radius, MASK_PAINT)));
    }

    /**
     * Pushes a circular or elliptical stencil mask.
     *
     * @param center mask center
     * @param radiusX horizontal radius
     * @param radiusY vertical radius
     * @throws NullPointerException if {@code center} is null
     * @throws IllegalArgumentException if a radius is invalid
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskEllipse(Point center, float radiusX, float radiusY) {
        Objects.requireNonNull(center, "center");
        ShapeTessellator.validateEllipse(center, radiusX, radiusY);
        DrawList target = list();
        ShapeTessellator curves = curveTessellator();
        target.pushMask(ellipticalMask.vertices(center, radiusX, radiusY, curves,
                () -> curves.fillEllipse(center, radiusX, radiusY, MASK_PAINT)));
    }

    // Keep only the most recent mesh of each primitive, independent of stencil depth and clip.
    private final class MaskMesh<T> {
        private T geometry;
        private float radiusX;
        private float radiusY;
        private float quality;
        private List<MeshVertex> local;
        private Transform transform;
        private List<MeshVertex> positioned;

        List<MeshVertex> vertices(T shape, float x, float y, ShapeTessellator curves,
                                  Supplier<List<MeshVertex>> build) {
            if (!shape.equals(geometry) || x != radiusX || y != radiusY || quality != curves.quality()) {
                local = List.copyOf(build.get());
                geometry = shape;
                radiusX = x;
                radiusY = y;
                quality = curves.quality();
                transform = null;
            }
            if (!currentTransform().equals(transform)) {
                positioned = currentTransform().isIdentity() ? local : new TransformedMask(local, currentTransform());
                transform = currentTransform();
            }
            return positioned;
        }
    }

    private ShapeTessellator curveTessellator() {
        Transform transform = currentTransform();
        double sx = viewport.scaleX();
        double sy = viewport.scaleY();
        double x = Math.hypot(transform.m00() * sx, transform.m10() * sy);
        double y = Math.hypot(transform.m01() * sx, transform.m11() * sy);
        return tessellator.magnified(Math.max(x, y));
    }

    /**
     * Pushes a polygon stencil mask.
     * An empty or zero-area polygon pushes an empty mask, so the matching {@link #popMask()} must
     * still be called.
     *
     * @param points polygon vertices in order
     * @throws NullPointerException if {@code points} or a point is null
     * @throws IllegalArgumentException if a coordinate is not finite
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskPolygon(List<Point> points) {
        Objects.requireNonNull(points, "points");
        DrawList target = list();
        List<MeshVertex> local = tessellator.fillPolygon(points, MASK_PAINT);
        target.pushMask(currentTransform().isIdentity() ? local : new TransformedMask(local, currentTransform()));
    }

    /**
     * Pushes a stencil mask driven by a texture's alpha channel.
     *
     * @param texture mask texture
     * @param bounds destination rectangle in logical UI units
     * @throws NullPointerException if an argument is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskTexture(Texture texture, Rect bounds) {
        pushMaskTexture(texture, bounds, FULL_UV);
    }

    /**
     * Pushes a texture mask with an explicit sampled region.
     * Pixels with zero alpha are outside the mask. The mask rectangle follows the current transform.
     *
     * @param texture mask texture
     * @param bounds destination rectangle in logical UI units
     * @param uv sampled texture region
     * @throws NullPointerException if an argument is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushMaskTexture(Texture texture, Rect bounds, Rect uv) {
        Objects.requireNonNull(texture, "texture");
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(uv, "uv");
        list().pushMask(texture, bounds, uv, currentTransform());
    }

    /**
     * Ends the most recently pushed stencil mask scope.
     *
     * @throws IllegalStateException if no frame is in progress or no mask is active
     */
    public void popMask() {
        list().popMask();
    }

    /**
     * Intersects the current clip with the supplied rectangle.
     *
     * @param clip additional clip rectangle
     * @throws NullPointerException if {@code clip} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void pushClip(Rect clip) {
        list().pushClip(clip);
    }

    /**
     * Restores the clip that was active before the matching {@link #pushClip(Rect)}.
     *
     * @throws IllegalStateException if no frame is in progress or only the viewport clip remains
     */
    public void popClip() {
        list().popClip();
    }

    /**
     * Runs an action with an additional clip and always restores the previous clip.
     *
     * @param clip additional clip rectangle
     * @param action drawing action
     * @throws NullPointerException if {@code clip} or {@code action} is null
     * @throws IllegalStateException if no frame is in progress
     */
    public void withClip(Rect clip, Runnable action) {
        Objects.requireNonNull(action, "action");
        list().pushClip(clip);
        try {
            action.run();
        } finally {
            drawList.popClip();
        }
    }

    /**
     * Creates a backend texture from CPU image data.
     *
     * @param image RGBA8 image data with a top-left origin
     * @return the created texture
     * @throws NullPointerException if {@code image} is null
     */
    public Texture createTexture(ImageData image) {
        return createTexture(image, TextureOptions.DEFAULT);
    }

    /**
     * Creates a backend texture from CPU image data with explicit sampling options.
     *
     * @param image RGBA8 image data with a top-left origin
     * @param options filtering, wrapping and mipmap settings applied to the texture
     * @return the created texture
     * @throws NullPointerException if an argument is null
     * @throws UnsupportedOperationException if the backend does not support custom sampling options
     */
    public Texture createTexture(ImageData image, TextureOptions options) {
        Texture texture = backend.createTexture(Objects.requireNonNull(image, "image"),
                Objects.requireNonNull(options, "options"));
        rasters.register(texture, image);
        return texture;
    }

    /**
     * Releases a texture created by the registered backend.
     *
     * @param texture texture to release
     * @throws NullPointerException if {@code texture} is null
     */
    public void destroyTexture(Texture texture) {
        resourceRevision++;
        rasters.remove(texture);
        backend.destroyTexture(Objects.requireNonNull(texture, "texture"));
    }

    private static boolean pixelAligned(Transform transform) {
        return transform.m01() == 0 && transform.m10() == 0 && transform.m00() > 0
                && transform.m00() == transform.m11();
    }

    private static boolean isTranslation(Transform transform) {
        return transform.m00() == 1 && transform.m01() == 0
                && transform.m10() == 0 && transform.m11() == 1;
    }

    private static Rect translatedBounds(Rect bounds, Transform transform) {
        if (transform.m02() == 0 && transform.m12() == 0) {
            return bounds;
        }
        return new Rect(bounds.x() + transform.m02(), bounds.y() + transform.m12(),
                bounds.width(), bounds.height());
    }

    private void drawMesh(List<MeshVertex> vertices) {
        list().meshOwned(transformVertices(vertices));
    }

    private Paint meshPaint(Paint paint) {
        return !(paint instanceof Paint.Solid) && backend.supportsGradientMeshes() ? MASK_PAINT : paint;
    }

    private void drawMesh(List<MeshVertex> vertices, Paint paint) {
        if (backend.supportsGradientMeshes()) {
            list().gradientMesh(vertices, paint instanceof Paint.Solid ? null : paint, currentTransform());
        } else {
            drawMesh(vertices);
        }
    }

    private Color applyOpacity(Color color) {
        return opacity >= 1 ? color : color.withAlpha(color.a() * opacity);
    }

    private Paint applyOpacity(Paint paint) {
        if (opacity >= 1) {
            return paint;
        }
        if (paint instanceof Paint.Solid solid) {
            return Paint.solid(applyOpacity(solid.color()));
        }
        if (paint != gradientSource || gradientOpacity != opacity) {
            if (paint instanceof Paint.LinearGradient linear) {
                fadedGradient = Paint.linear(linear.start(), linear.end(), fadeStops(linear.stops()));
            } else {
                var radial = (Paint.RadialGradient) paint;
                fadedGradient = Paint.radial(radial.center(), radial.radius(), fadeStops(radial.stops()));
            }
            gradientSource = paint;
            gradientOpacity = opacity;
        }
        return fadedGradient;
    }

    private List<GradientStop> fadeStops(List<GradientStop> stops) {
        List<GradientStop> faded = new ArrayList<>(stops.size());
        for (GradientStop stop : stops) {
            faded.add(new GradientStop(stop.offset(), applyOpacity(stop.color())));
        }
        return faded;
    }

    private List<MeshVertex> fadeVertices(List<MeshVertex> vertices) {
        if (opacity >= 1) {
            return vertices;
        }
        List<MeshVertex> faded = new ArrayList<>(vertices.size());
        for (MeshVertex vertex : vertices) {
            faded.add(new MeshVertex(vertex.x(), vertex.y(), applyOpacity(vertex.color())));
        }
        return faded;
    }

    private List<MeshVertex> transformVertices(List<MeshVertex> vertices) {
        Transform transform = currentTransform();
        if (transform.isIdentity()) {
            return vertices;
        }
        List<MeshVertex> transformed = new ArrayList<>(vertices.size());
        for (MeshVertex vertex : vertices) {
            Point point = transform.apply(vertex.x(), vertex.y());
            transformed.add(new MeshVertex(point.x(), point.y(), vertex.color()));
        }
        return transformed;
    }

    private DrawList list() {
        if (!drawing) {
            throw new IllegalStateException("begin must be called before drawing.");
        }
        return drawList;
    }
}
