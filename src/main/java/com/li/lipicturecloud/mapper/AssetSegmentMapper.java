package com.li.lipicturecloud.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.li.lipicturecloud.model.entity.AssetSegmentEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

public interface AssetSegmentMapper extends BaseMapper<AssetSegmentEntity> {

    @Select("""
            <script>
            SELECT s.id FROM asset_segment s JOIN asset a ON a.id = s.assetId
            WHERE a.status = 'READY' AND s.id IN
            <foreach item="id" collection="ids" open="(" close=")" separator=",">#{id}</foreach>
            </script>
            """)
    List<Long> readyIds(@Param("ids") Collection<Long> ids);
}
