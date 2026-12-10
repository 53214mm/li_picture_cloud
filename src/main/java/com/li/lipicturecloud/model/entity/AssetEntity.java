package com.li.lipicturecloud.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("asset")
public class AssetEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String kind;
    private String origin;
    private Long ownerUserId;
    private Long spaceId;
    private Long pictureId;
    private Long documentId;
    private Long sourceId;
    private String contentHash;
    private String fileName;
    private Date capturedAt;
    private Integer width;
    private Integer height;
    private String status;
    private String failCode;
    private Integer attempts;
    private Date nextAttemptAt;
    private Date leaseUntil;
    private String claimToken;
    private Date createTime;
    private Date updateTime;
}
