package com.faber.api.dm.doc.ai;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.faber.api.ai.runtime.context.ToolResultTruncator;
import com.faber.api.ai.runtime.security.AgentSecurityContext;
import com.faber.api.ai.runtime.tool.AgentTool;
import com.faber.api.ai.runtime.tool.AgentToolRegistry;
import com.faber.api.ai.runtime.tool.AgentToolScope;
import com.faber.api.dm.doc.biz.DocAccessBiz;
import com.faber.api.dm.doc.biz.DocBiz;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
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
    private DocToolProvider createProvider(DocBiz docBiz,
                                           DocChapterBiz chapterBiz,
                                           DocChapterDetailBiz detailBiz,
                                           DocAccessBiz accessBiz) {
        ObjectProvider<ToolResultTruncator> truncatorProvider = mock(ObjectProvider.class);
        when(truncatorProvider.getIfAvailable()).thenReturn(ToolResultTruncator.defaultInstance());
        return new DocToolProvider(docBiz, chapterBiz, detailBiz, accessBiz, truncatorProvider);
    }

    @Test
    void registersCatalogToolsAndRejectsMissingOrAnonymousContext() {
        DocToolProvider provider = createProvider(
                mock(DocBiz.class), mock(DocChapterBiz.class), mock(DocChapterDetailBiz.class), mock(DocAccessBiz.class)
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
    @SuppressWarnings("unchecked")
    void docSearchOnlyReturnsAccessibleDocsAndReturnsEmptyWhenUserHasNoAccess() {
        DocBiz docBiz = mock(DocBiz.class);
        DocChapterBiz chapterBiz = mock(DocChapterBiz.class);
        DocChapterDetailBiz detailBiz = mock(DocChapterDetailBiz.class);
        DocAccessBiz accessBiz = mock(DocAccessBiz.class);

        when(accessBiz.getAccessibleDocIds()).thenAnswer(inv -> {
            if ("u-allowed".equals(BaseContextHandler.getUserId())) {
                return List.of(101);
            }
            return List.of(0);
        });

        Doc doc = new Doc();
        doc.setId(101);
        doc.setName("研发规范手册");
        doc.setIsPublic(false);

        LambdaQueryChainWrapper<Doc> docQuery = mock(LambdaQueryChainWrapper.class, RETURNS_SELF);
        doReturn(docQuery).when(docQuery).in(any(), any(java.util.Collection.class));
        doReturn(docQuery).when(docQuery).like(any(), any());
        doReturn(docQuery).when(docQuery).orderByDesc(any(SFunction.class));
        when(docQuery.list()).thenReturn(List.of(doc));
        when(docBiz.lambdaQuery()).thenReturn(docQuery);

        DocChapter chapter = new DocChapter();
        chapter.setId(1001);
        chapter.setDocId(101);
        chapter.setParentId(0);
        chapter.setName("代码提交规范");
        chapter.setSort(1);

        LambdaQueryChainWrapper<DocChapter> chapterQuery = mock(LambdaQueryChainWrapper.class, RETURNS_SELF);
        doReturn(chapterQuery).when(chapterQuery).in(any(), any(java.util.Collection.class));
        doReturn(chapterQuery).when(chapterQuery).like(any(), any());
        doReturn(chapterQuery).when(chapterQuery).orderByAsc(any(SFunction.class));
        when(chapterQuery.list()).thenReturn(List.of(chapter));
        when(chapterBiz.lambdaQuery()).thenReturn(chapterQuery);

        DocToolProvider provider = createProvider(docBiz, chapterBiz, detailBiz, accessBiz);
        AgentToolScope scope = AgentToolScope.builder()
                .agentId(3)
                .autonomousConfig(Map.of("enabledBuiltinTools", List.of(DocToolProvider.TOOL_DOC_SEARCH)))
                .build();
        AgentTool searchTool = provider.listTools(scope).get(0);

        // Allowed user sees accessible doc & chapter
        String allowedRes = searchTool.toToolCallback().call("{\"keyword\":\"规范\"}", portalContext("u-allowed"));
        JSONObject allowedJson = JSONUtil.parseObj(allowedRes);
        assertEquals(1, allowedJson.getInt("docCount"));
        assertEquals(1, allowedJson.getInt("chapterCount"));
        assertEquals("研发规范手册", allowedJson.getJSONArray("docs").getJSONObject(0).getStr("name"));

        // Unauthorized user gets empty result
        String deniedRes = searchTool.toToolCallback().call("{\"keyword\":\"规范\"}", portalContext("u-denied"));
        JSONObject deniedJson = JSONUtil.parseObj(deniedRes);
        assertEquals(0, deniedJson.getInt("docCount"));
        assertEquals(0, deniedJson.getInt("chapterCount"));
    }

    @Test
    void docReadChapterEnforcesDocAccessAndTruncatesLongContent() {
        DocBiz docBiz = mock(DocBiz.class);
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

        DocToolProvider provider = createProvider(docBiz, chapterBiz, detailBiz, accessBiz);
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
