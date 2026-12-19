package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;

class KeepCleanerTest {
    final KeepRepository rows=mock(KeepRepository.class);
    final KeepCleanupQueue queue=mock(KeepCleanupQueue.class);
    final KeepIndex pg=mock(KeepIndex.class);
    final PlatformTransactionManager manager=mock(PlatformTransactionManager.class);
    final KeepRow old=new KeepRow(1,4), current=new KeepRow(2,5);
    final Clock clock=Clock.fixed(Instant.EPOCH,ZoneOffset.UTC);
    final KeepCleaner cleaner=new KeepCleaner(rows,queue,pg,manager,clock);

    @BeforeEach void setup() {
        when(manager.getTransaction(any())).thenAnswer(i->new SimpleTransactionStatus());
        when(queue.due(Instant.EPOCH,500)).thenReturn(List.of(old,current));
        when(rows.lockRev(1)).thenReturn(Optional.of(9L));
        when(rows.lockRev(2)).thenReturn(Optional.of(5L));
    }
    @AfterEach void close() {cleaner.close();}
    @Test void lockUntilRemovalAndKeepCurrent() {
        cleaner.runOnce();
        var order=inOrder(manager,rows,pg,queue);
        order.verify(rows).lockRev(1);
        order.verify(pg).remove(1,4);
        order.verify(queue).done(old);
        order.verify(manager).commit(any());
        order.verify(rows).lockRev(2);
        order.verify(queue).done(current);
        verify(pg,never()).remove(2,5);
    }
    @ParameterizedTest @CsvSource({"0,60","2,240","6,3600","90,3600"})
    void pgErrorStopsAndBacksOff(int attempts,long seconds) {
        when(pg.remove(1,4)).thenThrow(new IllegalStateException());
        when(queue.attempts(old)).thenReturn(attempts);
        cleaner.runOnce();
        verify(manager).rollback(any());
        verify(queue).retryLater(old,Instant.EPOCH.plusSeconds(seconds));
        verify(queue,never()).done(any());
        verify(rows,never()).lockRev(2);
    }
    @Test void stoppedWorkerIgnoresWake() { cleaner.close(); cleaner.wake(); }
}
