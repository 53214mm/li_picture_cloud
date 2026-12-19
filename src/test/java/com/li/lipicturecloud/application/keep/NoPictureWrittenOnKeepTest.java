package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.infrastructure.persistence.keep.*;
import com.li.lipicturecloud.mapper.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NoPictureWrittenOnKeepTest extends KeepDatabaseFixture {
    @Autowired AssetRepository assets;
    @Autowired KeepRepository rows;
    @Autowired DeviceRepository devices;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired KeepOpMapper mapper;
    @Autowired KeepCleanupQueue queue;

    @Test void deviceKeepAddsNoPicture() {
        var clock=Clock.systemUTC();
        long user=IdWorker.getId();
        var device=devices.insert(user,"demo",DeviceTokens.sha256Hex(UUID.randomUUID().toString()));
        var source=devices.createSource(device.id(),user,"fixture",1);
        db.update("INSERT INTO asset(id,kind,origin,ownerUserId,sourceId,capturedAt,status) VALUES(7,'IMAGE','DEVICE',?,?,CURRENT_TIMESTAMP,'READY')",
                user,source.id());
        db.update("INSERT INTO asset_segment(id,assetId,pageNo,model,promptVersion) VALUES(8,7,1,'m','v')");
        var visible=new KeepAssets(assets,u->new RecallScope(u,List.of()),new RecallVisibility(assets,null,null,devices::liveSources));
        var search=mock(RecallSearchStore.class);
        when(search.find("s")).thenReturn(Optional.of(new RecallSearch("s",user,"q",clock.instant(),RecallSearch.View.ONE,
                List.of(7L),Map.of(),Map.of(7L,8L),0)));
        var service=new KeepService(rows,assets,visible,new DesktopCaller(devices),search,mock(KeepHits.class),
                new MybatisKeepOps(mapper,manager,clock,300),queue,mock(KeepCleaner.class),texts -> List.of(new float[]{1}),
                new InMemoryKeepIndex(),manager,clock);
        var count=db.queryForObject("SELECT count(*) FROM picture",Long.class);
        service.keep(new DesktopContext(user,device.id()),7,"s",NoteChange.absent(),OptionalLong.empty());
        assertThat(rows.find(user,7)).isPresent();
        assertThat(db.queryForObject("SELECT count(*) FROM picture",Long.class)).isEqualTo(count);
        verifyNoInteractions(storage);
    }
}
