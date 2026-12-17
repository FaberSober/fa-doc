package com.faber.api.dm.doc.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.faber.api.dm.doc.entity.Doc;
import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.api.dm.doc.vo.req.DocSearchReqVo;
import com.faber.api.dm.doc.vo.ret.DocSearchRetVo;
import com.faber.core.config.mybatis.base.FaBaseMapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * DOC-文档章节详情
 * 
 * @author xu.pengfei
 * @email faberxu@gmail.com
 * @date 2023-06-30 16:44:58
 */
public interface DocChapterDetailMapper extends FaBaseMapper<DocChapterDetail> {

    boolean hasSearchColumn();

    List<DocChapterDetail> pendingText(@Param("afterId") int afterId);

    int fillText(@Param("id") Integer id, @Param("text") String text);

    Page<Doc> catalogDocs(Page<Doc> page, @Param("docIds") List<Integer> docIds,
                          @Param("patterns") List<String> patterns);

    Page<DocSearchRetVo> catalogChapters(Page<DocSearchRetVo> page, @Param("docIds") List<Integer> docIds,
                                         @Param("patterns") List<String> patterns, @Param("scope") String scope);

    Page<DocSearchRetVo> search(Page<DocSearchRetVo> page, @Param("q") DocSearchReqVo query,
                                @Param("docIds") List<Integer> docIds, @Param("patterns") List<String> patterns,
                                @Param("phrase") String phrase);
}
