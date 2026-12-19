package com.lixui.render;

import com.github.weisj.jsvg.SVGDocument;
import com.github.weisj.jsvg.parser.LoaderContext;
import com.github.weisj.jsvg.parser.SVGLoader;
import com.github.weisj.jsvg.view.ViewBox;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * An RGBA8 image in row-major order, starting at the top-left pixel.
 * Pixel data is straight-alpha and not premultiplied. SVG edges are antialiased by default.
 * The pixel array is shared with the caller and must not be modified during texture upload.
 *
 * @param width image width in pixels
 * @param height image height in pixels
 * @param pixels RGBA bytes, four per pixel, from the top row to the bottom row
 */
public record ImageData(int width, int height, byte[] pixels) {
    // Keep the public RGBA record intact. Only decoded SVG payloads carry a vector source.
    private static final Map<ImageData, VectorSource> VECTORS = new WeakHashMap<>();

    static synchronized VectorSource source(ImageData image) {
        return VECTORS.get(image);
    }

    private static synchronized void remember(ImageData image, VectorSource source) {
        VECTORS.put(image, source);
    }

    /**
     * Converts this image to a white alpha mask in place, including future SVG rasterizations.
     */
    public void whiten() {
        for (int i = 0; i < pixels.length; i += 4) {
            pixels[i] = (byte) 255;
            pixels[i + 1] = (byte) 255;
            pixels[i + 2] = (byte) 255;
        }
        VectorSource vector = source(this);
        if (vector != null) {
            remember(this, new VectorSource(vector.document, vector.smooth, true));
        }
    }

    record VectorSource(SVGDocument document, boolean smooth, boolean mask) {
        ImageData rasterize(int width, int height) {
            payloadSize(width, height);
            BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = target.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        smooth ? RenderingHints.VALUE_ANTIALIAS_ON : RenderingHints.VALUE_ANTIALIAS_OFF);
                graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                synchronized (document) {
                    document.render(null, graphics, new ViewBox(0, 0, width, height));
                }
            } finally {
                graphics.dispose();
            }
            ImageData image = toImageData(target);
            if (mask) {
                image.whiten();
            }
            return image;
        }
    }
    /**
     * Creates image data, validating its dimensions and payload size.
     *
     * @param width image width in pixels
     * @param height image height in pixels
     * @param pixels RGBA bytes, four per pixel
     * @throws NullPointerException if {@code pixels} is null
     * @throws IllegalArgumentException if a dimension is not positive or the payload size is wrong
     */
    public ImageData {
        Objects.requireNonNull(pixels, "pixels");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Image dimensions must be positive.");
        }
        int expected = payloadSize(width, height);
        if (pixels.length != expected) {
            throw new IllegalArgumentException(
                    "RGBA8 image requires " + expected + " bytes, got " + pixels.length + ".");
        }
    }

    /**
     * Reads a static SVG or an ImageIO-supported image from the classpath.
     * The returned pixels keep the source dimensions and straight alpha.
     *
     * @param resource classpath resource path, with or without a leading slash
     * @return the decoded image data
     * @throws NullPointerException if {@code resource} is null
     * @throws IllegalArgumentException if the resource is missing or its format is unsupported
     * @throws UncheckedIOException if the resource cannot be read
     */
    public static ImageData fromResource(String resource) {
        return fromResource(resource, true);
    }

    /**
     * Loads an image at its intrinsic size with optional SVG edge smoothing.
     *
     * @param resource classpath image path
     * @param smooth whether to antialias SVG edges; ignored for raster images
     * @return decoded straight-alpha pixels
     * @throws NullPointerException if the resource path is null
     * @throws IllegalArgumentException if the resource is missing or unsupported
     * @throws UncheckedIOException if the resource cannot be read
     */
    public static ImageData fromResource(String resource, boolean smooth) {
        Objects.requireNonNull(resource, "resource");
        return readResource(resource, 0, 0, smooth);
    }

    /**
     * Reads and downsamples or upsamples a classpath image to the requested size.
     * SVG resources render directly into the target viewport; raster images use bicubic interpolation.
     *
     * @param resource classpath resource path, with or without a leading slash
     * @param width target width in pixels
     * @param height target height in pixels
     * @return the decoded and resized image data
     * @throws NullPointerException if {@code resource} is null
     * @throws IllegalArgumentException if a target dimension is not positive, the resource is
     *                                  missing, or its format is unsupported
     * @throws UncheckedIOException if the resource cannot be read
     */
    public static ImageData fromResource(String resource, int width, int height) {
        return fromResource(resource, width, height, true);
    }

    /**
     * Loads a classpath image at the requested size with optional SVG edge smoothing.
     *
     * @param resource classpath image path
     * @param width target width in pixels
     * @param height target height in pixels
     * @param smooth whether to antialias SVG edges; ignored for raster images
     * @return decoded straight-alpha pixels
     * @throws NullPointerException if the resource path is null
     * @throws IllegalArgumentException if the size is invalid or the resource is missing or unsupported
     * @throws UncheckedIOException if the resource cannot be read
     */
    public static ImageData fromResource(String resource, int width, int height, boolean smooth) {
        Objects.requireNonNull(resource, "resource");
        payloadSize(width, height);
        return readResource(resource, width, height, smooth);
    }

    /**
     * Reads a static SVG or an ImageIO-supported file at its intrinsic size.
     *
     * @param path image file; SVG files are identified by their extension
     * @return decoded straight-alpha pixels
     * @throws NullPointerException if the path is null
     * @throws IllegalArgumentException if the format or dimensions are unsupported
     * @throws UncheckedIOException if the file cannot be read
     */
    public static ImageData fromFile(Path path) {
        return fromFile(path, true);
    }

    /**
     * Loads an image file at its intrinsic size with optional SVG edge smoothing.
     *
     * @param path source image file
     * @param smooth whether to antialias SVG edges; ignored for raster images
     * @return decoded straight-alpha pixels
     * @throws NullPointerException if the path is null
     * @throws IllegalArgumentException if the format or dimensions are unsupported
     * @throws UncheckedIOException if the file cannot be read
     */
    public static ImageData fromFile(Path path, boolean smooth) {
        return readFile(path, 0, 0, smooth);
    }

    /**
     * Renders an SVG into a target viewport or resizes a raster image to fit the requested dimensions.
     *
     * @param path image file; SVG files are identified by their extension
     * @param width target width in pixels
     * @param height target height in pixels
     * @return decoded straight-alpha pixels at the requested size
     * @throws NullPointerException if the path is null
     * @throws IllegalArgumentException if the format or dimensions are unsupported
     * @throws UncheckedIOException if the file cannot be read
     */
    public static ImageData fromFile(Path path, int width, int height) {
        return fromFile(path, width, height, true);
    }

    /**
     * Loads an image file at the requested size with optional SVG edge smoothing.
     *
     * @param path source image file
     * @param width target width in pixels
     * @param height target height in pixels
     * @param smooth whether to antialias SVG edges; ignored for raster images
     * @return decoded straight-alpha pixels
     * @throws NullPointerException if the path is null
     * @throws IllegalArgumentException if the format or dimensions are unsupported
     * @throws UncheckedIOException if the file cannot be read
     */
    public static ImageData fromFile(Path path, int width, int height, boolean smooth) {
        payloadSize(width, height);
        return readFile(path, width, height, smooth);
    }

    /**
     * Converts a decoded raster image to RGBA8 pixels with straight alpha.
     * The source image is copied; later changes to it do not affect the returned data.
     *
     * @param image decoded image with a top-left origin
     * @return the converted image data
     * @throws NullPointerException if {@code image} is null
     */
    public static ImageData fromBufferedImage(BufferedImage image) {
        Objects.requireNonNull(image, "image");
        return toImageData(image);
    }

    private static ImageData readFile(Path path, int width, int height, boolean smooth) {
        try (InputStream input = Files.newInputStream(path)) {
            return decode(input, path.toString(), width, height, smooth);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read image file: " + path, exception);
        }
    }

    private static ImageData decode(InputStream input, String name, int width, int height, boolean smooth)
            throws IOException {
        if (name.toLowerCase(Locale.ROOT).endsWith(".svg")) {
            SVGDocument document = new SVGLoader().load(input, null, LoaderContext.createDefault());
            if (document == null) {
                throw new IllegalArgumentException("Invalid SVG: " + name);
            }
            if (width == 0) {
                width = (int) Math.ceil(document.size().getWidth());
                height = (int) Math.ceil(document.size().getHeight());
            }
            VectorSource vector = new VectorSource(document, smooth, false);
            ImageData image = vector.rasterize(width, height);
            remember(image, vector);
            return image;
        }
        BufferedImage image = ImageIO.read(input);
        if (image == null) {
            throw new IllegalArgumentException("Unsupported image: " + name);
        }
        if (width == 0 || (image.getWidth() == width && image.getHeight() == height)) {
            return toImageData(image);
        }
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return toImageData(scaled);
    }

    private static ImageData readResource(String resource, int width, int height, boolean smooth) {
        String path = resource.startsWith("/") ? resource : "/" + resource;
        try (InputStream input = ImageData.class.getResourceAsStream(path)) {
            if (input == null) {
                throw new IllegalArgumentException("Image resource not found: " + resource);
            }
            return decode(input, resource, width, height, smooth);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read image resource: " + resource, exception);
        }
    }

    private static ImageData toImageData(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] pixels = new byte[payloadSize(width, height)];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                int argb = row[x];
                int offset = (y * width + x) * 4;
                pixels[offset] = (byte) (argb >> 16);
                pixels[offset + 1] = (byte) (argb >> 8);
                pixels[offset + 2] = (byte) argb;
                pixels[offset + 3] = (byte) (argb >>> 24);
            }
        }
        return new ImageData(width, height, pixels);
    }

    private static int payloadSize(int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE / 4) {
            throw new IllegalArgumentException("Image dimensions must fit an RGBA8 byte array.");
        }
        return width * height * 4;
    }
}
