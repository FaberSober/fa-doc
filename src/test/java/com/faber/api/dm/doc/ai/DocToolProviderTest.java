package com.faber.api.dm.doc.ai;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.faber.api.ai.runtime.context.ToolResultTruncator;
import com.faber.api.ai.runtime.security.AgentSecurityContext;
import com.faber.api.ai.runtime.tool.AgentTool;
import com.faber.api.ai.runtime.tool.AgentToolRegistry;
import com.faber.api.ai.runtime.tool.AgentToolScope;
import com.faber.api.dm.doc.biz.DocAccessBiz;
import com.faber.api.dm.doc.biz.DocSearchBiz;
import com.faber.api.dm.doc.vo.ret.DocSearchRetVo;
import com.faber.api.dm.doc.biz.DocChapterBiz;
import com.faber.api.dm.doc.biz.DocChapterDetailBiz;
import com.faber.api.dm.doc.entity.Doc;
import com.faber.api.dm.doc.entity.DocChapter;
import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.core.context.BaseContextHandler;
import com.faber.core.exception.BuzzException;
import com.faber.core.exception.auth.UserNoPermissionException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocToolProviderTest {

    private ToolContext portalContext(String userId) {
        return new ToolContext(AgentSecurityContext.builder()
                .runId("run-doc-1")
                .agentId(3)
                .executionMode(AgentSecurityContext.MODE_PORTAL)
                .authenticated(true)
                .userId(userId)
                .userName("测试用户")
                .build()
                .toToolContextMap());
    }

    private ToolContext publicContext() {
        return new ToolContext(AgentSecurityContext.builder()
                .runId("run-pub")
                .agentId(3)
                .executionMode(AgentSecurityContext.MODE_PUBLIC)
                .authenticated(false)
                .userId("")
                .userName("游客")
                .build()
                .toToolContextMap());
    }

    @SuppressWarnings("unchecked")
    private DocToolProvider createProvider(DocSearchBiz searchBiz,
                                           DocChapterBiz chapterBiz,
                                           DocChapterDetailBiz detailBiz,
                                           DocAccessBiz accessBiz) {
        ObjectProvider<ToolResultTruncator> truncatorProvider = mock(ObjectProvider.class);
        when(truncatorProvider.getIfAvailable()).thenReturn(ToolResultTruncator.defaultInstance());
        return new DocToolProvider(searchBiz, chapterBiz, detailBiz, accessBiz, truncatorProvider);
    }

    @Test
    void registersCatalogToolsAndRejectsMissingOrAnonymousContext() {
        DocToolProvider provider = createProvider(
                mock(DocSearchBiz.class), mock(DocChapterBiz.class), mock(DocChapterDetailBiz.class), mock(DocAccessBiz.class)
        );
        AgentToolRegistry registry = new AgentToolRegistry(List.of(provider));
        assertEquals(2, registry.listCatalogMetadata().size());

        AgentToolScope scope = AgentToolScope.builder()
                .agentId(3)
                .autonomousConfig(Map.of("enabledBuiltinTools", List.of(
                        DocToolProvider.TOOL_DOC_SEARCH,
                        DocToolProvider.TOOL_DOC_READ_CHAPTER
                )))
                .build();
        List<AgentTool> tools = provider.listTools(scope);
        assertEquals(2, tools.size());

        for (AgentTool tool : tools) {
            assertThrows(BuzzException.class, () -> tool.toToolCallback().call("{}"));
            assertThrows(BuzzException.class, () -> tool.toToolCallback().call("{}", publicContext()));
        }
    }

    @Test
    void searchPreservesIndependentTotalsLimitsAndChapterIds() {
        var search = mock(DocSearchBiz.class);
        var provider = createProvider(search, mock(DocChapterBiz.class), mock(DocChapterDetailBiz.class), mock(DocAccessBiz.class));
        var scope = AgentToolScope.builder().agentId(3)
                .autonomousConfig(Map.of("enabledBuiltinTools", List.of(DocToolProvider.TOOL_DOC_SEARCH))).build();
        var tool = provider.listTools(scope).get(0).toToolCallback();

        String oversized = JSONUtil.toJsonStr(Map.of("keyword", "词".repeat(201)));
        assertThrows(BuzzException.class, () -> tool.call(oversized, portalContext("u-allowed")));

        var doc = new Doc();
        doc.setId(101);
        doc.setName("研发规范手册");
        var hit = new DocSearchRetVo();
        hit.setChapterId(1001);
        hit.setDocId(101);
        hit.setDocName(doc.getName());
        hit.setChapterName("第一章");
        hit.setParentId(0);
        hit.setSort(4);
        var docs = new Page<Doc>(1, 1, 2).setRecords(List.of(doc));
        var chapters = new Page<DocSearchRetVo>(1, 1, 3).setRecords(List.of(hit));
        when(search.searchCatalog(null, "正文", 1)).thenAnswer(inv -> {
            assertEquals("u-allowed", BaseContextHandler.getUserId());
            return new DocSearchBiz.Catalog(null, docs, chapters);
        });
        var result = JSONUtil.parseObj(tool.call("{\"keyword\":\"正文\",\"limit\":1}", portalContext("u-allowed")));
        assertEquals(1, result.getInt("docCount"));
        assertEquals(2, result.getInt("totalMatchedDocs"));
        assertTrue(result.getBool("docsTruncated"));
        assertEquals(3, result.getInt("totalMatchedChapters"));
        assertTrue(result.getBool("chaptersTruncated"));
        var chapter = result.getJSONArray("chapters").getJSONObject(0);
        assertEquals(1001, chapter.getInt("id"));
        assertEquals(4, chapter.getInt("sort"));
        assertEquals("研发规范手册", chapter.getStr("docName"));

        when(search.searchCatalog(101, null, 30)).thenReturn(new DocSearchBiz.Catalog(doc, new Page<>(), chapters));
        var scoped = JSONUtil.parseObj(tool.call("{\"docId\":101,\"limit\":99}", portalContext("u-allowed")));
        assertEquals(101, scoped.getJSONObject("doc").getInt("id"));
        assertEquals(3, scoped.getInt("totalChapters"));
        assertEquals(1, scoped.getInt("chapterCount"));
        when(search.searchCatalog(null, null, 20)).thenReturn(new DocSearchBiz.Catalog(null, new Page<>(), new Page<>()));
        var empty = JSONUtil.parseObj(tool.call("{}", portalContext("u-denied")));
        assertEquals(0, empty.getInt("docCount"));
        assertEquals(0, empty.getInt("totalMatchedChapters"));
    }

    @Test
    void docReadChapterEnforcesDocAccessAndTruncatesLongContent() {
        DocSearchBiz searchBiz = mock(DocSearchBiz.class);
        DocChapterBiz chapterBiz = mock(DocChapterBiz.class);
        DocChapterDetailBiz detailBiz = mock(DocChapterDetailBiz.class);
        DocAccessBiz accessBiz = mock(DocAccessBiz.class);

        Doc doc = new Doc();
        doc.setId(101);
        doc.setName("研发规范手册");

        DocChapter chapter = new DocChapter();
        chapter.setId(1001);
        chapter.setDocId(101);
        chapter.setParentId(0);
        chapter.setName("第一章 总则");

        when(accessBiz.requireChapterAccess(1001)).thenAnswer(inv -> {
            if (!"u-allowed".equals(BaseContextHandler.getUserId())) {
                throw new UserNoPermissionException("无权访问该文档");
            }
            return chapter;
        });
        when(accessBiz.requireDocAccess(101)).thenReturn(doc);

        DocChapterDetail detail = new DocChapterDetail();
        detail.setId(1001);
        detail.setContent("<h1>总则</h1><p>" + "规范条款内容。".repeat(300) + "</p>");
        when(detailBiz.getById(1001)).thenReturn(detail);

        DocToolProvider provider = createProvider(searchBiz, chapterBiz, detailBiz, accessBiz);
        AgentToolScope scope = AgentToolScope.builder()
                .agentId(3)
                .autonomousConfig(Map.of("enabledBuiltinTools", List.of(DocToolProvider.TOOL_DOC_READ_CHAPTER)))
                .build();
        AgentTool readTool = provider.listTools(scope).get(0);

        // Unauthorized user is strictly blocked by DocAccessBiz
        assertThrows(UserNoPermissionException.class,
                () -> readTool.toToolCallback().call("{\"chapterId\":1001}", portalContext("u-denied")));

        // Authorized user reads plain text with truncation applied
        String res = readTool.toToolCallback().call("{\"chapterId\":1001,\"maxChars\":600}", portalContext("u-allowed"));
        JSONObject json = JSONUtil.parseObj(res);
        assertEquals("研发规范手册", json.getStr("docName"));
        assertEquals("第一章 总则", json.getStr("chapterName"));
        assertTrue(json.getBool("truncated"));
        assertTrue(json.getStr("content").contains("总则"));
        assertTrue(json.getStr("content").length() <= 660);
    }

}
