package de.hsh.favs.sharewise.shared.infra.transactions.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import de.hsh.favs.sharewise.shared.infra.persistence.jpa.JpaAccess;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Real-commit JDBC/jOOQ/JPA transactions and failure handling against isolated PostgreSQL. */
@org.junit.jupiter.api.Tag("e2e")
class RelationalTransactionE2E extends E2ETestBase {

    OperationDispatcher dispatcher;
    JdbcTemplate jdbc;
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetRows() {
        startWithSchema("create table groups.tx_joint_probe (id integer primary key, label varchar(255) not null)",
            ProductionEntityScanConfiguration.class, Fixtures.class);
        dispatcher = context().getBean(OperationDispatcher.class);
        jdbc = context().getBean(JdbcTemplate.class);
        transactionManager = context().getBean(PlatformTransactionManager.class);
    }

    @Test
    void jpaFlushBecomesVisibleToJooqAndJooqMutationNeedsJpaRefresh() {
        dispatcher.dispatch(Probe.class, probe -> {
            probe.transactions().execute(() -> {
                EntityManager entityManager = probe.jpa().entityManager();
                Row row = new Row(1, "created by JPA");
                entityManager.persist(row);
                entityManager.flush();

                DSLContext db = probe.jooq().dsl();
                assertEquals("created by JPA", db.fetchValue(
                    "select label from groups.tx_joint_probe where id = ?", 1));
                assertEquals("created by JPA", probe.jdbc().queryForObject(
                    "select label from groups.tx_joint_probe where id = ?", String.class, 1));
                assertEquals(1, db.execute(
                    "update groups.tx_joint_probe set label = ? where id = ?", "updated by jOOQ", 1));

                // The first-level JPA cache does not magically observe a direct SQL update.
                assertEquals("created by JPA", row.label);
                assertEquals("updated by jOOQ", probe.jdbc().queryForObject(
                    "select label from groups.tx_joint_probe where id = ?", String.class, 1));
                entityManager.refresh(row);
                assertEquals("updated by jOOQ", row.label);
                return TransactionOutcome.commit(null);
            });
            return null;
        });
        assertEquals("updated by jOOQ", jdbc.queryForObject(
            "select label from groups.tx_joint_probe where id = 1", String.class));
    }

    @Test
    void jdbcJooqAndJpaWritesCommitOrRollBackAsOnePhysicalUnit() {
        dispatcher.dispatch(Probe.class, probe -> {
            assertEquals("committed", probe.transactions().execute(() -> {
                EntityManager entityManager = probe.jpa().entityManager();
                entityManager.persist(new Row(10, "JPA"));
                entityManager.flush();
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (11, 'jOOQ')");
                probe.jdbc().update("insert into groups.tx_joint_probe (id, label) values (?, ?)", 16, "JDBC");
                return TransactionOutcome.commit("committed");
            }));
            assertEquals("rolled back", probe.transactions().execute(() -> {
                EntityManager entityManager = probe.jpa().entityManager();
                entityManager.persist(new Row(12, "rolled back JPA"));
                entityManager.flush();
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (13, 'rolled back jOOQ')");
                probe.jdbc().update("insert into groups.tx_joint_probe (id, label) values (?, ?)", 17, "rolled back JDBC");
                return TransactionOutcome.rollback("rolled back");
            }));
            assertEquals("abstained", probe.transactions().execute(() -> {
                EntityManager entityManager = probe.jpa().entityManager();
                entityManager.persist(new Row(14, "abstained JPA"));
                entityManager.flush();
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (15, 'abstained jOOQ')");
                probe.jdbc().update("insert into groups.tx_joint_probe (id, label) values (?, ?)", 18, "abstained JDBC");
                return TransactionOutcome.abstain("abstained");
            }));
            return null;
        });
        assertEquals(3, countRows());
        assertTrue(exists(10));
        assertTrue(exists(11));
        assertTrue(exists(16));
        for (int absent : new int[]{12, 13, 14, 15, 17, 18}) {
            assertFalse(exists(absent));
        }
    }

    @Test
    void resultConveniencesPersistOnlySuccessfulWrites() {
        dispatcher.dispatch(Probe.class, probe -> {
            Transactions tx = probe.transactions();
            assertEquals(Result.ok("written"), tx.executeWrite(() -> {
                probe.jdbc().update("insert into groups.tx_joint_probe values (?, ?)", 40, "written");
                return Result.ok("written");
            }));
            assertEquals(Result.err("rejected"), tx.executeWrite(() -> {
                probe.jdbc().update("insert into groups.tx_joint_probe values (?, ?)", 41, "rejected");
                return Result.err("rejected");
            }));
            assertEquals(Result.ok("read"), tx.executeRead(() -> {
                probe.jdbc().update("insert into groups.tx_joint_probe values (?, ?)", 42, "abstained");
                return Result.ok("read");
            }));
            assertEquals(Result.err("read rejected"), tx.executeRead(() -> {
                probe.jdbc().update("insert into groups.tx_joint_probe values (?, ?)", 43, "rejected");
                return Result.err("read rejected");
            }));
            return null;
        });
        assertTrue(exists(40));
        assertFalse(exists(41));
        assertFalse(exists(42));
        assertFalse(exists(43));
    }

    @Test
    void independentConnectionDoesNotSeeUncommittedJdbcJooqOrJpaWrites() {
        dispatcher.dispatch(Probe.class, probe -> {
            probe.transactions().execute(() -> {
                probe.jpa().entityManager().persist(new Row(20, "not committed"));
                probe.jpa().entityManager().flush();
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (21, 'also pending')");
                probe.jdbc().update("insert into groups.tx_joint_probe (id, label) values (?, ?)",
                    22, "pending JDBC");
                Integer jdbcPid = probe.jdbc().queryForObject("select pg_backend_pid()", Integer.class);
                Integer jooqPid = probe.jooq().dsl().fetchOne("select pg_backend_pid()")
                    .get(0, Integer.class);
                Number jpaPid = (Number) probe.jpa().entityManager()
                    .createNativeQuery("select pg_backend_pid()").getSingleResult();
                assertEquals(jdbcPid, jooqPid);
                assertEquals(jdbcPid.intValue(), jpaPid.intValue());
                assertEquals(3, probe.jdbc().queryForObject(
                    "select count(*) from groups.tx_joint_probe", Integer.class));
                assertEquals(0, countFromIndependentConnection());
                return TransactionOutcome.commit(null);
            });
            assertEquals(3, countFromIndependentConnection());
            return null;
        });
    }

    @Test
    void expectedBusinessFailureMayCommitAnIntentionalSideEffect() {
        record Denied(String reason) { }
        Result<String, Denied> rejected = Result.err(new Denied("policy rejected"));
        Result<String, Denied> result = dispatcher.dispatch(Probe.class,
            probe -> probe.transactions().execute(() -> {
                probe.jooq().dsl().execute(
                    "insert into groups.tx_joint_probe (id, label) values (30, 'denied attempt')");
                return TransactionOutcome.commit(rejected);
            }));
        assertSame(rejected, result);
        assertTrue(result.isFailure());
        assertTrue(exists(30));
    }

    @Test
    void rollbackOnlyVetoPreventsMixedAdapterCommitAndNextSegmentIsHealthy() {
        dispatcher.dispatch(Probe.class, probe -> {
            assertThrows(IllegalStateException.class, () -> probe.transactions().execute(() -> {
                probe.jpa().entityManager().persist(new Row(40, "JPA"));
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (41, 'jOOQ')");
                probe.transactions().markRollbackOnly();
                assertTrue(probe.transactions().isRollbackOnly());
                return TransactionOutcome.commit("should not succeed");
            }));
            probe.transactions().execute(() -> {
                assertFalse(probe.transactions().isRollbackOnly());
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (42, 'fresh')");
                return TransactionOutcome.commit(null);
            });
            return null;
        });
        assertFalse(exists(40));
        assertFalse(exists(41));
        assertTrue(exists(42));
    }

    @Test
    void callbackFailureRollsBackBothAdaptersAndManagerRemainsUsable() {
        IllegalArgumentException expected = new IllegalArgumentException("application failure");
        dispatcher.dispatch(Probe.class, probe -> {
            IllegalArgumentException actual = assertThrows(IllegalArgumentException.class,
                () -> probe.transactions().execute(() -> {
                    probe.jpa().entityManager().persist(new Row(50, "JPA"));
                    probe.jpa().entityManager().flush();
                    probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (51, 'jOOQ')");
                    throw expected;
                }));
            assertSame(expected, actual);
            probe.transactions().execute(() -> {
                probe.jpa().entityManager().persist(new Row(52, "recovered"));
                return TransactionOutcome.commit(null);
            });
            return null;
        });
        assertFalse(exists(50));
        assertFalse(exists(51));
        assertTrue(exists(52));
    }

    @Test
    void afterCommitFailurePropagatesEvenThoughRowsAreDurable() {
        dispatcher.dispatch(Probe.class, probe -> {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> probe.transactions().execute(() -> {
                    probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (60, 'committed')");
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            throw new IllegalStateException("afterCommit listener failed");
                        }
                    });
                    return TransactionOutcome.commit(null);
                }));
            assertEquals("afterCommit listener failed", failure.getMessage());
            // Spring's cleanup runs after completion callbacks; reuse cannot be confirmed.
            assertThrows(IllegalStateException.class, () -> probe.transactions().execute(
                () -> TransactionOutcome.commit("must not reuse")));
            return null;
        });
        assertTrue(exists(60));
        assertFalse(exists(61));
    }

    @Test
    void translatedDatabaseErrorMustExplicitlyPoisonItsSegment() {
        dispatcher.dispatch(Probe.class, probe -> {
            assertThrows(IllegalStateException.class, () -> probe.transactions().execute(() -> {
                DSLContext db = probe.jooq().dsl();
                db.execute("insert into groups.tx_joint_probe (id, label) values (70, 'first')");
                try {
                    db.execute("insert into groups.tx_joint_probe (id, label) values (70, 'duplicate')");
                    throw new AssertionError("Expected a unique-key constraint failure");
                } catch (DuplicateKeyException expectedConstraint) {
                    // PostgreSQL marks the whole physical transaction as aborted (SQLSTATE 25P02).
                    // Translating the original constraint exception cannot make later SQL safe.
                    DataAccessException aborted = assertThrows(DataAccessException.class,
                        () -> probe.jdbc().queryForObject("select 1", Integer.class));
                    assertEquals("25P02", sqlState(aborted));
                    probe.transactions().markRollbackOnly();
                }
                return TransactionOutcome.commit("translated failure");
            }));
            assertEquals("DUPLICATE", probe.transactions().execute(() -> {
                DSLContext db = probe.jooq().dsl();
                db.execute("insert into groups.tx_joint_probe (id, label) values (71, 'first')");
                try {
                    db.execute("insert into groups.tx_joint_probe (id, label) values (71, 'duplicate')");
                    throw new AssertionError("Expected a unique-key constraint failure");
                } catch (DuplicateKeyException expectedConstraint) {
                    probe.transactions().markRollbackOnly();
                    return TransactionOutcome.rollback("DUPLICATE");
                }
            }));
            return null;
        });
        assertFalse(exists(70));
        assertFalse(exists(71));
    }

    @Test
    void nestedLogicalSegmentIsRejectedWithoutStartingItsCallback() {
        dispatcher.dispatch(Probe.class, probe -> {
            probe.transactions().execute(() -> {
                probe.jooq().dsl().execute(
                    "insert into groups.tx_joint_probe (id, label) values (83, 'outer')");
                assertThrows(IllegalStateException.class, () -> probe.transactions().execute(() -> {
                    probe.jdbc().update(
                        "insert into groups.tx_joint_probe (id, label) values (84, 'nested')");
                    return TransactionOutcome.commit(null);
                }));
                return TransactionOutcome.rollback(null);
            });
            return null;
        });
        assertFalse(exists(83));
        assertFalse(exists(84));
    }

    @Test
    void anUnrelatedActiveSpringTransactionCannotOwnTheOperationCommit() {
        TransactionTemplate ambient = new TransactionTemplate(transactionManager);
        ambient.execute(status -> {
            dispatcher.dispatch(Probe.class, probe -> {
                assertThrows(IllegalStateException.class, () -> probe.transactions().execute(() -> {
                    probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (80, 'must not execute')");
                    return TransactionOutcome.commit(null);
                }));
                return null;
            });
            return null;
        });
        assertFalse(exists(80));
    }

    @Test
    void requiresNewCannotUseResourcesBelongingToSuspendedSegment() {
        assertSuspendedSegmentRejectsPersistence(TransactionDefinition.PROPAGATION_REQUIRES_NEW, 81);
    }

    @Test
    void notSupportedCannotUseResourcesBelongingToSuspendedSegment() {
        assertSuspendedSegmentRejectsPersistence(TransactionDefinition.PROPAGATION_NOT_SUPPORTED, 82);
    }

    private void assertSuspendedSegmentRejectsPersistence(int propagation, int rowId) {
        dispatcher.dispatch(Probe.class, probe -> {
            probe.transactions().execute(() -> {
                DSLContext db = probe.jooq().dsl();
                EntityManager entityManager = probe.jpa().entityManager();
                db.execute("insert into groups.tx_joint_probe (id, label) values (?, ?)", rowId, "outer");

                TransactionTemplate nested = new TransactionTemplate(transactionManager);
                nested.setPropagationBehavior(propagation);
                nested.execute(status -> {
                    assertThrows(IllegalStateException.class, probe.transactions()::isRollbackOnly);
                    assertThrows(IllegalStateException.class, probe.transactions()::markRollbackOnly);
                    assertThrows(IllegalStateException.class, () -> probe.jooq().dsl());
                    assertThrows(IllegalStateException.class, () -> probe.jpa().entityManager());
                    assertGuardedResourceRejected(() -> db.execute(
                        "insert into groups.tx_joint_probe (id, label) values (?, ?)", rowId + 1000, "escaped"));
                    assertGuardedResourceRejected(() -> entityManager.find(Row.class, rowId));
                    return null;
                });

                // The original transaction has resumed: previously acquired handles
                // are valid again only while their own segment remains active.
                assertEquals("outer", db.fetchValue(
                    "select label from groups.tx_joint_probe where id = ?", rowId));
                assertEquals("outer", entityManager.find(Row.class, rowId).label);
                return TransactionOutcome.rollback(null);
            });
            return null;
        });
        assertFalse(exists(rowId));
        assertFalse(exists(rowId + 1000));
    }

    private static void assertGuardedResourceRejected(Runnable operation) {
        RuntimeException failure = assertThrows(RuntimeException.class, operation::run);
        Throwable cause = failure;
        while (cause != null && !(cause instanceof IllegalStateException)) {
            cause = cause.getCause();
        }
        assertTrue(cause instanceof IllegalStateException,
            "Expected transaction-segment rejection, got " + failure);
    }

    @Test
    void commitTimeJpaConstraintFailureMustNotReportSuccessOrPermitReuse() {
        dispatcher.dispatch(Probe.class, probe -> {
            assertThrows(RuntimeException.class, () -> probe.transactions().execute(() -> {
                probe.jooq().dsl().execute("insert into groups.tx_joint_probe (id, label) values (90, 'jOOQ')");
                // Hibernate normally writes this entity on flush during commit.
                probe.jpa().entityManager().persist(new Row(90, "JPA duplicate"));
                return TransactionOutcome.commit(null);
            }));
            assertThrows(IllegalStateException.class, () -> probe.transactions().execute(
                () -> TransactionOutcome.commit(null)));
            return null;
        });
        assertFalse(exists(90));
    }

    @Test
    void concurrentProductionDispatchesOwnIndependentPhysicalTransactions() throws Exception {
        CountDownLatch bothPending = new CountDownLatch(2);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ConcurrentResult> first = workers.submit(
                () -> concurrentDispatch(100, bothPending, releaseCommit));
            Future<ConcurrentResult> second = workers.submit(
                () -> concurrentDispatch(110, bothPending, releaseCommit));
            try {
                assertTrue(bothPending.await(30, TimeUnit.SECONDS),
                    "Both independent physical transactions must reach the pre-commit barrier");
                assertEquals(0, countFromIndependentConnection(),
                    "An independent PostgreSQL session must not see either uncommitted operation");
            } finally {
                releaseCommit.countDown();
            }

            ConcurrentResult firstResult = first.get(30, TimeUnit.SECONDS);
            ConcurrentResult secondResult = second.get(30, TimeUnit.SECONDS);
            assertNotSame(firstResult.transactions(), secondResult.transactions());
            assertNotEquals(firstResult.backendPid(), secondResult.backendPid(),
                "Concurrent segments must use different PostgreSQL sessions");
        }
        assertEquals(6, countFromIndependentConnection());
        for (int id : new int[]{100, 101, 102, 110, 111, 112}) {
            assertTrue(exists(id));
        }
    }

    private ConcurrentResult concurrentDispatch(int firstId, CountDownLatch bothPending,
            CountDownLatch releaseCommit) {
        return dispatcher.dispatch(Probe.class, probe -> probe.transactions().execute(() -> {
            probe.jpa().entityManager().persist(new Row(firstId, "JPA"));
            probe.jpa().entityManager().flush();
            probe.jooq().dsl().execute(
                "insert into groups.tx_joint_probe (id, label) values (?, ?)", firstId + 1, "jOOQ");
            probe.jdbc().update(
                "insert into groups.tx_joint_probe (id, label) values (?, ?)", firstId + 2, "JDBC");
            Integer pid = probe.jdbc().queryForObject("select pg_backend_pid()", Integer.class);
            bothPending.countDown();
            try {
                if (!releaseCommit.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to complete concurrent segment");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting to complete segment", failure);
            }
            return TransactionOutcome.commit(new ConcurrentResult(pid, probe.transactions()));
        }));
    }

    private record ConcurrentResult(int backendPid, Transactions transactions) { }

    private static String sqlState(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        throw new AssertionError("Expected a PostgreSQL JDBC cause", failure);
    }

    private int countRows() {
        return jdbc.queryForObject("select count(*) from groups.tx_joint_probe", Integer.class);
    }

    private boolean exists(int id) {
        return jdbc.queryForObject("select count(*) from groups.tx_joint_probe where id = ?", Integer.class, id) == 1;
    }

    private int countFromIndependentConnection() {
        try (Connection connection = fixture().connectAsApplication();
             PreparedStatement statement = connection.prepareStatement("select count(*) from groups.tx_joint_probe");
             ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        } catch (SQLException failure) {
            throw new AssertionError("Cannot inspect independent PostgreSQL connection", failure);
        }
    }

    record Probe(Transactions transactions, JooqAccess jooq, JpaAccess jpa, JdbcTemplate jdbc) { }

    @Entity(name = "JointProbeRow")
    @Table(name = "tx_joint_probe", schema = "groups")
    public static class Row {
        @Id
        private Integer id;
        @Column(nullable = false)
        private String label;

        protected Row() { }

        Row(int id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @org.springframework.boot.persistence.autoconfigure.EntityScan(
        basePackages = "de.hsh.favs.sharewise.shared.infra.transactions.internal")
    static class Fixtures {
        @Bean @Scope("operation")
        Probe probe(Transactions transactions, JooqAccess jooq, JpaAccess jpa, JdbcTemplate jdbc) {
            return new Probe(transactions, jooq, jpa, jdbc);
        }
    }
}
