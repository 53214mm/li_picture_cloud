package com.li.lipicturecloud.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.li.lipicturecloud.model.entity.AssetEntity;
import org.apache.ibatis.annotations.Insert;

import java.time.Instant;

public interface AssetMapper extends BaseMapper<AssetEntity> {

    /** 首次插入和并发替换都先取得 pictureId 对应行的写锁。 */
    @Insert("""
            INSERT INTO asset (id, kind, origin, ownerUserId, spaceId, pictureId, capturedAt, status, nextAttemptAt)
            VALUES (#{id}, 'IMAGE', 'CLOUD', #{owner}, #{space}, #{picture}, #{captured}, 'PENDING', #{now})
            ON DUPLICATE KEY UPDATE id = id
            """)
    void ensureCloud(long id, long owner, long space, long picture, Instant captured, Instant now);

    @Insert("""
            INSERT INTO asset (id, kind, origin, ownerUserId, spaceId, documentId, fileName, capturedAt, status, nextAttemptAt)
            VALUES (#{id}, 'PDF', 'CLOUD', #{owner}, #{space}, #{document}, #{fileName}, #{captured}, 'PENDING', #{now})
            """)
    void insertDocument(long id, long owner, long space, long document, String fileName, Instant captured, Instant now);

    @Insert("""
            INSERT INTO asset (id, kind, origin, ownerUserId, spaceId, documentId, fileName, capturedAt, status, nextAttemptAt)
            VALUES (#{id}, 'TEXT', 'CLOUD', #{owner}, #{space}, #{document}, #{fileName}, #{captured}, 'PENDING', #{now})
            """)
    void insertTextDocument(long id, long owner, long space, long document, String fileName, Instant captured, Instant now);

    @org.apache.ibatis.annotations.Select("SELECT id FROM asset WHERE id=#{id} AND kind='IMAGE' AND status='READY' FOR UPDATE")
    @org.apache.ibatis.annotations.Options(useCache = false, flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    Long lockReadyImage(long id);
}
