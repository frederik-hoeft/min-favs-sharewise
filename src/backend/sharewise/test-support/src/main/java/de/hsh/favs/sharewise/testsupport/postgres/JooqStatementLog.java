package de.hsh.favs.sharewise.testsupport.postgres;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.ExecuteListenerProvider;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Every jOOQ statement the application context executes, on any thread. Unlike the lexically scoped
 * {@link JooqStatementCapture}, it observes requests that a web server handles on its own threads, so
 * a test must own the context and account for background work in the schemas it inspects.
 */
public final class JooqStatementLog implements ExecuteListener {

    private final List<String> statements = new CopyOnWriteArrayList<>();

    public void clear() {
        statements.clear();
    }

    /** The lowercased statements since the last {@link #clear()} that name a table of the schema. */
    public List<String> statementsOn(String schema) {
        String qualifier = "\"" + schema.toLowerCase(Locale.ROOT) + "\".";
        return statements.stream().filter(sql -> sql.contains(qualifier)).toList();
    }

    @Override public void executeStart(ExecuteContext context) {
        statements.add(context.sql().strip().toLowerCase(Locale.ROOT));
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class LogConfiguration {
        @Bean JooqStatementLog statementLog() { return new JooqStatementLog(); }
        @Bean ExecuteListenerProvider statementLogProvider(JooqStatementLog log) {
            return new DefaultExecuteListenerProvider(log);
        }
    }
}
