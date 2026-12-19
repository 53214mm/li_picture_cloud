package com.li.lipicturecloud.model.vo;

import com.li.lipicturecloud.model.entity.Document;
import lombok.Data;
import java.util.Date;

@Data
public class DocumentVO {
    private Long id;
    private Long spaceId;
    private String name;
    private String format;
    private Long fileSize;
    private Integer pageCount;
    private Date createTime;
    private String recallStatus;
    private Integer readyPages;
    /** 整理失败时给用户看的原因；其他状态为 null（需求038 D-19）。 */
    private String failReason;

    public static DocumentVO of(Document document, String status, Integer readyPages, String failReason) {
        DocumentVO result = of(document, status, readyPages);
        result.setFailReason(failReason);
        return result;
    }

    public static DocumentVO of(Document document, String status, Integer readyPages) {
        DocumentVO result = new DocumentVO();
        result.setId(document.getId());
        result.setSpaceId(document.getSpaceId());
        result.setName(document.getName());
        result.setFormat(document.getFormat() == null ? "PDF" : document.getFormat());
        result.setFileSize(document.getFileSize());
        result.setPageCount(document.getPageCount());
        result.setCreateTime(document.getCreateTime());
        result.setRecallStatus(status);
        result.setReadyPages(readyPages);
        return result;
    }
}
