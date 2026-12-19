package com.li.lipicturecloud.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("document")
public class Document {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long spaceId;
    private Long userId;
    private String name;
    private Long fileSize;
    private Integer pageCount;
    private String cosKey;
    private String format;
    private Date createTime;
    private Date updateTime;
}
