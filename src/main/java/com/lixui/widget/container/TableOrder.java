package com.lixui.widget.container;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Orders numeric keys together and keeps other comparable types in separate groups. */
final class TableOrder {
    private TableOrder() {
    }

    @SuppressWarnings("unchecked")
    static int compare(Object first, Object second) {
        if (first instanceof Number left) {
            return second instanceof Number right ? compareNumbers(left, right) : -1;
        }
        if (second instanceof Number) {
            return 1;
        }
        if (first.getClass() != second.getClass()) {
            return first.getClass().getName().compareTo(second.getClass().getName());
        }
        if (first instanceof String text) {
            return text.compareToIgnoreCase((String) second);
        }
        try {
            return ((Comparable<Object>) first).compareTo(second);
        } catch (ClassCastException ignored) {
            return first.toString().compareToIgnoreCase(second.toString());
        }
    }

    private static int compareNumbers(Number left, Number right) {
        if (integral(left) && integral(right)) {
            return Long.compare(left.longValue(), right.longValue());
        }
        if ((left instanceof Float || left instanceof Double)
                && (right instanceof Float || right instanceof Double)) {
            return Double.compare(left.doubleValue() + 0.0, right.doubleValue() + 0.0);
        }
        int leftGroup = group(left);
        int rightGroup = group(right);
        if (leftGroup != 0 || rightGroup != 0) {
            return Integer.compare(leftGroup, rightGroup);
        }
        return decimal(left).compareTo(decimal(right));
    }

    private static boolean integral(Number number) {
        return number instanceof Long || number instanceof Integer
                || number instanceof Short || number instanceof Byte;
    }

    private static int group(Number number) {
        if (number instanceof BigInteger || number instanceof BigDecimal || Double.isFinite(number.doubleValue())) {
            return 0;
        }
        return Double.isNaN(number.doubleValue()) ? 2 : number.doubleValue() < 0 ? -1 : 1;
    }

    private static BigDecimal decimal(Number number) {
        if (number instanceof BigDecimal decimal) {
            return decimal;
        }
        if (number instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        return integral(number) ? BigDecimal.valueOf(number.longValue()) : BigDecimal.valueOf(number.doubleValue());
    }
}
