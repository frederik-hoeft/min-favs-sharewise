package de.hsh.favs.sharewise.shared.infra.identifiers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.testsupport.execution.AdjustableClock;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class UuidV7GeneratorTests {

    private static final long MAX_TIMESTAMP = 0xFFFF_FFFF_FFFFL;

    @Test
    void encodesUnsignedTimestampVersionAndVariantIncludingBothBoundaries() {
        for (long millis : new long[] {0L, 0x0123_4567_89ABL, 0x8000_0000_0000L, MAX_TIMESTAMP}) {
            assertLayout(at(millis).generate(), millis);
        }
        assertTrue(at(0x0123_4567_89ABL).generate().toString().startsWith("01234567-89ab-7"));
    }

    @Test
    void rejectsUnrepresentableTimestampsAndNullClock() {
        assertThrows(IllegalStateException.class, () -> at(-1).generate());
        assertThrows(IllegalStateException.class, () -> at(MAX_TIMESTAMP + 1).generate());
        assertThrows(NullPointerException.class, () -> new UuidV7Generator(null));
    }

    @Test
    void readsClockOnEveryGenerationEvenWhenClockMovesBackwards() {
        AdjustableClock clock =
                new AdjustableClock(Instant.ofEpochMilli(42));
        UuidV7Generator generator = new UuidV7Generator(clock);
        assertLayout(generator.generate(), 42);
        clock.setInstant(Instant.ofEpochMilli(43));
        assertLayout(generator.generate(), 43);
        clock.setInstant(Instant.ofEpochMilli(41));
        assertLayout(generator.generate(), 41);
    }

    @Test
    void sharesOneGeneratorAcrossConcurrentCallersAtTheSameMillisecond() throws Exception {
        long millis = 0x0123_4567_89ABL;
        UuidV7Generator generator = at(millis);
        int workers = 4;
        int perWorker = 1024;
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<List<UUID>>> tasks = new ArrayList<>();
            for (int worker = 0; worker < workers; worker++) {
                tasks.add(executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    List<UUID> ids = new ArrayList<>(perWorker);
                    for (int index = 0; index < perWorker; index++) {
                        ids.add(generator.generate());
                    }
                    return ids;
                }));
            }
            start.countDown();
            Set<UUID> distinct = new HashSet<>();
            for (Future<List<UUID>> task : tasks) {
                for (UUID id : task.get(10, TimeUnit.SECONDS)) {
                    assertLayout(id, millis);
                    assertTrue(distinct.add(id), "Repeated UUID in sample");
                }
            }
            assertEquals(workers * perWorker, distinct.size());
        }
    }

    private static UuidV7Generator at(long millis) {
        return new UuidV7Generator(Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC));
    }

    private static void assertLayout(UUID id, long millis) {
        assertEquals(millis, id.getMostSignificantBits() >>> 16);
        assertEquals(7, id.version());
        assertEquals(2, id.variant());
    }
}
