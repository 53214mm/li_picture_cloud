package com.li.lipicturecloud.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.li.lipicturecloud.model.entity.AssetSegmentEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

public interface AssetSegmentMapper extends BaseMapper<AssetSegmentEntity> {

    record ReadyPageCount(long documentId, int readyPages) {}

    @Select("""
            <script>
            SELECT a.documentId, COUNT(s.id) AS readyPages
            FROM asset a LEFT JOIN asset_segment s ON s.assetId = a.id
            WHERE a.kind = 'PDF' AND a.status = 'READY' AND a.documentId IN
            <foreach item="id" collection="ids" open="(" close=")" separator=",">#{id}</foreach>
            GROUP BY a.documentId
            </script>
            """)
    List<ReadyPageCount> countReadyPages(@Param("ids") Collection<Long> documentIds);

    @Select("""
            <script>
            SELECT s.id FROM asset_segment s JOIN asset a ON a.id = s.assetId
            WHERE a.status = 'READY' AND s.id IN
            <foreach item="id" collection="ids" open="(" close=")" separator=",">#{id}</foreach>
            </script>
            """)
    List<Long> readyIds(@Param("ids") Collection<Long> ids);

    @Select("""
            SELECT s.id FROM asset_segment s JOIN asset a ON a.id = s.assetId
            WHERE a.origin = 'DEVICE' AND a.status = 'READY' AND s.id > #{afterId}
            ORDER BY s.id LIMIT #{limit}
            """)
    List<Long> readyDeviceSegmentIdsAfter(@Param("afterId") long afterId, @Param("limit") int limit);
}
