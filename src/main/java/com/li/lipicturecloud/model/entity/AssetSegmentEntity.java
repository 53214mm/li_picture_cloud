package com.li.lipicturecloud.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("asset_segment")
public class AssetSegmentEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long assetId;
    private Integer pageNo;
    private String ocrText;
    private String app;
    private String visual;
    private String summary;
    private String keywords;
    private String model;
    private String promptVersion;
    private Date createTime;
}
