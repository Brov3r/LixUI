package com.lixui.binding;

import com.lixui.Subscription;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A readable value observed synchronously on the UI thread.
 *
 * @param <T> type of the current value
 */
public interface ObservableValue<T> {
    /**
     * Reads the current value.
     *
     * @return latest value
     */
    T get();

    /**
     * Observes subsequent updates without replaying the current value.
     *
     * @param listener callback for new values
     * @return registration to close when observation ends
     * @throws NullPointerException if the listener is null
     */
    Subscription subscribe(Consumer<? super T> listener);

    /**
     * Projects this value without retaining a permanent subscription to it.
     *
     * @param <R> type of the derived value
     * @param mapper conversion applied to reads and notifications
     * @return read-only projection of this value
     * @throws NullPointerException if the mapper is null
     */
    default <R> ObservableValue<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper");
        return new ObservableValue<>() {
            /**
             * Evaluates the projection.
             *
             * @return mapped current value
             */
            @Override
            public R get() {
                return mapper.apply(ObservableValue.this.get());
            }

            /**
             * Observes projections of subsequent source updates.
             *
             * @param listener receiver of mapped values
             * @return registration on the original source
             * @throws NullPointerException if the listener is null
             */
            @Override
            public Subscription subscribe(Consumer<? super R> listener) {
                Objects.requireNonNull(listener, "listener");
                return ObservableValue.this.subscribe(value -> listener.accept(mapper.apply(value)));
            }
        };
    }
}
