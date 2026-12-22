package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.recall.DisabledRecallAssets;
import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.domain.recall.AssetStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

class RecallSwitchOffTest extends KeepReplacementFixture {
    @Autowired RecallAssets off;
    @Autowired Optional<KeepCleaner> inactive;

    @BeforeEach void checkOffContext() {
        assertThat(off).isInstanceOf(DisabledRecallAssets.class);
        assertThat(inactive).isEmpty();
    }

    @Test void nothingChanged() {
        assertThat(off.statusByPictureIds(List.of(original.picture()))).isEmpty();
        assertOriginal();
    }

    @Test void replacedWhileOff() {
        var second = save(member, original.id());
        var copy = both(cloud().id());
        replace(off);
        assertReset();
        cleared(List.of(second));
        unchanged(copy);
        verifyNoInteractions(ordinary, worker);
        assertThat(pg.existing(List.of(key(old)))).containsExactly(key(old));
        assertStale();
        finish(original.id());
        assertStale();
        drain();
    }

    @Test void deletedWhileOff() {
        off.pictureRemoved(original.picture());
        assertDeleted();
    }

    @Test void spaceDeletedWhileOff() {
        var other = both(cloud().id());
        off.spaceRemoved(space);
        cleared(other);
        assertDeleted();
    }

    private void assertDeleted() {
        assertThat(assets.findById(original.id()).orElseThrow().status()).isEqualTo(AssetStatus.DELETING);
        cleared(List.of(old));
        verifyNoInteractions(ordinary, worker);
        assertStale();
        drain();
    }

    @Test void titleEditedWhileOff() { editMetadata(off); }

    @Test void replaceRolledBackWhileOff() {
        tx.executeWithoutResult(s -> {
            replace(off);
            assertReset();
            s.setRollbackOnly();
        });
        assertOriginal();
    }

    @Test void unregisteredPictureUntouched() {
        long id = IdWorker.getId();
        off.pictureStored(id, space, owner, clock.instant(), 80, 60, true);
        off.pictureStored(id, space, owner, clock.instant(), 80, 60, false);
        assertThat(assets.findByPictureId(id)).isEmpty();
        off.pictureStored(original.picture(), space, owner, clock.instant(), 40, 30, false);
        off.pictureStored(original.picture(), null, owner, clock.instant(), 40, 30, true);
        new DisabledRecallAssets().pictureRemoved(original.picture());
        assertOriginal();
    }
}
