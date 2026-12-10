package com.li.lipicturecloud.service.impl;

import com.github.benmanes.caffeine.cache.Cache;
import com.li.lipicturecloud.infrastructure.cache.PictureListCache;
import com.li.lipicturecloud.controller.PictureController;
import com.li.lipicturecloud.model.dto.picture.PictureQueryRequest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.manager.upload.FilePictureUpload;
import com.li.lipicturecloud.model.dto.file.UploadPictureResult;
import com.li.lipicturecloud.model.dto.picture.PictureUploadRequest;
import com.li.lipicturecloud.model.entity.*;
import com.li.lipicturecloud.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:recall_hook;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER")
@ActiveProfiles("test")
@Sql("classpath:e2e-schema.sql")
@Transactional
class PictureServiceRecallHookTest {
    @Autowired PictureController controller;
    @Autowired PictureListCache listCache;
    @MockitoBean StringRedisTemplate redis;
    @Autowired PictureService pictures;
    @Autowired SpaceService spaces;
    @MockitoBean FilePictureUpload files;
    @MockitoBean RecallAssets hooks;
    @MockitoBean SpaceAuthorizationAccessService authorization;
    final User user=new User();
    long space;

    @BeforeEach void setup() {
        user.setId(71L); user.setUserRole("user");
        space=createSpace();
        var r=new UploadPictureResult(); r.setPicWidth(16); r.setPicHeight(9); r.setPicSize(9L);
        r.setPicName("测试图");r.setUrl("https://cos.test/a.webp");r.setOriginalUrl("https://cos.test/a.png");
        when(files.uploadPicture(any(),anyString())).thenReturn(r);
    }

    long createSpace() {
        var s=new Space(); s.setUserId(71L);s.setSpaceName("测试");s.setMaxCount(20L);
        s.setMaxSize(10000L); s.setTotalSize(0L);s.setTotalCount(0L);spaces.save(s);return s.getId();
    }

    long upload(Long id) {
        var req=new PictureUploadRequest(); req.setSpaceId(space);req.setId(id);
        return pictures.uploadPicture(new Object(),req,user).getId();
    }

    @Test void uploadAndReplacementUseSameIdWithCorrectDimensions() {
        long id=upload(null);
        verify(hooks).pictureStored(eq(id),eq(space),eq(71L),any(),eq(16),eq(9),eq(false));
        assertThat(upload(id)).isEqualTo(id);
        verify(hooks).pictureStored(eq(id),eq(space),eq(71L),any(),eq(16),eq(9),eq(true));
    }

    @Test void deleteMarksSourceForCleanup() {
        long id=upload(null);pictures.deletePicture(id,user);verify(hooks).pictureRemoved(id);
    }

    @Test void copyRegistersNewAssetInDestination() {
        long id=upload(null), other=createSpace();
        long copied=pictures.copyPictureToSpace(id,other,user).getId();
        assertThat(copied).isNotEqualTo(id);
        verify(hooks).pictureStored(eq(copied),eq(other),eq(71L),any(),eq(16),eq(9),eq(false));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("unchecked")
    void warmSpaceListReflectsTheWorkersLatestStatus(boolean redisHit) {
        long id = upload(null);
        var query = new PictureQueryRequest();
        query.setSpaceId(space);
        var payload = new AtomicReference<String>();
        ValueOperations<String,String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(call -> payload.get());
        when(values.get("lipicturecloud:listPictureVOByPage:version")).thenReturn("1");
        doAnswer(call -> { payload.set(call.getArgument(1)); return null; })
                .when(values).set(anyString(), anyString(), anyLong(), eq(TimeUnit.SECONDS));
        when(hooks.statusByPictureIds(List.of(id))).thenReturn(Map.of(id,"FAILED"));
        assertThat(controller.listPictureVOByPageWithCache(query,null).getData()
                .getRecords().getFirst().getRecallStatus()).isEqualTo("FAILED");
        assertThat(payload.get()).isNotNull();
        if (redisHit) {
            ((Cache<?,?>) ReflectionTestUtils.getField(listCache, "localCache")).invalidateAll();
        }
        when(hooks.statusByPictureIds(List.of(id))).thenReturn(Map.of(id,"READY"));
        assertThat(controller.listPictureVOByPageWithCache(query,null).getData()
                .getRecords().getFirst().getRecallStatus()).isEqualTo("READY");
    }

    @Test void pageLoadsStatusesInOneBatch() {
        long id=upload(null);
        var page=new Page<Picture>(1,10,1);page.setRecords(List.of(pictures.getById(id)));
        when(hooks.statusByPictureIds(List.of(id))).thenReturn(Map.of(id,"READY"));
        assertThat(pictures.getPictureVOPage(page,null).getRecords().getFirst().getRecallStatus()).isEqualTo("READY");
    }
}
