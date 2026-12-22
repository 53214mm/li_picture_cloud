package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.config.KeepProperties;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.AssetStatus;
import com.li.lipicturecloud.infrastructure.persistence.keep.*;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.mapper.KeepOpMapper;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.dto.picture.*;
import com.li.lipicturecloud.model.entity.User;
import com.li.lipicturecloud.model.enums.PictureReviewStatusEnum;
import com.li.lipicturecloud.service.UserService;
import com.li.lipicturecloud.service.impl.PictureServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Both sets of callbacks use the same asset and keep tables. Only the enabled reader touches the index. */
abstract class KeepReplacementFixture extends KeepImageFixture {
    @Autowired KeepOpMapper ops;
    @Autowired PictureMapper pictureRows;
    final KeepIndex pg = new InMemoryKeepIndex();
    final float[] vector = {1, 0};
    DesktopContext who;
    LookupSearchFixture reads;
    KeepService writes;
    Cloud original;
    Keep old;
    String priorResult;
    String priorPlain;

    @BeforeEach void keepOriginalImage() {
        var caller = new DesktopCaller(devices);
        who = new DesktopContext(owner, devices.insert(owner, "test", "%064x".formatted(IdWorker.getId())).id());
        var cache = new LookupSearchFixture.Cache();
        var lookup = new KeepLookupService(rows, visible, caller, cache, pg, manager, clock,
                new KeepProperties(300, .55, 3, 50));
        reads = new LookupSearchFixture(assets, scopes, visibility, lookup, clock, manager, vector);
        writes = new KeepService(rows, assets, visible, caller, reads.sessions, cache,
                new MybatisKeepOps(ops, manager, clock, 300), queue, mock(KeepCleaner.class),
                input -> List.of(vector), pg, manager, clock);
        original = cloud();
        priorPlain = session(original.segment());
        choose(priorPlain);
        old = rows.find(owner, original.id()).orElseThrow();
        priorResult = search();
        assertThat(kept(priorResult)).containsExactly(original.id());
    }

    String session(long segment) {
        String id = UUID.randomUUID().toString();
        reads.sessions.save(new RecallSearch(id, owner, "original", clock.instant(), RecallSearch.View.ONE,
                List.of(original.id()), Map.of(), Map.of(original.id(), segment), 0));
        return id;
    }

    void choose(String session) {
        writes.keep(who, original.id(), session, NoteChange.of("purpose"), OptionalLong.empty());
    }
    String search() { return reads.service.createForDesktop(who, "purpose").searchId(); }
    List<Long> kept(String session) {
        return reads.service.getForDesktop(who, session, "one", 0).kept().stream().map(KeptItem::assetId).toList();
    }
    void replace(RecallAssets hooks) {
        hooks.pictureStored(original.picture(), space, owner, clock.instant(), 320, 200, true);
    }
    void assertReset() {
        var asset = assets.findByPictureId(original.picture()).orElseThrow();
        assertThat(asset.id()).isEqualTo(original.id());
        assertThat(asset.status()).isEqualTo(AssetStatus.PENDING);
        assertThat(asset.width()).isEqualTo(320);
        assertThat(asset.height()).isEqualTo(200);
        assertThat(assets.findSegment(original.id(), 1)).isEmpty();
        cleared(List.of(old));
    }
    void assertStale() {
        assertThatThrownBy(() -> choose(priorPlain)).isInstanceOfSatisfying(KeepApiException.class,
                failure -> assertThat(failure.getStatus()).isEqualTo(404));
        assertThat(kept(priorResult)).isEmpty();
        assertThat(kept(search())).isEmpty();
    }
    void assertOriginal() {
        unchanged(List.of(old));
        assertThat(assets.findSegment(original.id(), 1).orElseThrow().id()).isEqualTo(original.segment());
        assertThat(kept(priorResult)).containsExactly(original.id());
        assertThat(kept(search())).containsExactly(original.id());
    }
    KeepRow key(Keep k) { return new KeepRow(k.id(), k.rev()); }
    void drain() {
        try (var cleaner = new KeepCleaner(rows, queue, pg, manager, Clock.offset(clock, Duration.ofSeconds(5)))) {
            cleaner.runOnce();
        }
        assertThat(queued(old)).isZero();
        assertThat(pg.existing(List.of(key(old)))).isEmpty();
    }

    void editMetadata(RecallAssets hooks) {
        var callback = spy(hooks);
        var service = new PictureServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", pictureRows);
        ReflectionTestUtils.setField(service, "userService", mock(UserService.class));
        ReflectionTestUtils.setField(service, "authorizationAccessService", mock(SpaceAuthorizationAccessService.class));
        ReflectionTestUtils.setField(service, "recallAssets", callback);
        var user = new User();
        user.setId(owner);
        db.update("INSERT INTO picture(id,userId,spaceId,url,name) VALUES (?,?,?,'local-fixture','before')",
                original.picture(), owner, space);
        var edit = new PictureEditRequest();
        edit.setId(original.picture());
        edit.setName("after");
        edit.setTags(List.of("edited"));
        service.editPicture(edit, user);
        var review = new PictureReviewRequest();
        review.setId(original.picture());
        review.setReviewStatus(PictureReviewStatusEnum.PASS.getValue());
        service.doPictureReview(review, user);
        var updated = pictureRows.selectById(original.picture());
        assertThat(updated.getName()).isEqualTo("after");
        assertThat(updated.getTags()).contains("edited");
        assertThat(updated.getReviewStatus()).isEqualTo(review.getReviewStatus());
        verifyNoInteractions(callback);
        assertOriginal();
    }
}
