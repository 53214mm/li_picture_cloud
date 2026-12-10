package com.li.lipicturecloud.model.vo;

import com.li.lipicturecloud.model.entity.Document;
import lombok.Data;
import java.util.Date;

@Data
public class DocumentVO {
    private Long id;
    private Long spaceId;
    private String name;
    private Long fileSize;
    private Integer pageCount;
    private Date createTime;
    private String recallStatus;

    public static DocumentVO of(Document document, String status) {
        DocumentVO result = new DocumentVO();
        result.setId(document.getId());
        result.setSpaceId(document.getSpaceId());
        result.setName(document.getName());
        result.setFileSize(document.getFileSize());
        result.setPageCount(document.getPageCount());
        result.setCreateTime(document.getCreateTime());
        result.setRecallStatus(status);
        return result;
    }
}
