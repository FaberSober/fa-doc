package com.faber.api.dm.doc.rest;

import com.faber.api.dm.doc.biz.DocSearchBiz;
import com.faber.api.dm.doc.vo.req.DocSearchReqVo;
import com.faber.api.dm.doc.vo.ret.DocSearchRetVo;
import com.faber.core.annotation.FaLogBiz;
import com.faber.core.annotation.FaLogOpr;
import com.faber.core.annotation.LogNoRet;
import com.faber.core.config.annotation.IgnoreUserToken;
import com.faber.core.enums.LogCrudEnum;
import com.faber.core.vo.msg.TableRet;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@FaLogBiz("DOC-文档")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/dm/doc/doc")
public class DocSearchController {
    private final DocSearchBiz searchBiz;

    @PostMapping("/search")
    @FaLogOpr(value = "全文搜索", crud = LogCrudEnum.R)
    @LogNoRet
    public TableRet<DocSearchRetVo> search(@Valid @RequestBody DocSearchReqVo query) {
        return searchBiz.search(query);
    }

    @IgnoreUserToken
    @PostMapping("/outSearch/{shareCode}")
    @FaLogOpr(value = "公开文档内搜索", crud = LogCrudEnum.R)
    @LogNoRet
    public TableRet<DocSearchRetVo> outSearch(@PathVariable String shareCode, @Valid @RequestBody DocSearchReqVo query) {
        return searchBiz.outSearch(shareCode, query);
    }
}
