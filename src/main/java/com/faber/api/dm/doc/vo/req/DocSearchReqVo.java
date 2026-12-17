package com.faber.api.dm.doc.vo.req;

import jakarta.validation.constraints.*;
import lombok.Data;

@Data
public class DocSearchReqVo {
    public enum Scope { ALL, DOC, CHAPTER, CONTENT }

    /** 指定时限定为已授权的单篇文档。 */
    @Positive
    private Integer docId;

    @NotBlank
    @Size(max = 200)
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
