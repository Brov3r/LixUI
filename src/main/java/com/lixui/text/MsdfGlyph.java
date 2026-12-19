package com.lixui.text;

import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTTVertex;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.msdfgen.MSDFGen;
import org.lwjgl.util.msdfgen.MSDFGenBitmap;
import org.lwjgl.util.msdfgen.MSDFGenTransform;
import org.lwjgl.util.msdfgen.MSDFGenVector2;

/** Converts STB outlines to msdfgen curves in atlas texels, with Y pointing up. */
final class MsdfGlyph {
    static final int HEIGHT = 48;
    static final int PADDING = 5;

    private MsdfGlyph() {
    }

    static void render(STBTTFontinfo info, int id, float scale, float shear, float weight,
                       int left, int top, int width, int height, byte[] atlas, int offset, int stride) {
        var vertices = STBTruetype.stbtt_GetGlyphShape(info, id);
        if (vertices == null) {
            return;
        }
        try (var stack = MemoryStack.stackPush()) {
            var handle = stack.mallocPointer(1);
            check(MSDFGen.msdf_shape_alloc(handle));
            long shape = handle.get(0);
            try {
                outline(stack, vertices, shape, scale, shear);
                check(MSDFGen.msdf_shape_normalize(shape));
                check(MSDFGen.msdf_shape_orient_contours(shape));
                check(MSDFGen.msdf_shape_edge_colors_ink_trap(shape, 3.0));
                var transform = MSDFGenTransform.malloc(stack);
                transform.scale().set(1, 1);
                transform.translation().set(-left + weight, top + height);
                // Both fragment shaders decode a six-texel signed distance range.
                transform.distance_mapping().set(-3 - weight, 3 - weight);
                var bitmap = MSDFGenBitmap.malloc(stack);
                check(MSDFGen.msdf_bitmap_alloc(MSDFGen.MSDF_BITMAP_TYPE_MSDF, width, height, bitmap));
                try {
                    check(MSDFGen.msdf_generate_msdf(bitmap, shape, transform));
                    check(MSDFGen.msdf_bitmap_get_pixels(bitmap, handle));
                    var values = MemoryUtil.memFloatBuffer(handle.get(0), width * height * 3);
                    for (int row = height - 1; row >= 0; row--) {
                        int dst = offset + row * stride;
                        for (int x = 0; x < width; x++) {
                            for (int channel = 0; channel < 3; channel++) {
                                atlas[dst++] = (byte) Math.clamp(Math.round(values.get() * 255), 0, 255);
                            }
                            atlas[dst++] = (byte) 255;
                        }
                    }
                } finally {
                    MSDFGen.msdf_bitmap_free(bitmap);
                }
            } finally {
                MSDFGen.msdf_shape_free(shape);
            }
        } finally {
            STBTruetype.stbtt_FreeShape(info, vertices);
        }
    }

    private static void outline(MemoryStack stack, STBTTVertex.Buffer vertices, long shape, float scale, float shear) {
        var out = stack.mallocPointer(1);
        var point = MSDFGenVector2.malloc(stack);
        long contour = 0;
        int x = 0;
        int y = 0;
        for (var v : vertices) {
            if (v.type() == STBTruetype.STBTT_vmove) {
                contour = 0;
            } else if (x != v.x() || y != v.y() || v.type() != STBTruetype.STBTT_vline) {
                if (contour == 0) {
                    check(MSDFGen.msdf_shape_add_contour(shape, out));
                    contour = out.get(0);
                }
                int type = switch (v.type()) {
                    case STBTruetype.STBTT_vcurve -> MSDFGen.MSDF_SEGMENT_TYPE_QUADRATIC;
                    case STBTruetype.STBTT_vcubic -> MSDFGen.MSDF_SEGMENT_TYPE_CUBIC;
                    default -> MSDFGen.MSDF_SEGMENT_TYPE_LINEAR;
                };
                check(MSDFGen.msdf_segment_alloc(type, out));
                long segment = out.get(0);
                try {
                    set(segment, 0, point, x, y, scale, shear);
                    int next = 1;
                    if (type != MSDFGen.MSDF_SEGMENT_TYPE_LINEAR) {
                        set(segment, next++, point, v.cx(), v.cy(), scale, shear);
                    }
                    if (type == MSDFGen.MSDF_SEGMENT_TYPE_CUBIC) {
                        set(segment, next++, point, v.cx1(), v.cy1(), scale, shear);
                    }
                    set(segment, next, point, v.x(), v.y(), scale, shear);
                    check(MSDFGen.msdf_contour_add_edge(contour, segment));
                } catch (RuntimeException failure) {
                    // A successful add transfers ownership to the contour.
                    MSDFGen.msdf_segment_free(segment);
                    throw failure;
                }
            }
            x = v.x();
            y = v.y();
        }
    }

    private static void set(long edge, int index, MSDFGenVector2 point, int x, int y, float scale, float shear) {
        check(MSDFGen.msdf_segment_set_point(edge, index, point.set((x + y * shear) * scale, y * scale)));
    }

    private static void check(int status) {
        if (status != MSDFGen.MSDF_SUCCESS) {
            throw new IllegalStateException("msdfgen failed with status " + status);
        }
    }
}
