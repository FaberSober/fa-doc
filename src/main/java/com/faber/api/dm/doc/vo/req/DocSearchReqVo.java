package com.faber.api.dm.doc.vo.req;

import jakarta.validation.constraints.*;
import lombok.Data;

@Data
public class DocSearchReqVo {
    public static final int MAX_KEYWORD_LENGTH = 200;

    public enum Scope { ALL, DOC, CHAPTER, CONTENT }

    /** 指定时限定为已授权的单篇文档。 */
    @Positive
    private Integer docId;

    @NotBlank
    @Size(max = MAX_KEYWORD_LENGTH)
    private String keyword;
    @NotNull
    private Scope scope = Scope.ALL;
    private boolean newest;
    @Min(1)
    private int current = 1;
    @Min(1)
    @Max(50)
    private int pageSize = 10;
}
