package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.config.KeepProperties;
import com.li.lipicturecloud.domain.keep.KeepRow;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.li.lipicturecloud.application.keep.KeepOps.Outcome.*;

class KeepOpsTest extends KeepDatabaseFixture {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired KeepCleanupQueue queue;
    @Autowired KeepProperties props;
    @Autowired com.li.lipicturecloud.mapper.KeepOpMapper mapper;
    final Clock clock = mock(Clock.class);
    final Instant now = Instant.parse("2026-12-19T15:59:59Z");
    final long user = com.baomidou.mybatisplus.core.toolkit.IdWorker.getId();
    KeepOp op;
    KeepOps ops;
    @BeforeEach void setup() {
        when(clock.instant()).thenReturn(now);
        op = KeepOp.start(user,clock);
        ops = new MybatisKeepOps(mapper, tx.getTransactionManager(), clock, 1);
    }
    KeepOp another() { return new KeepOp(com.baomidou.mybatisplus.core.toolkit.IdWorker.getId(),user,op.day()); }
    @Test void zeroInsertedRowsMustFail() {
        var repository=new MybatisKeepRepository(mock(com.li.lipicturecloud.mapper.KeepMapper.class));
        var row=new com.li.lipicturecloud.domain.keep.Keep(1,user,2,"q",null,3,now);
        assertThatThrownBy(() -> repository.insert(row)).isInstanceOf(IllegalStateException.class);
    }
    void settle() { tx.executeWithoutResult(s -> ops.settle(op)); }
    @Test void defaultsAndNegativeLimit() {
        assertThat(props).isEqualTo(new KeepProperties(300,0.55,3,50));
        assertThatThrownBy(() -> new KeepProperties(-1,0.55,3,50)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void expiredHoldFreed() {
        ops.reserve(op);
        assertThatThrownBy(() -> ops.reserve(another())).hasMessage("RETRY_LATER");
        when(clock.instant()).thenReturn(now.plusSeconds(300));
        ops.reserve(another());
        assertThatThrownBy(this::settle).hasMessage("RETRY_LATER");
    }
    @Test void settleNeedsLiveHold() {
        assertThatThrownBy(this::settle).hasMessage("RETRY_LATER");
        assertThat(ops.outcome(op)).isEqualTo(UNKNOWN);
        ops.reserve(op);
        assertThat(ops.outcome(new KeepOp(op.id(),user+1,op.day()))).isEqualTo(UNKNOWN);
        assertThat(ops.outcome(new KeepOp(op.id(),user,op.day().plusDays(1)))).isEqualTo(UNKNOWN);
        ops.release(op);
        assertThat(ops.outcome(op)).isEqualTo(UNKNOWN);
    }
    @Test void settleTwiceFails() {
        ops.reserve(op); settle(); ops.release(op);
        assertThatThrownBy(this::settle).isInstanceOf(KeepApiException.class);
        assertThat(ops.outcome(op)).isEqualTo(COMMITTED);
        assertThatThrownBy(() -> ops.reserve(another())).hasMessage("KEEP_DAILY_LIMIT");
    }
    @Test void rollbackRestoresBoth() {
        ops.reserve(op);
        tx.executeWithoutResult(s -> {ops.settle(op); s.setRollbackOnly();});
        assertThat(ops.outcome(op)).isEqualTo(ROLLED_BACK);
        settle();
    }
    @Test void otherUserSeparate() {
        ops.reserve(op); settle();
        ops.reserve(KeepOp.start(user+1,clock));
    }
    @Test void nextDayResets() {
        ops.reserve(op);
        when(clock.instant()).thenReturn(now.plusSeconds(2));
        settle();
        assertThatThrownBy(() -> ops.reserve(another())).hasMessage("KEEP_DAILY_LIMIT");
        ops.reserve(KeepOp.start(user,clock));
    }
    @Test void zeroMeansUnlimited() {
        ops = new MybatisKeepOps(mapper,tx.getTransactionManager(),clock,0);
        ops.reserve(op); settle(); ops.reserve(another());
        assertThat(ops.outcome(op)).isEqualTo(COMMITTED);
    }
    @Test void tablesHoldNoText() {
        var cols=db.queryForList("SELECT LOWER(column_name) FROM information_schema.columns WHERE LOWER(table_name) IN ('keep_op','keep_quota_day')",String.class);
        assertThat(cols).containsOnly("id","userid","quotaday","status","expiresat","createtime","used").hasSize(9);
    }
    @Test void cleanupDurableAndIdempotent() {
        var row=new KeepRow(user,99);
        tx.executeWithoutResult(s -> {queue.add(List.of(row));s.setRollbackOnly();});
        assertThat(queue.due(now,500)).doesNotContain(row);
        tx.executeWithoutResult(s -> {queue.add(List.of(row,row));queue.add(List.of(row));});
        // nextAttemptAt stores whole seconds on both databases.
        Instant at=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusSeconds(60);
        assertThat(queue.due(at,500)).containsOnlyOnce(row);
        queue.retryLater(row,at.plusSeconds(60));
        assertThat(queue.due(at,500)).doesNotContain(row);
        assertThat(queue.due(at.plusSeconds(60),500)).contains(row);
        tx.executeWithoutResult(s -> queue.done(row));
        assertThat(queue.due(at.plusSeconds(60),500)).doesNotContain(row);
    }
}
