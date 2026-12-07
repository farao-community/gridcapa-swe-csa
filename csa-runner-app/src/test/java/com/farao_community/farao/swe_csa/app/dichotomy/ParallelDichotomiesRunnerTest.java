package com.farao_community.farao.swe_csa.app.dichotomy;

import com.farao_community.farao.swe_csa.api.exception.CsaInternalException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class ParallelDichotomiesRunnerTest {

    @Test
    void testRun() {
        String csaTaskId = "task1";
        CounterTradingValues counterTradingValues = mock(CounterTradingValues.class);
        Supplier<DichotomyStepResult> supplierPtEs = mock(Supplier.class);
        Supplier<DichotomyStepResult> supplierFrEs = mock(Supplier.class);
        DichotomyStepResult resultPtEs = mock(DichotomyStepResult.class);
        DichotomyStepResult resultFrEs = mock(DichotomyStepResult.class);
        when(supplierPtEs.get()).thenReturn(resultPtEs);
        when(supplierFrEs.get()).thenReturn(resultFrEs);

        ParallelDichotomiesRunner runner = new ParallelDichotomiesRunner();
        ParallelDichotomiesResult result = runner.run(csaTaskId, counterTradingValues, supplierPtEs, supplierFrEs);

        assertNotNull(result);
        assertEquals(resultPtEs, result.getPtEsResult());
        assertEquals(resultFrEs, result.getFrEsResult());
        assertEquals(counterTradingValues, result.getCounterTradingValues());
    }

    @Test
    void testFailingBorderDoesNotInterruptTheOtherStillRunningBorder() throws InterruptedException {
        String csaTaskId = "task1";
        CounterTradingValues counterTradingValues = mock(CounterTradingValues.class);

        CountDownLatch stillRunningBorderStarted = new CountDownLatch(1);
        CountDownLatch stillRunningBorderFinished = new CountDownLatch(1);
        AtomicBoolean stillRunningBorderInterrupted = new AtomicBoolean(false);

        Supplier<DichotomyStepResult> stillRunningBorderSupplier = () -> {
            stillRunningBorderStarted.countDown();
            try {
                // simulates a still-running synchronous AMQP RPC call awaiting its RAO server reply
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                stillRunningBorderInterrupted.set(true);
                Thread.currentThread().interrupt();
            } finally {
                stillRunningBorderFinished.countDown();
            }
            return mock(DichotomyStepResult.class);
        };

        Supplier<DichotomyStepResult> failingBorderSupplier = () -> {
            try {
                assertTrue(stillRunningBorderStarted.await(2, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("RAO failed for this border");
        };

        ParallelDichotomiesRunner runner = new ParallelDichotomiesRunner();

        assertThrows(CsaInternalException.class, () -> runner.run(csaTaskId, counterTradingValues, stillRunningBorderSupplier, failingBorderSupplier));

        assertTrue(stillRunningBorderFinished.await(3, TimeUnit.SECONDS), "the still-running border task never completed");
        assertFalse(stillRunningBorderInterrupted.get(), "the still-running border task was interrupted while awaiting its RAO result; " +
            "interrupting a thread blocked in a synchronous AMQP RPC call can corrupt the shared RabbitMQ client and break the next RAO request");
    }
}
