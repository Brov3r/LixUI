package com.lixui.text;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.render.ImageData;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.text.Bidi;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A TrueType font rasterized into RGBA pages with coverage in the alpha channel.
 * Fixed fonts use one page. Dynamic fonts add immutable pages on demand.
 * Layout uses a top-left origin and supports kerning, explicit newlines and tab stops.
 */
public final class Font {
    private static final int ATLAS_PADDING = 1;
    private static final int MAX_ATLAS_SIZE = 8192;
    private static final int MAX_KERNING_CODEPOINTS = 512;
    private static final int MAX_LAYOUT_CACHE_ENTRIES = 256;
    private static final int MAX_LAYOUT_CHARACTERS = 262_144;
    private static final float ITALIC_SLANT = 0.21f;
    private static final int[] DEFAULT_CODEPOINTS = buildDefaultCodepoints();

    private final ImageData atlas;
    private FontData source;
    private DynamicAtlas dynamic;
    private boolean indexed;
    private final float pixelSize;
    private final float ascent;
    private final float descent;
    private final float lineHeight;
    private final float letterSpacing;
    private final FontStyle style;
    private final Map<Integer, Glyph> glyphs;
    private final Map<Long, Float> kerning;
    // Dense Latin and Cyrillic ranges avoid hash probes for the default character set.
    private final Glyph[] commonGlyphs = new Glyph[0x500];
    private final float[][] asciiKerning = new float[128][];
    private final LinkedHashMap<TextLayoutKey, TextLayout> textLayoutCache =
            new LinkedHashMap<>(16, 0.75f, true);
    private long cachedCharacters;

    Font(ImageData atlas, float pixelSize, float ascent, float descent, float lineHeight,
            float letterSpacing, FontStyle style, Map<Integer, Glyph> glyphs,
            Map<Long, Float> kerning) {
        this.atlas = Objects.requireNonNull(atlas, "atlas");
        this.style = Objects.requireNonNull(style, "style");
        Objects.requireNonNull(glyphs, "glyphs");
        Objects.requireNonNull(kerning, "kerning");
        if (!Float.isFinite(pixelSize) || pixelSize <= 0) {
            throw new IllegalArgumentException("Font pixel size must be finite and positive.");
        }
        if (!Float.isFinite(ascent) || !Float.isFinite(descent) || !Float.isFinite(lineHeight)) {
            throw new IllegalArgumentException("Font metrics must be finite.");
        }
        if (lineHeight <= 0) {
            throw new IllegalArgumentException("Font line height must be positive.");
        }
        if (!Float.isFinite(letterSpacing)) {
            throw new IllegalArgumentException("Letter spacing must be finite.");
        }
        this.pixelSize = pixelSize;
        this.ascent = ascent;
        this.descent = descent;
        this.lineHeight = lineHeight;
        this.letterSpacing = letterSpacing;
        this.glyphs = Map.copyOf(glyphs);
        this.kerning = Map.copyOf(kerning);
        this.glyphs.forEach((codepoint, glyph) -> {
            if (codepoint >= 0 && codepoint < commonGlyphs.length) {
                commonGlyphs[codepoint] = glyph;
            }
        });
        this.kerning.forEach((pair, amount) -> {
            int first = (int) (pair >>> 32);
            int second = pair.intValue();
            if ((first | second) >= 0 && (first | second) < asciiKerning.length) {
                if (asciiKerning[first] == null) {
                    asciiKerning[first] = new float[asciiKerning.length];
                }
                asciiKerning[first][second] = amount;
            }
        });
    }

    /**
     * Rasterizes the default set and loads further Unicode pages on demand up to 8 MiB.
     * Supply an explicit code point array to keep a fixed atlas.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @return the rasterized font
     * @throws NullPointerException if {@code data} is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     */
    public static Font load(FontData data, float pixelSize) {
        return load(data, pixelSize, FontStyle.REGULAR, 0);
    }

    /**
     * Creates a dynamic font with the default page and the specified letter spacing.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the rasterized font
     * @throws NullPointerException if {@code data} is null
     * @throws IllegalArgumentException if the size or spacing is invalid, or the data has no
     *                                  TrueType outlines
     */
    public static Font load(FontData data, float pixelSize, float letterSpacing) {
        return load(data, pixelSize, FontStyle.REGULAR, letterSpacing);
    }

    /**
     * Creates a dynamic font with the default page and a synthetic style.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param style synthetic bold or italic style
     * @return the rasterized font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid or the data has no TrueType outlines
     */
    public static Font load(FontData data, float pixelSize, FontStyle style) {
        return load(data, pixelSize, style, 0);
    }

    /**
     * Creates a dynamic font with a synthetic style, letter spacing and an 8 MiB extra page budget.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param style synthetic bold or italic style
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the rasterized font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or spacing is invalid, or the data has no
     *                                  TrueType outlines
     */
    public static Font load(FontData data, float pixelSize, FontStyle style, float letterSpacing) {
        Font font = bake(data, pixelSize, DEFAULT_CODEPOINTS, style, letterSpacing, true);
        font.dynamic = new DynamicAtlas(font, data, List.of(), 8L << 20);
        return font;
    }

    /**
     * Rasterizes a font at the supplied pixel size for an explicit set of Unicode code points.
     * Code points without a TrueType glyph are skipped. Kerning pairs are baked only when at most
     * 512 code points are requested, which keeps font creation time bounded for large character sets.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @return the rasterized font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid, a code point is out of range, the
     *                                  data has no TrueType outlines, or the atlas is too large
     */
    public static Font load(FontData data, float pixelSize, int[] codepoints) {
        return load(data, pixelSize, codepoints, FontStyle.REGULAR, 0);
    }

    /**
     * Rasterizes a font for an explicit set of Unicode code points and a synthetic style.
     * Code points without a TrueType glyph are skipped. Kerning pairs are baked only when at most
     * 512 code points are requested, which keeps font creation time bounded for large character sets.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @param style synthetic bold or italic style
     * @return the rasterized font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size is invalid, a code point is out of range, the
     *                                  data has no TrueType outlines, or the atlas is too large
     */
    public static Font load(FontData data, float pixelSize, int[] codepoints, FontStyle style) {
        return load(data, pixelSize, codepoints, style, 0);
    }

    /**
     * Rasterizes a font for an explicit set of Unicode code points, a synthetic style and letter spacing.
     * Code points without a TrueType glyph are skipped. Kerning pairs are baked only when at most
     * 512 code points are requested, which keeps font creation time bounded for large character sets.
     *
     * @param data font data
     * @param pixelSize requested line size in logical UI units
     * @param codepoints Unicode code points to bake
     * @param style synthetic bold or italic style
     * @param letterSpacing extra space between glyphs in logical UI units
     * @return the rasterized font
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if the size or spacing is invalid, a code point is out of
     *                                  range, the data has no TrueType outlines, or the atlas is too large
     */
    public static Font load(FontData data, float pixelSize, int[] codepoints,
                            FontStyle style, float letterSpacing) {
        return bake(data, pixelSize, codepoints, style, letterSpacing, true);
    }

    static Font bake(FontData data, float pixelSize, int[] codepoints,
                     FontStyle style, float letterSpacing, boolean bakeKerning) {
        return bake(data, pixelSize, codepoints, style, letterSpacing, bakeKerning, false);
    }

    static Font bake(FontData data, float pixelSize, int[] codepoints,
                     FontStyle style, float letterSpacing, boolean bakeKerning, boolean indexed) {
        return bake(data, pixelSize, codepoints, style, letterSpacing, bakeKerning, indexed, false);
    }

    private static Font bake(FontData data, float pixelSize, int[] codepoints, FontStyle style,
                             float letterSpacing, boolean bakeKerning, boolean indexed, boolean msdf) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(codepoints, "codepoints");
        Objects.requireNonNull(style, "style");
        if (!Float.isFinite(letterSpacing)) {
            throw new IllegalArgumentException("Letter spacing must be finite.");
        }
        if (!Float.isFinite(pixelSize) || pixelSize <= 0) {
            throw new IllegalArgumentException("Font pixel size must be finite and positive.");
        }
        Set<Integer> requested = new LinkedHashSet<>();
        for (int codepoint : codepoints) {
            if (codepoint < 0 || codepoint > Character.MAX_CODE_POINT) {
                throw new IllegalArgumentException("Code point is out of range: " + codepoint);
            }
            requested.add(codepoint);
        }

        ByteBuffer bytes = data.buffer();
        STBTTFontinfo info = STBTTFontinfo.create();
        initialize(info, bytes);
        float scale = STBTruetype.stbtt_ScaleForPixelHeight(info, pixelSize);

        float ascent;
        float descent;
        float lineHeight;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer ascentBuffer = stack.mallocInt(1);
            IntBuffer descentBuffer = stack.mallocInt(1);
            IntBuffer lineGapBuffer = stack.mallocInt(1);
            STBTruetype.stbtt_GetFontVMetrics(info, ascentBuffer, descentBuffer, lineGapBuffer);
            ascent = ascentBuffer.get(0) * scale;
            descent = descentBuffer.get(0) * scale;
            lineHeight = ascent - descent + Math.max(0, lineGapBuffer.get(0) * scale);
        }
        if (lineHeight <= 0) {
            lineHeight = pixelSize;
        }

        List<GlyphDraft> drafts = new ArrayList<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer advanceBuffer = stack.mallocInt(1);
            IntBuffer bearingBuffer = stack.mallocInt(1);
            IntBuffer x0 = stack.mallocInt(1);
            IntBuffer y0 = stack.mallocInt(1);
            IntBuffer x1 = stack.mallocInt(1);
            IntBuffer y1 = stack.mallocInt(1);
            for (int codepoint : requested) {
                int id = indexed ? codepoint : STBTruetype.stbtt_FindGlyphIndex(info, codepoint);
                if (id == 0) {
                    continue;
                }
                STBTruetype.stbtt_GetGlyphHMetrics(info, id, advanceBuffer, bearingBuffer);
                STBTruetype.stbtt_GetGlyphBitmapBoxSubpixel(
                        info, id, scale, scale, 0, 0, x0, y0, x1, y1);
                drafts.add(new GlyphDraft(codepoint, id, x0.get(0), y0.get(0), x1.get(0), y1.get(0),
                        advanceBuffer.get(0) * scale));
            }
        }

        drafts.sort((first, second) -> {
            int byHeight = Integer.compare(second.height(), first.height());
            return byHeight != 0 ? byHeight : Integer.compare(second.width(), first.width());
        });
        boolean bold = style.bold();
        boolean italic = style.italic();
        int boldOffset = bold ? Math.max(1, Math.round(pixelSize / 24f)) : 0;
        List<StyledDraft> styled = new ArrayList<>(drafts.size());
        for (GlyphDraft draft : drafts) {
            int rawWidth = draft.width();
            int rawHeight = draft.height();
            if (rawWidth <= 0 || rawHeight <= 0) {
                styled.add(new StyledDraft(draft, draft.x0(), draft.y0(), 0, 0, 0, 0, 0));
                continue;
            }
            int minShift = 0;
            int maxShift = 0;
            if (italic) {
                float minExact = 0;
                float maxExact = 0;
                for (int row = 0; row < rawHeight; row++) {
                    float shift = -ITALIC_SLANT * (draft.y0() + row);
                    minExact = Math.min(minExact, shift);
                    maxExact = Math.max(maxExact, shift);
                }
                minShift = (int) Math.floor(minExact);
                maxShift = (int) Math.ceil(maxExact);
            }
            int pad = msdf ? MsdfGlyph.PADDING : 0;
            styled.add(new StyledDraft(draft,
                    draft.x0() + minShift - pad,
                    draft.y0() - pad,
                    rawWidth + (maxShift - minShift) + boldOffset + 2 * pad,
                    rawHeight + 2 * pad,
                    rawWidth, rawHeight, minShift));
        }
        styled.sort((first, second) -> {
            int byHeight = Integer.compare(second.height(), first.height());
            return byHeight != 0 ? byHeight : Integer.compare(second.width(), first.width());
        });

        Packing packing = pack(styled);
        if (msdf) {
            Arrays.fill(packing.pixels(), (byte) 0);
        }
        Map<Integer, Glyph> glyphs = new HashMap<>();
        List<Glyph> baked = new ArrayList<>(styled.size());
        for (PlacedGlyph placed : packing.placed()) {
            StyledDraft draft = placed.draft();
            int width = draft.width();
            int height = draft.height();
            Rect uv = Rect.EMPTY;
            if (width > 0 && height > 0) {
                if (msdf) {
                    MsdfGlyph.render(info, draft.raw().id(), scale, italic ? ITALIC_SLANT : 0, boldOffset * 0.45f,
                            draft.offsetX(), draft.offsetY(), width, height, packing.pixels(),
                            4 * (placed.y() * packing.width() + placed.x()), 4 * packing.width());
                } else {
                    rasterize(info, draft, scale, bold, italic, boldOffset,
                            packing.width(), placed.x(), placed.y(), packing.pixels());
                }
                uv = new Rect(placed.x() / (float) packing.width(),
                        placed.y() / (float) packing.height(),
                        width / (float) packing.width(),
                        height / (float) packing.height());
            }
            Glyph glyph = new Glyph(draft.codepoint(), uv, draft.offsetX(), draft.offsetY(),
                    width, height, draft.advance());
            glyphs.put(draft.codepoint(), glyph);
            baked.add(glyph);
        }

        Map<Long, Float> kerning = new HashMap<>();
        if (bakeKerning && baked.size() <= MAX_KERNING_CODEPOINTS) {
            for (Glyph first : baked) {
                for (Glyph second : baked) {
                    int pair = STBTruetype.stbtt_GetCodepointKernAdvance(
                            info, first.codepoint(), second.codepoint());
                    if (pair != 0) {
                        kerning.put(pairKey(first.codepoint(), second.codepoint()), pair * scale);
                    }
                }
            }
        }

        Font font = new Font(new ImageData(packing.width(), packing.height(), packing.pixels()),
                pixelSize, ascent, descent, lineHeight, letterSpacing, style, glyphs, kerning);
        font.source = data;
        font.indexed = indexed;
        Reference.reachabilityFence(bytes);
        return font;
    }

    static void initialize(STBTTFontinfo info, ByteBuffer bytes) {
        int offset = STBTruetype.stbtt_GetFontOffsetForIndex(bytes, 0);
        if (offset < 0 || !STBTruetype.stbtt_InitFont(info, bytes, offset)) {
            throw new IllegalArgumentException("Font data has no TrueType outlines.");
        }
    }

    /**
     * Loads a regular font with the default page and adds pages on first access. Missing code
     * points use the first supporting fallback, aligned to the primary baseline. Pages remain
     * valid for the lifetime of the font.
     *
     * @param primary preferred face and source of line metrics
     * @param pixelSize positive rasterization height
     * @param fallbacks additional faces in lookup order
     * @return font with lazy Unicode coverage
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if the size or a font face is invalid
     */
    public static Font loadDynamic(FontData primary, float pixelSize, List<FontData> fallbacks) {
        return loadDynamic(primary, pixelSize, fallbacks, Long.MAX_VALUE);
    }

    /**
     * Loads a dynamic font with a fixed budget for additional RGBA pages. Pages that do not fit
     * are skipped so previously issued layouts stay valid. Preload important text first.
     *
     * @param primary preferred face
     * @param pixelSize positive logical height
     * @param fallbacks additional faces in lookup order
     * @param pageBudget maximum extra page bytes, excluding the initial page and source data
     * @return font with bounded additional Unicode coverage
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if the budget is negative or a font argument is invalid
     */
    public static Font loadDynamic(FontData primary, float pixelSize, List<FontData> fallbacks, long pageBudget) {
        if (pageBudget < 0) {
            throw new IllegalArgumentException("Negative atlas budget.");
        }
        Font font = bake(primary, pixelSize, DEFAULT_CODEPOINTS, FontStyle.REGULAR, 0, true);
        font.dynamic = new DynamicAtlas(font, primary, List.copyOf(fallbacks), pageBudget);
        return font;
    }

    /**
     * Loads a dynamic font that uses HarfBuzz for every script, including Latin ligatures.
     * Glyph substitutions share the additional page budget with ordinary Unicode glyphs.
     *
     * @param primary preferred face and source of line metrics
     * @param pixelSize positive logical height
     * @param fallbacks ordered alternative faces
     * @param pageBudget maximum additional atlas bytes
     * @return dynamic font using full OpenType shaping
     * @throws NullPointerException if a face or the fallback list is null
     * @throws IllegalArgumentException if the size, face or budget is invalid
     * @throws IllegalStateException if HarfBuzz is unavailable
     */
    public static Font loadShaped(FontData primary, float pixelSize, List<FontData> fallbacks, long pageBudget) {
        if (!HarfBuzzLayout.available()) {
            throw new IllegalStateException("HarfBuzz bindings and natives are required for full shaping.");
        }
        Font font = loadDynamic(primary, pixelSize, fallbacks, pageBudget);
        font.dynamic.enableFullShaping();
        return font;
    }

    /**
     * Bakes missing Unicode pages for a text sample without drawing or uploading them.
     *
     * @param sample characters to prepare, including supplementary characters
     * @return number of distinct code points available after loading pages within the budget
     * @throws NullPointerException if the sample is null
     */
    public int preload(String sample) {
        return (int) sample.codePoints().distinct().filter(cp -> glyph(cp) != null).count();
    }

    /**
     * Bakes pages for an inclusive Unicode range without changing the layout cache.
     *
     * @param first starting code point
     * @param last final code point
     * @return count of available code points
     * @throws IllegalArgumentException if the range is reversed or outside Unicode
     */
    public int preload(int first, int last) {
        if (first < 0 || last > Character.MAX_CODE_POINT || last < first) {
            throw new IllegalArgumentException("Invalid Unicode range.");
        }
        int count = 0;
        for (int cp = first; cp <= last; cp++) {
            if (glyph(cp) != null) {
                count++;
            }
        }
        return count;
    }

    /**
     * Counts the RGBA data retained in all logical atlas pages.
     *
     * @return base and dynamic page bytes, excluding renderer scale variants
     */
    public long atlasBytes() {
        return atlas.pixels().length + (dynamic == null ? 0L : dynamic.used());
    }

    /**
     * Indicates whether additional glyph pages can be loaded on demand.
     *
     * @return true if additional Unicode pages are enabled
     */
    public boolean isDynamic() {
        return dynamic != null;
    }

    /**
     * Checks whether a run can be drawn from the initial page alone.
     *
     * @param run glyphs from this font
     * @return false when the run also references dynamically allocated pages
     */
    public boolean usesBaseAtlas(List<TextGlyph> run) {
        return dynamic == null || dynamic.usesBaseAtlas(run);
    }

    /**
     * Returns the atlas page addressed by a glyph from this font's layout.
     *
     * @param glyph positioned glyph retaining its original UV region
     * @return immutable page supplying its bitmap
     * @throws NullPointerException if the glyph is null
     */
    public ImageData atlas(TextGlyph glyph) {
        Objects.requireNonNull(glyph, "glyph");
        return dynamic == null ? atlas : dynamic.page(glyph.uv()).atlas;
    }

    /**
     * Bitmap page for a physical scale, indexed by original layout UVs.
     * Each replacement glyph's offsets are corrections to the original logical bounds.
     *
     * @param image physical-resolution coverage
     * @param replacements logical bounds corrections and new UVs
     */
    public record RasterPage(ImageData image, Map<Rect, Glyph> replacements) {
    }

    /**
     * Rasterizes the original outline page at a new pixel height, retaining logical pen
     * positions, line breaks and baseline. The caller can cache the result per atlas page.
     *
     * @param sample layout glyph identifying the page
     * @param height positive rasterization height in framebuffer pixels
     * @return physical page and glyph mappings
     * @throws NullPointerException if a dynamic font needs a sample to identify the page and it is null
     * @throws IllegalArgumentException if the height is invalid or the atlas is too large
     */
    public RasterPage rasterPage(TextGlyph sample, float height) {
        Font page = dynamic == null ? this : dynamic.page(sample.uv());
        return page.variant(height, null);
    }

    /**
     * Generates a scale-independent RGB distance field for selected glyphs from a single page.
     *
     * @param sample layout glyph identifying the page
     * @param regions original UV regions to include
     * @return atlas and logical corrections including the distance field margins
     * @throws NullPointerException if regions is null or a dynamic font receives a null sample
     * @throws IllegalStateException if outline conversion fails
     * @throws IllegalArgumentException if the generated page is too large
     */
    public RasterPage msdfPage(TextGlyph sample, Set<Rect> regions) {
        Font page = dynamic == null ? this : dynamic.page(sample.uv());
        return page.variant(MsdfGlyph.HEIGHT, Objects.requireNonNull(regions));
    }

    private RasterPage variant(float height, Set<Rect> regions) {
        int[] points = glyphs.values().stream().filter(g -> regions == null || regions.contains(g.uv()))
                .mapToInt(Glyph::codepoint).toArray();
        Font scaled = bake(source, height, points, style, 0, false, indexed, regions != null);
        float factor = pixelSize / height;
        Map<Rect, Glyph> replacements = new HashMap<>();
        for (int point : points) {
            Glyph original = baked(point);
            if (!original.uv().isEmpty()) {
                Glyph glyph = scaled.baked(original.codepoint());
                replacements.put(original.uv(), new Glyph(original.codepoint(), glyph.uv(),
                        glyph.offsetX() * factor - original.offsetX(),
                        glyph.offsetY() * factor - original.offsetY(),
                        glyph.width() * factor, glyph.height() * factor, original.advance()));
            }
        }
        return new RasterPage(scaled.atlas, Map.copyOf(replacements));
    }

    /**
     * Returns the default baked character set: printable ASCII, Latin-1, Cyrillic, Hebrew letters and common
     * typographic punctuation.
     *
     * @return a fresh copy of the default code points
     */
    public static int[] defaultCodepoints() {
        return DEFAULT_CODEPOINTS.clone();
    }

    /**
     * Returns the RGBA atlas generated at construction time.
     *
     * @return the font atlas image
     */
    public ImageData atlas() {
        return atlas;
    }

    /**
     * Returns the requested line size.
     *
     * @return the pixel size used when rasterizing the font
     */
    public float pixelSize() {
        return pixelSize;
    }

    /**
     * Returns the synthetic style baked into the glyph atlas.
     * Fonts created from a real bold or italic face with
     * {@code RenderManager.createFont(String, float, FontStyle)} report {@link FontStyle#REGULAR},
     * because their outlines already carry the style.
     *
     * @return the synthetic font style
     */
    public FontStyle style() {
        return style;
    }

    /**
     * Bakes another synthetic style with the same metrics, initial character set and fallback policy.
     *
     * @param requested synthetic weight and slant
     * @return new font without an uploaded texture
     * @throws NullPointerException if the style is null
     */
    public Font styled(FontStyle requested) {
        Font result = bake(source, pixelSize, glyphs.keySet().stream().mapToInt(Integer::intValue).toArray(),
                requested, letterSpacing, true);
        if (dynamic != null) {
            result.dynamic = dynamic.restyle(result);
        }
        return result;
    }

    /**
     * Returns the extra space inserted between adjacent glyphs.
     *
     * @return the letter spacing in logical UI units
     */
    public float letterSpacing() {
        return letterSpacing;
    }

    /**
     * Returns the distance from the top of the line to the baseline.
     *
     * @return the positive ascent in logical UI units
     */
    public float ascent() {
        return ascent;
    }

    /**
     * Returns the distance from the baseline to the bottom of the line.
     *
     * @return the negative descent in logical UI units
     */
    public float descent() {
        return descent;
    }

    /**
     * Returns the vertical distance between baselines.
     *
     * @return the positive line height in logical UI units
     */
    public float lineHeight() {
        return lineHeight;
    }

    /**
     * Returns a glyph, loading its page for dynamic fonts when necessary.
     *
     * @param codepoint Unicode code point
     * @return the glyph, or null when the code point is not baked or the font has no such glyph
     */
    public Glyph glyph(int codepoint) {
        Glyph value = baked(codepoint);
        return value != null || dynamic == null ? value : dynamic.glyph(codepoint);
    }

    Glyph baked(int codepoint) {
        return codepoint >= 0 && codepoint < commonGlyphs.length
                ? commonGlyphs[codepoint] : glyphs.get(codepoint);
    }

    /**
     * Returns the horizontal advance of a code point.
     *
     * @param codepoint Unicode code point
     * @return the advance in logical UI units, or zero when the glyph is not baked
     */
    public float advance(int codepoint) {
        Glyph glyph = glyph(codepoint);
        return glyph == null ? 0 : glyph.advance();
    }

    /**
     * Returns the kerning adjustment for a pair of code points from the same face.
     *
     * @param first leading code point
     * @param second trailing code point
     * @return the horizontal adjustment in logical UI units, or zero if the pair has no available adjustment
     */
    public float kerning(int first, int second) {
        if (dynamic != null && (baked(first) == null || baked(second) == null)) {
            return dynamic.kerning(first, second);
        }
        if ((first | second) >= 0 && (first | second) < asciiKerning.length) {
            float[] row = asciiKerning[first];
            return row == null ? 0 : row[second];
        }
        Float value = kerning.get(pairKey(first, second));
        return value == null ? 0 : value;
    }

    /**
     * Positions the glyph quads of a text block.
     * The origin is the top-left corner of the first line. Newlines start a new line and tabs
     * advance by four spaces. Dynamic fonts load missing pages on demand and skip unavailable glyphs.
     *
     * @param text text to lay out
     * @param x horizontal origin in logical UI units
     * @param y vertical origin in logical UI units
     * @return glyph quads in drawing order
     * @throws NullPointerException if {@code text} is null
     * @throws IllegalArgumentException if an origin is non-finite
     */
    public List<TextGlyph> layout(String text, float x, float y) {
        return layout(text, x, y, HorizontalAlignment.LEFT, VerticalAlignment.TOP);
    }

    /**
     * Positions the glyph quads of a text block relative to an anchor point.
     * Multiline text aligns every line horizontally within the anchor: left edges share the anchor,
     * centers share the anchor, or right edges share the anchor. Vertically the whole block is
     * placed below, around or above the anchor. Newlines start a new line, tabs advance by four
     * spaces and unavailable glyphs are skipped after any on-demand page loads.
     *
     * @param text text to lay out
     * @param x horizontal anchor in logical UI units
     * @param y vertical anchor in logical UI units
     * @param horizontal horizontal alignment applied to each line
     * @param vertical vertical alignment applied to the whole block
     * @return glyph quads in drawing order
     * @throws NullPointerException if {@code text} or an alignment is null
     * @throws IllegalArgumentException if an anchor is non-finite
     */
    public List<TextGlyph> layout(String text, float x, float y,
                                  HorizontalAlignment horizontal, VerticalAlignment vertical) {
        Objects.requireNonNull(horizontal, "horizontal");
        Objects.requireNonNull(vertical, "vertical");
        validateOrigin(x, y);
        List<TextGlyph> relative = layoutRelative(text, horizontal, vertical);
        if (x == 0 && y == 0) {
            return relative;
        }
        List<TextGlyph> quads = new ArrayList<>(relative.size());
        for (TextGlyph glyph : relative) {
            quads.add(glyph.translate(x, y));
        }
        return quads;
    }

    /**
     * Positions the glyph quads of a text block around the anchor {@code (0, 0)}.
     * The result is cached per text and alignment pair, so repeated frames reuse the same immutable
     * list. Callers can translate the quads to their destination without measuring the font again.
     *
     * @param text text to lay out
     * @param horizontal horizontal alignment applied to each line
     * @param vertical vertical alignment applied to the whole block
     * @return an immutable list of glyph quads
     * @throws NullPointerException if an argument is null
     */
    public List<TextGlyph> layoutRelative(String text, HorizontalAlignment horizontal,
                                          VerticalAlignment vertical) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(horizontal, "horizontal");
        Objects.requireNonNull(vertical, "vertical");
        return layoutBlockRelative(text, TextStyle.of(horizontal, vertical)).glyphs();
    }

    /**
     * Measures a text block using the font's shaping and kerning settings.
     * The height is the number of lines multiplied by {@link #lineHeight()}.
     *
     * @param text text to measure
     * @return an independent size in logical UI units
     * @throws NullPointerException if {@code text} is null
     */
    public Size measure(String text) {
        Objects.requireNonNull(text, "text");
        if (needsShaping(text) || VisualLine.required(text)) {
            return layoutBlockRelative(text, TextStyle.DEFAULT).size();
        }
        return measureSimple(text);
    }

    private Size measureSimple(String text) {
        LinePen pen = new LinePen();
        float maxWidth = 0;
        int lines = 1;
        for (int index = 0; index < text.length(); ) {
            int codepoint = text.codePointAt(index);
            index += Character.charCount(codepoint);
            if (codepoint == '\n') {
                maxWidth = Math.max(maxWidth, pen.x);
                pen = new LinePen();
                lines++;
            } else {
                pen.advance(codepoint, 0);
            }
        }
        return new Size(Math.max(maxWidth, pen.x), lines * lineHeight);
    }

    /**
     * Measures a text block using wrapping and truncation options.
     *
     * @param text text to measure
     * @param style layout options
     * @return an independent size in logical UI units
     * @throws NullPointerException if an argument is null
     */
    public Size measure(String text, TextStyle style) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(style, "style");
        return layoutBlockRelative(text, style).size();
    }

    /**
     * Positions the glyph quads of a wrapped text block.
     * The origin is the top-left corner of the block.
     *
     * @param text text to lay out
     * @param x horizontal origin in logical UI units
     * @param y vertical origin in logical UI units
     * @param style layout options
     * @return glyph quads in drawing order
     * @throws NullPointerException if an argument is null
     * @throws IllegalArgumentException if an origin is non-finite
     */
    public List<TextGlyph> layout(String text, float x, float y, TextStyle style) {
        Objects.requireNonNull(style, "style");
        validateOrigin(x, y);
        List<TextGlyph> relative = layoutBlockRelative(text, style).glyphs();
        if (x == 0 && y == 0) {
            return relative;
        }
        List<TextGlyph> quads = new ArrayList<>(relative.size());
        for (TextGlyph glyph : relative) {
            quads.add(glyph.translate(x, y));
        }
        return quads;
    }

    /**
     * Positions a wrapped text block relative to the origin {@code (0, 0)}.
     * Results are cached by text and style and can be reused across frames.
     *
     * @param text text to lay out
     * @param style layout options
     * @return an immutable text layout
     * @throws NullPointerException if an argument is null
     */
    public TextLayout layoutBlockRelative(String text, TextStyle style) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(style, "style");
        TextLayoutKey key = new TextLayoutKey(text, style);
        synchronized (textLayoutCache) {
            TextLayout cached = textLayoutCache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        TextLayout computed = buildTextLayout(text, style);
        synchronized (textLayoutCache) {
            TextLayout existing = textLayoutCache.putIfAbsent(key, computed);
            if (existing != null) {
                return existing;
            }
            // Keep room for small labels alongside a large editor document.
            cachedCharacters += key.weight();
            while (textLayoutCache.size() > MAX_LAYOUT_CACHE_ENTRIES
                    || cachedCharacters > MAX_LAYOUT_CHARACTERS) {
                cachedCharacters -= textLayoutCache.pollFirstEntry().getKey().weight();
            }
        }
        return computed;
    }

    private boolean needsShaping(String text) {
        return dynamic != null && (dynamic.shapeAll() || HarfBuzzLayout.required(text)) && HarfBuzzLayout.available();
    }

    private TextLayout buildTextLayout(String text, TextStyle style) {
        boolean shape = needsShaping(text);
        BreakIterator clusters = shape || VisualLine.required(text) ? VisualLine.boundaries(text) : null;
        List<LineSpec> specs = wrapLines(text, style, clusters, shape);
        VisualLine[] visual = clusters == null ? null : new VisualLine[specs.size()];
        Bidi paragraph = null;
        int paragraphStart = 0;
        int paragraphEnd = -1;
        float resolvedLineHeight = style.lineHeight() > 0 ? style.lineHeight() : lineHeight;
        float top = alignedTop(0, specs.size() * resolvedLineHeight, style.vertical());
        List<TextGlyph> quads = new ArrayList<>();
        List<TextLine> lines = new ArrayList<>(specs.size());
        int visibleEnd = specs.getLast().end();
        float[] advances = new float[visibleEnd];
        // The fallback ellipsis can add three glyphs beyond the retained source range.
        int[] sources = new int[visibleEnd + 3];
        int[] firstGlyph = new int[specs.size() + 1];
        boolean justify = style.horizontal() == HorizontalAlignment.JUSTIFY;
        float maxWidth = 0;
        for (int index = 0; index < specs.size(); index++) {
            LineSpec spec = specs.get(index);
            String lineText = spec.text();
            float width = spec.width();
            int spaces = justify ? spaceCount(lineText) : 0;
            VisualLine shaped = null;
            if (visual != null && !lineText.isEmpty()) {
                if (spec.start() >= paragraphEnd) {
                    paragraphStart = spec.start();
                    paragraphEnd = text.indexOf('\n', paragraphStart);
                    if (paragraphEnd < 0) {
                        paragraphEnd = text.length();
                    }
                    paragraph = new Bidi(text.substring(paragraphStart, paragraphEnd),
                            Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT);
                }
            }
            if (visual != null && !lineText.isEmpty()
                    && (shape || !paragraph.isLeftToRight() || VisualLine.required(lineText))) {
                Bidi bidi = lineText.length() == spec.end() - spec.start()
                        ? paragraph.createLineBidi(spec.start() - paragraphStart, spec.end() - paragraphStart)
                        : new Bidi(lineText, paragraph.getBaseLevel());
                shaped = new VisualLine(lineText, spec.start(), spec.end(), bidi, this, shape ? dynamic : null);
                visual[index] = shaped;
                LinePen measure = new LinePen();
                for (VisualLine.Cell cell : shaped.cells()) {
                    measure.advanceCell(cell, 0);
                }
                width = Math.max(0, measure.x);
            }
            float extraSpace = justify && !spec.paragraphEnd() && spaces > 0 && style.maxWidth() > width
                    ? (style.maxWidth() - width) / spaces : 0;
            float lineX = justify ? 0 : alignedX(0, width, style.horizontal());
            float lineY = top + index * resolvedLineHeight;
            firstGlyph[index] = quads.size();
            LinePen pen = new LinePen();
            if (shaped != null) {
                for (VisualLine.Cell cell : shaped.cells()) {
                    float before = pen.x;
                    int needed = quads.size() + (cell.shaped() ? cell.items().size() : cell.text().length());
                    if (needed > sources.length) {
                        sources = Arrays.copyOf(sources, Math.max(needed, sources.length * 2));
                    }
                    if (cell.shaped()) {
                        pen.advanceCell(cell, extraSpace);
                        for (var item : cell.items()) {
                            appendGlyph(quads, sources, Math.min(item.source(), spec.end()), item.glyph(),
                                    lineX + pen.origin + item.x(), lineY + item.y());
                        }
                        cell.place(before, pen.x);
                        continue;
                    }
                    for (int offset = 0; offset < cell.text().length(); ) {
                        int codepoint = cell.text().codePointAt(offset);
                        Glyph glyph = pen.advance(codepoint, extraSpace);
                        appendGlyph(quads, sources, Math.min(cell.start(), spec.end()), glyph,
                                lineX + pen.origin, lineY);
                        offset += Character.charCount(codepoint);
                    }
                    cell.place(before, pen.x);
                }
                shaped.resolvePositions();
            }
            for (int offset = 0; shaped == null && offset < lineText.length(); ) {
                int source = spec.start() + offset;
                int codepoint = lineText.codePointAt(offset);
                int units = Character.charCount(codepoint);
                float before = pen.x;
                Glyph glyph = pen.advance(codepoint, extraSpace);
                if (source < spec.end()) {
                    if (units == 2) {
                        advances[source] = before;
                    }
                    advances[source + units - 1] = pen.x;
                }
                appendGlyph(quads, sources, Math.min(source, spec.end()), glyph, lineX + pen.origin, lineY);
                offset += units;
            }
            float visibleWidth = width + extraSpace * spaces;
            lines.add(new TextLine(spec.start(), spec.end(), lineX, lineY, visibleWidth));
            maxWidth = Math.max(maxWidth, visibleWidth);
        }
        firstGlyph[specs.size()] = quads.size();
        return new TextLayout(this, text, style, new Size(maxWidth, specs.size() * resolvedLineHeight),
                resolvedLineHeight, quads, lines, advances, sources, firstGlyph, visual);
    }

    private void appendGlyph(List<TextGlyph> quads, int[] sources, int source, Glyph glyph, float x, float y) {
        if (glyph != null && glyph.width() > 0 && glyph.height() > 0) {
            sources[quads.size()] = source;
            Rect bounds = new Rect(x + glyph.offsetX(), y + ascent + glyph.offsetY(), glyph.width(), glyph.height());
            quads.add(new TextGlyph(bounds, glyph.uv()));
        }
    }

    private static int spaceCount(String text) {
        int count = 0;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == ' ' || character == '\t') {
                count++;
            }
        }
        return count;
    }

    private List<LineSpec> wrapLines(String text, TextStyle style, BreakIterator clusters, boolean shape) {
        List<LineSpec> lines = new ArrayList<>();
        int start = 0;
        while (true) {
            int newline = text.indexOf('\n', start);
            int end = newline < 0 ? text.length() : newline;
            wrapParagraph(text, start, end, style, lines, clusters, shape);
            if (lines.size() == style.maxLines()) {
                LineSpec last = lines.getLast();
                if (style.overflow() == TextOverflow.ELLIPSIS && (newline >= 0 || !last.paragraphEnd())) {
                    lines.set(lines.size() - 1, truncate(last, style.maxWidth(), shape));
                }
                break;
            }
            if (newline < 0) {
                break;
            }
            start = newline + 1;
        }
        return lines;
    }

    private void wrapParagraph(String text, int start, int end, TextStyle style, List<LineSpec> lines,
                               BreakIterator clusters, boolean shape) {
        float maxWidth = style.maxWidth();
        if (start == end || maxWidth <= 0) {
            String paragraph = text.substring(start, end);
            lines.add(new LineSpec(start, end, paragraph, true, shape ? 0 : measureSimple(paragraph).width()));
            return;
        }
        VisualLine.Cell[] measured = null;
        int paragraphStart = start;
        if (shape) {
            measured = new VisualLine.Cell[end - start];
            for (var cell : shapeLine(text.substring(start, end)).cells()) {
                measured[cell.start()] = cell;
            }
        }
        while (start < end && (style.maxLines() == 0 || lines.size() < style.maxLines())) {
            LineBreak lineBreak = findLineBreak(text, start, end, maxWidth, clusters, measured, paragraphStart);
            int lineEnd = lineBreak.end();
            if (shape && lineEnd < end) {
                // Joining forms and ligatures may change at a hard line break.
                while (lineEnd > clusters.following(start)
                        && shapedWidth(text.substring(start, lineEnd)) > maxWidth) {
                    lineEnd = clusters.preceding(lineEnd);
                }
            }
            int next = lineEnd;
            while (next < end && (text.charAt(next) == ' ' || text.charAt(next) == '\t')) {
                next = clusters == null ? next + 1 : Math.min(end, clusters.following(next));
            }
            lines.add(new LineSpec(start, lineEnd, text.substring(start, lineEnd),
                    next == end, lineBreak.width()));
            start = next;
        }
    }

    private VisualLine shapeLine(String text) {
        return new VisualLine(text, 0, text.length(), new Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT),
                this, dynamic);
    }

    private float shapedWidth(String text) {
        LinePen pen = new LinePen();
        for (var cell : shapeLine(text).cells()) {
            pen.advanceCell(cell, 0);
        }
        return Math.max(0, pen.x);
    }

    private LineBreak findLineBreak(String paragraph, int start, int limit, float maxWidth, BreakIterator clusters,
                                    VisualLine.Cell[] measured, int paragraphStart) {
        int end = start;
        int lastBreak = -1;
        float lastBreakWidth = 0;
        LinePen pen = new LinePen();
        while (end < limit) {
            int codepoint = paragraph.codePointAt(end);
            int next = clusters == null ? end + Character.charCount(codepoint)
                    : Math.min(limit, clusters.following(end));
            float before = pen.x;
            if (measured != null && measured[end - paragraphStart] != null) {
                pen.advanceCell(measured[end - paragraphStart], 0);
            } else if (next == end + Character.charCount(codepoint)) {
                pen.advance(codepoint, 0);
            } else {
                pen.advanceCluster(VisualLine.cluster(paragraph, end, next, this), 0);
            }
            if (pen.x > maxWidth) {
                if (end == start) {
                    return new LineBreak(next, Math.max(0, pen.x));
                }
                if (codepoint == ' ' || codepoint == '\t') {
                    lastBreak = end;
                    lastBreakWidth = before;
                }
                return lastBreak > start
                        ? new LineBreak(lastBreak, Math.max(0, lastBreakWidth))
                        : new LineBreak(end, Math.max(0, before));
            }
            if (codepoint == ' ' || codepoint == '\t') {
                lastBreak = end;
                lastBreakWidth = before;
            } else if (codepoint == '-') {
                lastBreak = next;
                lastBreakWidth = pen.x;
            }
            end = next;
        }
        return new LineBreak(end, Math.max(0, pen.x));
    }

    private LineSpec truncate(LineSpec line, float maxWidth, boolean shape) {
        String ellipsis = glyph(0x2026) != null ? "\u2026" : "...";
        String text = line.text();
        int keep = text.length();
        if (maxWidth > 0) {
            if (measure(ellipsis).width() > maxWidth) {
                return new LineSpec(line.start(), line.start(), "", true, 0);
            }
            if (shape) {
                BreakIterator boundaries = VisualLine.boundaries(text);
                while (keep > 0 && shapedWidth(text.substring(0, keep) + ellipsis) > maxWidth) {
                    keep = boundaries.preceding(keep);
                }
                return new LineSpec(line.start(), line.start() + keep, text.substring(0, keep) + ellipsis, true, 0);
            }
            keep = 0;
            LinePen pen = new LinePen();
            BreakIterator clusters = VisualLine.required(text) ? VisualLine.boundaries(text) : null;
            for (int index = 0; index < text.length(); ) {
                if (clusters == null) {
                    pen.advance(text.charAt(index++), 0);
                } else {
                    int next = clusters.following(index);
                    pen.advanceCluster(VisualLine.cluster(text, index, next, this), 0);
                    index = next;
                }
                float width = pen.x;
                int previous = pen.previous;
                for (int suffix = 0; suffix < ellipsis.length(); suffix++) {
                    pen.advance(ellipsis.charAt(suffix), 0);
                }
                if (pen.x <= maxWidth) {
                    keep = index;
                }
                pen.x = width;
                pen.previous = previous;
            }
        }
        String truncated = text.substring(0, keep) + ellipsis;
        return new LineSpec(line.start(), line.start() + keep, truncated, true,
                measureSimple(truncated).width());
    }

    private final class LinePen {
        private float x;
        private float origin;
        private int previous = -1;

        void advanceCell(VisualLine.Cell cell, float extraSpace) {
            if (!cell.shaped()) {
                advanceCluster(cell.text(), extraSpace);
                return;
            }
            if (previous >= 0) {
                x += letterSpacing;
            }
            origin = x;
            x += cell.advance() + (cell.text().equals(" ") ? extraSpace : 0);
            previous = cell.text().codePointAt(0);
        }

        void advanceCluster(String cluster, float extraSpace) {
            for (int i = 0; i < cluster.length(); ) {
                int codepoint = cluster.codePointAt(i);
                advance(codepoint, extraSpace);
                i += Character.charCount(codepoint);
            }
        }

        Glyph advance(int codepoint, float extraSpace) {
            if (codepoint == '\r' || codepoint >= 0x300 && Character.getType(codepoint) == Character.FORMAT) {
                return null;
            }
            Glyph glyph = glyph(codepoint == '\t' ? ' ' : codepoint);
            if (glyph == null || codepoint == '\t') {
                if (glyph != null) {
                    x += (glyph.advance() + letterSpacing) * 4 + extraSpace;
                }
                previous = -1;
                return null;
            }
            if (codepoint >= 0x300 && Character.getType(codepoint) == Character.NON_SPACING_MARK) {
                origin = x;
                return glyph;
            }
            if (previous >= 0) {
                x += letterSpacing + kerning(previous, codepoint);
            }
            origin = x;
            x += glyph.advance() + (codepoint == ' ' ? extraSpace : 0);
            previous = codepoint;
            return glyph;
        }
    }

    private static void validateOrigin(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Text origin must be finite.");
        }
    }

    private static float alignedX(float anchorX, float lineWidth, HorizontalAlignment alignment) {
        return switch (alignment) {
            case LEFT, JUSTIFY -> anchorX;
            case CENTER -> anchorX - lineWidth / 2;
            case RIGHT -> anchorX - lineWidth;
            default -> throw new IllegalStateException("Unknown horizontal alignment.");
        };
    }

    private static float alignedTop(float anchorY, float blockHeight, VerticalAlignment alignment) {
        return switch (alignment) {
            case TOP -> anchorY;
            case CENTER -> anchorY - blockHeight / 2;
            case BOTTOM -> anchorY - blockHeight;
            default -> throw new IllegalStateException("Unknown vertical alignment.");
        };
    }

    private static long pairKey(int first, int second) {
        return ((long) first << 32) | (second & 0xFFFFFFFFL);
    }

    private static Packing pack(List<StyledDraft> drafts) {
        long area = 0;
        int widest = 0;
        for (StyledDraft draft : drafts) {
            if (draft.width() > 0 && draft.height() > 0) {
                int paddedWidth = draft.width() + 2 * ATLAS_PADDING;
                int paddedHeight = draft.height() + 2 * ATLAS_PADDING;
                area += (long) paddedWidth * paddedHeight;
                widest = Math.max(widest, paddedWidth);
            }
        }

        int width = 64;
        long target = (long) Math.ceil(Math.sqrt(Math.max(1, area)));
        while (width < target || width < widest) {
            width <<= 1;
        }
        if (width > MAX_ATLAS_SIZE) {
            throw new IllegalArgumentException("Font atlas width exceeds " + MAX_ATLAS_SIZE + " pixels.");
        }

        List<PlacedGlyph> placed = new ArrayList<>(drafts.size());
        int penX = ATLAS_PADDING;
        int penY = ATLAS_PADDING;
        int rowHeight = 0;
        for (StyledDraft draft : drafts) {
            int glyphWidth = draft.width();
            int glyphHeight = draft.height();
            if (glyphWidth <= 0 || glyphHeight <= 0) {
                placed.add(new PlacedGlyph(draft, 0, 0));
                continue;
            }
            if (penX + glyphWidth + ATLAS_PADDING > width) {
                penX = ATLAS_PADDING;
                penY += rowHeight + ATLAS_PADDING;
                rowHeight = 0;
            }
            placed.add(new PlacedGlyph(draft, penX, penY));
            penX += glyphWidth + ATLAS_PADDING;
            rowHeight = Math.max(rowHeight, glyphHeight);
        }

        int height = Math.max(1, penY + rowHeight + ATLAS_PADDING);
        if (height > MAX_ATLAS_SIZE) {
            throw new IllegalArgumentException("Font atlas height exceeds " + MAX_ATLAS_SIZE + " pixels.");
        }
        byte[] pixels = new byte[width * height * 4];
        // Linear filtering must interpolate coverage, not darken the tint at glyph borders.
        for (int offset = 0; offset < pixels.length; offset += 4) {
            pixels[offset] = (byte) 0xFF;
            pixels[offset + 1] = (byte) 0xFF;
            pixels[offset + 2] = (byte) 0xFF;
        }
        return new Packing(width, height, pixels, placed);
    }

    private static void rasterize(STBTTFontinfo info, StyledDraft draft, float scale,
                                  boolean bold, boolean italic, int boldOffset,
                                  int atlasWidth, int x, int y, byte[] pixels) {
        int rawWidth = draft.rawWidth();
        int rawHeight = draft.rawHeight();
        ByteBuffer coverage = BufferUtils.createByteBuffer(rawWidth * rawHeight);
        STBTruetype.stbtt_MakeGlyphBitmapSubpixel(info, coverage, rawWidth, rawHeight,
                rawWidth, scale, scale, 0, 0, draft.raw().id());

        int sourceWidth = rawWidth;
        byte[] source = new byte[rawWidth * rawHeight];
        for (int index = 0; index < source.length; index++) {
            source[index] = coverage.get(index);
        }
        if (italic) {
            source = shear(source, sourceWidth, rawHeight, draft.width() - boldOffset,
                    -ITALIC_SLANT * draft.raw().y0() - draft.italicShift());
            sourceWidth = draft.width() - boldOffset;
        }
        if (bold) {
            source = thicken(source, sourceWidth, draft.width(), draft.height(), boldOffset);
            sourceWidth = draft.width();
        }

        int styledHeight = draft.height();
        for (int row = 0; row < styledHeight; row++) {
            for (int column = 0; column < sourceWidth; column++) {
                int alpha = source[row * sourceWidth + column] & 0xFF;
                int offset = ((y + row) * atlasWidth + x + column) * 4;
                pixels[offset + 3] = (byte) alpha;
            }
        }
    }

    /**
     * Shears a glyph bitmap for the synthetic italic style.
     * Every row is sampled between source columns by {@code topShift - ITALIC_SLANT * row}: rounding
     * the shift to whole pixels instead would turn slanted edges into a staircase.
     */
    static byte[] shear(byte[] source, int sourceWidth, int height, int targetWidth, float topShift) {
        byte[] sheared = new byte[targetWidth * height];
        for (int row = 0; row < height; row++) {
            float shift = topShift - ITALIC_SLANT * row;
            int sourceRow = row * sourceWidth;
            int targetRow = row * targetWidth;
            for (int column = 0; column < targetWidth; column++) {
                float sourceColumn = column - shift;
                int left = (int) Math.floor(sourceColumn);
                float fraction = sourceColumn - left;
                int first = left >= 0 && left < sourceWidth
                        ? source[sourceRow + left] & 0xFF : 0;
                int second = left + 1 >= 0 && left + 1 < sourceWidth
                        ? source[sourceRow + left + 1] & 0xFF : 0;
                int value = Math.round(first * (1 - fraction) + second * fraction);
                if (value > 0) {
                    sheared[targetRow + column] = (byte) value;
                }
            }
        }
        return sheared;
    }

    /**
     * Widens glyph coverage to the right by {@code boldOffset} pixels.
     * The shifted copies accumulate instead of replacing each other: a thin stem is usually split
     * over several partially covered pixels, and only adding that coverage up produces a solid
     * stroke. Taking the maximum instead would leave a translucent ghost beside the original stem.
     */
    static byte[] thicken(byte[] source, int sourceWidth, int targetWidth, int height,
                          int boldOffset) {
        byte[] thickened = new byte[targetWidth * height];
        for (int row = 0; row < height; row++) {
            int sourceRow = row * sourceWidth;
            int targetRow = row * targetWidth;
            for (int column = 0; column < sourceWidth; column++) {
                int value = source[sourceRow + column] & 0xFF;
                if (value == 0) {
                    continue;
                }
                for (int offsetX = 0; offsetX <= boldOffset; offsetX++) {
                    int target = targetRow + column + offsetX;
                    int combined = thickened[target] & 0xFF;
                    thickened[target] = (byte) Math.min(255, combined + value);
                }
            }
        }
        return thickened;
    }

    private static int[] buildDefaultCodepoints() {
        List<Integer> codepoints = new ArrayList<>();
        appendRange(codepoints, 0x20, 0x7E);
        appendRange(codepoints, 0xA0, 0xFF);
        appendRange(codepoints, 0x400, 0x4FF);
        appendRange(codepoints, 0x5D0, 0x5EA);
        int[] extras = {0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D,
                0x2022, 0x2026, 0x20AC, 0x2116};
        for (int extra : extras) {
            codepoints.add(extra);
        }
        int[] result = new int[codepoints.size()];
        for (int index = 0; index < result.length; index++) {
            result[index] = codepoints.get(index);
        }
        return result;
    }

    private static void appendRange(List<Integer> codepoints, int start, int end) {
        for (int codepoint = start; codepoint <= end; codepoint++) {
            codepoints.add(codepoint);
        }
    }

    private record GlyphDraft(int codepoint, int id, int x0, int y0, int x1, int y1, float advance) {
        int width() {
            return Math.max(0, x1 - x0);
        }

        int height() {
            return Math.max(0, y1 - y0);
        }
    }

    private record StyledDraft(GlyphDraft raw, int offsetX, int offsetY, int width, int height,
                               int rawWidth, int rawHeight, int italicShift) {
        int codepoint() {
            return raw.codepoint();
        }

        float advance() {
            return raw.advance();
        }
    }

    private record PlacedGlyph(StyledDraft draft, int x, int y) {
    }

    private record TextLayoutKey(String text, TextStyle style) {
        private int weight() {
            return Math.min(text.length(), MAX_LAYOUT_CHARACTERS / 2);
        }
    }

    private record LineSpec(int start, int end, String text, boolean paragraphEnd, float width) {
    }

    private record LineBreak(int end, float width) {
    }

    private record Packing(int width, int height, byte[] pixels, List<PlacedGlyph> placed) {
    }
}
