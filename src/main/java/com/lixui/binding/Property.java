package com.lixui.binding;

import com.lixui.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Mutable UI-thread value with ordered synchronous notifications.
 *
 * @param <T> type of value stored
 */
public final class Property<T> implements ObservableValue<T> {
    private final List<Consumer<T>> listeners = new ArrayList<>();
    private T value;
    private boolean notifying;

    private Property(T value) {
        this.value = value;
    }

    /**
     * Creates a writable property.
     *
     * @param <T> type of the stored value
     * @param initial initial value, possibly null
     * @return independent writable property
     */
    public static <T> Property<T> of(T initial) {
        return new Property<>(initial);
    }

    /**
     * Reads the most recent assignment.
     *
     * @return current value, possibly null
     */
    @Override
    public T get() {
        return value;
    }

    /**
     * Updates the value and notifies a snapshot of the listeners in registration order.
     * Equal values and writes returning through an active notification cycle are ignored.
     *
     * @param next replacement value
     */
    public void set(T next) {
        if (notifying || Objects.equals(next, value)) {
            return;
        }
        value = next;
        notifying = true;
        try {
            for (Consumer<T> listener : List.copyOf(listeners)) {
                listener.accept(next);
            }
        } finally {
            notifying = false;
        }
    }

    /**
     * Registers a callback for subsequent changes.
     *
     * @param listener observer of new values
     * @return independently removable registration
     * @throws NullPointerException if the listener is null
     */
    @Override
    public Subscription subscribe(Consumer<? super T> listener) {
        Objects.requireNonNull(listener, "listener");
        Consumer<T> entry = listener::accept;
        listeners.add(entry);
        return () -> listeners.remove(entry);
    }

    /**
     * Copies the source value immediately and follows future changes.
     *
     * @param source upstream model
     * @return registration to end synchronization
     * @throws NullPointerException if the source is null
     */
    public Subscription bind(ObservableValue<? extends T> source) {
        set(source.get());
        return source.subscribe(this::set);
    }

    /**
     * Synchronizes both properties, taking the initial value from the other property.
     *
     * @param other peer to follow and update
     * @return registration to end synchronization in both directions
     * @throws NullPointerException if the peer is null
     */
    public Subscription bindBidirectional(Property<T> other) {
        Subscription forward = bind(other);
        Subscription reverse = subscribe(other::set);
        return () -> {
            forward.close();
            reverse.close();
        };
    }
}
