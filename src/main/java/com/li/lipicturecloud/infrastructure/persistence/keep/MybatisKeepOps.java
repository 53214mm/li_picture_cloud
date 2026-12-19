package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.mapper.KeepOpMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import static com.li.lipicturecloud.application.keep.KeepApiException.retry;

@Slf4j
public class MybatisKeepOps implements KeepOps {
    private final KeepOpMapper mapper;
    private final TransactionTemplate separate;
    private final TransactionTemplate required;
    private final Clock clock;
    private final int limit;

    public MybatisKeepOps(KeepOpMapper mapper, PlatformTransactionManager manager, Clock clock, int limit) {
        this.mapper=mapper;
        this.clock=clock;
        this.limit=limit;
        separate=new TransactionTemplate(manager);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        separate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        required=new TransactionTemplate(manager);
        required.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
    }

    private void checkLimit(int used) {
        if (limit > 0 && used >= limit) throw new KeepApiException(429,"KEEP_DAILY_LIMIT");
    }

    @Override public void reserve(KeepOp op) {
        separate.executeWithoutResult(s -> {
            mapper.ensure(op);
            int used=mapper.lockDay(op);
            var now=clock.instant();
            checkLimit(used);
            if (limit > 0 && mapper.live(op,now) >= limit-used) throw retry();
            if (mapper.hold(op,now,now.plusSeconds(300)) != 1) throw retry();
        });
    }

    @Override public void settle(KeepOp op) {
        required.executeWithoutResult(s -> {
            Integer used=mapper.lockDay(op);
            if (used == null || !"HELD".equals(mapper.lockOp(op))) throw retry();
            var now=clock.instant();
            checkLimit(used);
            if (mapper.increment(op)!=1 || mapper.finish(op,now)!=1) throw retry();
        });
    }

    @Override public Outcome outcome(KeepOp op) {
        try {
            return separate.execute(s -> switch (mapper.lockOp(op)) {
                case "DONE" -> Outcome.COMMITTED;
                case "HELD" -> Outcome.ROLLED_BACK;
                case null, default -> Outcome.UNKNOWN;
            });
        } catch (RuntimeException failure) {
            log.warn("keep_outcome_unknown exception={}",failure.getClass().getSimpleName());
            return Outcome.UNKNOWN;
        }
    }

    @Override public void release(KeepOp op) {
        try { separate.executeWithoutResult(s -> mapper.release(op)); }
        catch (RuntimeException failure) { log.warn("keep_release_failed exception={}",failure.getClass().getSimpleName()); }
    }
}
