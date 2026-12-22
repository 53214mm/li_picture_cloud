package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.*;
import java.time.*;
import java.util.*;

/** MySQL state for a bounded reconciliation pass. A missing cursor starts a scan, zero marks its end. */
public interface KeepRepairStore {
    enum Scan { STALE, MISSING }
    KeepRow END = new KeepRow(0,0);

    Map<Scan,KeepRow> cursors();
    void startNextRound();
    void advance(Scan scan, KeepRow cursor);
    Optional<Keep> current(Keep candidate);
    boolean orphan(Keep candidate);
    void expire(Instant before, LocalDate day);
}
