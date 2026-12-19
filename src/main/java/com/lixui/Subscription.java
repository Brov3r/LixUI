package com.lixui;

/** A registration owned by the caller on the UI thread. */
@FunctionalInterface
public interface Subscription extends AutoCloseable {
    /** Removes this registration. Repeated calls are harmless. */
    @Override
    void close();
}
