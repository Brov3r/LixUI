package com.lixui.widget.image;

import com.lixui.input.InputState;
import com.lixui.render.Texture;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemoteImageLoaderTest {
    private static final URI IMAGE_URI = URI.create("https://example.test/image.png");

    @Test
    void decodesAtTheRequestedSizeOnTheRenderThreadQueue() throws IOException {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            RemoteImageLoader loader = loader(manager, png(100, 50));
            try {
                AtomicReference<Texture> ready = new AtomicReference<>();
                AtomicReference<Throwable> error = new AtomicReference<>();
                ImageRequest request = new ImageRequest(IMAGE_URI, 50, 50);
                ImageHandle handle = loader.load(request, ready::set, error::set);

                assertNull(ready.get());
                manager.update(0.016f);

                assertNull(error.get());
                assertNotNull(ready.get());
                assertEquals(50, ready.get().width());
                assertEquals(25, ready.get().height());
                handle.close();
            } finally {
                loader.close();
            }
        }
    }

    @Test
    void cancellationImmediatelyFreesAQueuedSlot() throws InterruptedException {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (WidgetManager manager = manager(new TestBackend());
                RemoteImageLoader loader = new RemoteImageLoader(manager.context(), uri -> {
                    started.countDown();
                    release.await();
                    return png(1, 1);
                }, executor)) {
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicReference<Texture> result = new AtomicReference<>();
            loader.load(new ImageRequest(IMAGE_URI, 1, 1), result::set, error::set);
            assertTrue(started.await(2, TimeUnit.SECONDS));
            ImageHandle queued = loader.load(new ImageRequest(IMAGE_URI, 2, 2), result::set, error::set);
            loader.load(new ImageRequest(IMAGE_URI, 3, 3), result::set, error::set);
            manager.update(0);
            assertTrue(error.get() instanceof RejectedExecutionException);
            queued.close();
            assertTrue(executor.getQueue().isEmpty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void downloadsOffTheRenderThread() throws Exception {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            CountDownLatch fetchStarted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            RemoteImageLoader loader = new RemoteImageLoader(manager.context(),
                    uri -> {
                        fetchStarted.countDown();
                        release.await();
                        return png(20, 20);
                    }, executor);
            try {
                AtomicReference<Texture> ready = new AtomicReference<>();
                AtomicReference<Throwable> error = new AtomicReference<>();
                ImageHandle handle = loader.load(new ImageRequest(IMAGE_URI, 20, 20),
                        ready::set, error::set);

                assertTrue(fetchStarted.await(2, TimeUnit.SECONDS));
                manager.update(0.016f);
                assertNull(ready.get());

                release.countDown();
                long deadline = System.nanoTime() + 2_000_000_000L;
                while (ready.get() == null && error.get() == null
                        && System.nanoTime() < deadline) {
                    manager.update(0.016f);
                    Thread.sleep(5);
                }
                assertNull(error.get(), () -> String.valueOf(error.get()));
                assertNotNull(ready.get());
                handle.close();
            } finally {
                release.countDown();
                loader.close();
            }
        }
    }

    @Test
    void deduplicatesConcurrentRequestsForTheSameKey() throws IOException {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            AtomicInteger fetches = new AtomicInteger();
            RemoteImageLoader loader = new RemoteImageLoader(manager.context(),
                    uri -> {
                        fetches.incrementAndGet();
                        return png(40, 20);
                    }, new DirectExecutorService());
            try {
                AtomicReference<Texture> firstTexture = new AtomicReference<>();
                AtomicReference<Texture> secondTexture = new AtomicReference<>();
                ImageRequest request = new ImageRequest(IMAGE_URI, 40, 20);
                ImageHandle first = loader.load(request, firstTexture::set, error -> {
                });
                ImageHandle second = loader.load(request, secondTexture::set, error -> {
                });

                manager.update(0.016f);
                assertEquals(1, fetches.get());
                assertSame(firstTexture.get(), secondTexture.get());
                first.close();
                second.close();
            } finally {
                loader.close();
            }
        }
    }

    @Test
    void closingAHandleSuppressesItsCallback() throws IOException {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            RemoteImageLoader loader = loader(manager, png(20, 20));
            try {
                AtomicReference<Texture> ready = new AtomicReference<>();
                ImageRequest request = new ImageRequest(IMAGE_URI, 20, 20);
                ImageHandle handle = loader.load(request, ready::set, error -> {
                });
                handle.close();
                manager.update(0.016f);
                assertNull(ready.get());
            } finally {
                loader.close();
            }
        }
    }

    @Test
    void reportsFetchFailures() {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            RemoteImageLoader loader = new RemoteImageLoader(manager.context(),
                    uri -> {
                        throw new IOException("fetch failed");
                    }, new DirectExecutorService());
            try {
                AtomicReference<Texture> ready = new AtomicReference<>();
                AtomicReference<Throwable> error = new AtomicReference<>();
                ImageRequest request = new ImageRequest(IMAGE_URI, 20, 20);
                ImageHandle handle = loader.load(request, ready::set, error::set);
                manager.update(0.016f);

                assertNull(ready.get());
                assertNotNull(error.get());
                assertTrue(error.get() instanceof IOException);
                handle.close();
            } finally {
                loader.close();
            }
        }
    }

    @Test
    void isolatesReadyCallbackFailures() throws IOException {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend);
                RemoteImageLoader loader = loader(manager, png(20, 20))) {
            ImageRequest request = new ImageRequest(IMAGE_URI, 20, 20);
            AtomicReference<Texture> firstReady = new AtomicReference<>();
            AtomicReference<Texture> secondReady = new AtomicReference<>();
            ImageHandle first = loader.load(request, texture -> {
                firstReady.set(texture);
                throw new IllegalStateException("ready callback failed");
            }, error -> {
                throw new AssertionError(error);
            });
            ImageHandle second = loader.load(request, secondReady::set, error -> {
                throw new AssertionError(error);
            });

            manager.update(0);

            assertNotNull(firstReady.get());
            assertSame(firstReady.get(), secondReady.get());
            first.close();
            second.close();
        }
    }

    @Test
    void isolatesErrorCallbackFailures() {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend);
                RemoteImageLoader loader = new RemoteImageLoader(manager.context(), uri -> {
                    throw new IOException("fetch failed");
                }, new DirectExecutorService())) {
            ImageRequest request = new ImageRequest(IMAGE_URI, 20, 20);
            AtomicReference<Throwable> firstError = new AtomicReference<>();
            AtomicReference<Throwable> secondError = new AtomicReference<>();
            ImageHandle first = loader.load(request, texture -> {
                throw new AssertionError("Unexpected image.");
            }, error -> {
                firstError.set(error);
                throw new IllegalStateException("error callback failed");
            });
            ImageHandle second = loader.load(request, texture -> {
                throw new AssertionError("Unexpected image.");
            }, secondError::set);

            manager.update(0);

            assertTrue(firstError.get() instanceof IOException);
            assertSame(firstError.get(), secondError.get());
            first.close();
            second.close();
        }
    }

    @Test
    void releasingLastHandleTrimsOverBudgetTextureOnRenderThread() throws IOException {
        TestBackend backend = new TestBackend();
        byte[] image = png(20, 20);
        try (WidgetManager manager = manager(backend);
                RemoteImageLoader loader = new RemoteImageLoader(manager.context(), uri -> image,
                        new DirectExecutorService(), 0)) {
            AtomicReference<Texture> ready = new AtomicReference<>();
            ImageHandle handle = loader.load(new ImageRequest(IMAGE_URI, 20, 20), ready::set,
                    error -> {
                        throw new AssertionError(error);
                    });
            manager.update(0);
            assertNotNull(ready.get());
            handle.close();
            assertNull(backend.lastDestroyedTexture());
            manager.update(0);
            assertSame(ready.get(), backend.lastDestroyedTexture());
        }
    }

    @Test
    void closingLoaderSuppressesQueuedCacheHit() throws IOException {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend);
                RemoteImageLoader loader = loader(manager, png(20, 20))) {
            ImageRequest request = new ImageRequest(IMAGE_URI, 20, 20);
            AtomicReference<Texture> ready = new AtomicReference<>();
            loader.load(request, ready::set, error -> {
                throw new AssertionError(error);
            });
            manager.update(0);
            assertNotNull(ready.get());
            ready.set(null);
            loader.load(request, ready::set, error -> {
                throw new AssertionError(error);
            });
            loader.close();
            manager.update(0);
            assertNull(ready.get());
        }
    }

    private static RemoteImageLoader loader(WidgetManager manager, byte[] bytes) {
        return new RemoteImageLoader(manager.context(), uri -> bytes, new DirectExecutorService());
    }

    private static byte[] png(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static WidgetManager manager(TestBackend backend) {
        WidgetManager manager = new WidgetManager(new InputState(), backend);
        manager.resize(TestViewports.LOGICAL);
        return manager;
    }

    private static final class DirectExecutorService extends AbstractExecutorService {
        private boolean shutdown;

        /** Rejects further submissions to the synchronous executor. */
        @Override
        public void shutdown() {
            shutdown = true;
        }

        /**
         * Stops accepting work immediately.
         *
         * @return an empty list because this executor never queues work
         */
        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.of();
        }

        /**
         * Reports whether submissions have stopped.
         *
         * @return true after either shutdown method is called
         */
        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        /**
         * Reports termination of the synchronous executor.
         *
         * @return true once shutdown has been requested
         */
        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        /**
         * Reports termination without waiting for worker threads.
         *
         * @param timeout maximum wait, unused for synchronous execution
         * @param unit unit of the requested timeout
         * @return true if the executor has shut down
         */
        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return isTerminated();
        }

        /**
         * Runs the task on the calling thread.
         *
         * @param command submitted task
         * @throws RejectedExecutionException if shutdown has been requested
         */
        @Override
        public void execute(Runnable command) {
            if (shutdown) {
                throw new RejectedExecutionException();
            }
            command.run();
        }
    }
}
