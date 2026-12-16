package com.li.lipicturecloud.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@TableName("asset_source")
public class AssetSourceEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private Long deviceId;
    private String folderPath;
    private Long activeKey;
    private Integer fileCountHint;
    private Instant updateTime;
    private String status;
    private Instant createTime;
    private Instant revokedAt;
}
