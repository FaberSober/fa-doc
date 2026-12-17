package com.faber.api.dm.doc.vo.ret;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.util.Date;

@Data
public class DocSearchRetVo {
    private Integer docId;
    private String docName;
    private Integer chapterId;
    private String chapterName;
    @JsonIgnore
    private Integer parentId;
    @JsonIgnore
    private Integer sort;
    private String path;
    private String summary;
    private Date updatedAt;
}
