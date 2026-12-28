package dev.bbreview;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Resolve only public overloads whose JVM signatures changed between supported IDEs. */
final class PlatformApi {
    private PlatformApi() {}

    static Method find(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters);
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    static Method require(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters);
        } catch (NoSuchMethodException absent) {
            throw new IllegalStateException(absent);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T call(Method method, Object instance, Object... args) {
        try {
            return (T) method.invoke(instance, args);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(method.toString(), cause);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
