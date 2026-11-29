package de.hsh.favs.sharewise.groups.internal.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.ExecuteListenerProvider;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Lexically scoped jOOQ execution observation for real Group database operations. */
final class GroupStatementCapture implements ExecuteListener {
    record Captured<T>(T value, List<String> sql) { }

    private record Capture(List<String> statements, Consumer<String> beforeExecution) { }

    private final ScopedValue<Capture> current = ScopedValue.newInstance();

    <T> Captured<T> run(Supplier<T> operation) {
        return run(operation, sql -> { });
    }

    <T> Captured<T> run(Supplier<T> operation, Consumer<String> beforeExecution) {
        List<String> captured = new ArrayList<>();
        T value = ScopedValue.where(current, new Capture(captured, beforeExecution)).call(operation::get);
        return new Captured<>(value, List.copyOf(captured));
    }

    @Override public void executeStart(ExecuteContext context) {
        if (current.isBound()) {
            Capture capture = current.get();
            String sql = context.sql().strip().toLowerCase(Locale.ROOT);
            capture.statements().add(sql);
            capture.beforeExecution().accept(sql);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class CaptureConfiguration {
        @Bean GroupStatementCapture statementCapture() { return new GroupStatementCapture(); }
        @Bean ExecuteListenerProvider statementCaptureProvider(GroupStatementCapture capture) {
            return new DefaultExecuteListenerProvider(capture);
        }
    }
}
