package com.li.lipicturecloud.model.dto.document;

import com.li.lipicturecloud.common.PageRequest;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DocumentQueryRequest extends PageRequest {
    private Long spaceId;
}
