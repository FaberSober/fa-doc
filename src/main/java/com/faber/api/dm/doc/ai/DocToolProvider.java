package com.faber.api.dm.doc.ai;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.faber.api.ai.runtime.context.ToolResultTruncator;
import com.faber.api.ai.runtime.security.AgentSecurityContext;
import com.faber.api.ai.runtime.tool.AgentTool;
import com.faber.api.ai.runtime.tool.AgentToolMetadata;
import com.faber.api.ai.runtime.tool.AgentToolProvider;
import com.faber.api.ai.runtime.tool.AgentToolScope;
import com.faber.api.dm.doc.biz.DocAccessBiz;
import com.faber.api.dm.doc.biz.DocBiz;
import com.faber.api.dm.doc.biz.DocChapterBiz;
import com.faber.api.dm.doc.biz.DocChapterDetailBiz;
import com.faber.api.dm.doc.entity.Doc;
import com.faber.api.dm.doc.entity.DocChapter;
import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.core.exception.BuzzException;
import org.jsoup.Jsoup;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 企业文档库权限检索与章节读取 SPI 工具 Provider（由 {@link DocAiToolConfiguration} 按条件注册）：
 * 提供 doc_search 与 doc_read_chapter，所有查询均强制经 {@link DocAccessBiz} 按当前登录用户鉴权。
 */
public class DocToolProvider implements AgentToolProvider {

    public static final String TOOL_DOC_SEARCH = "doc_search";
    public static final String TOOL_DOC_READ_CHAPTER = "doc_read_chapter";

    private static final int DEFAULT_SEARCH_LIMIT = 20;
    private static final int MAX_SEARCH_LIMIT = 30;
    private static final int DEFAULT_MAX_CHARS = 8000;
    private static final int MAX_CONTENT_CHARS = 12000;
    private static final int MAX_DOC_CHAPTERS_READ = 5;

    private static final String SEARCH_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "keyword": {
                  "type": "string",
                  "description": "文档名称或章节标题模糊检索关键词"
                },
                "docId": {
                  "type": "integer",
                  "description": "可选，指定文档 ID 时仅检索该文档下的章节目录"
                },
                "limit": {
                  "type": "integer",
                  "description": "最多返回条数，默认 20，上限 30"
                }
              }
            }
            """;

    private static final String READ_CHAPTER_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "chapterId": {
                  "type": "integer",
                  "description": "精确章节 ID（推荐优先传入，读取单章节完整正文）"
                },
                "docId": {
                  "type": "integer",
                  "description": "文档 ID（未传 chapterId 时，返回该文档目录并读取前若干章节正文）"
                },
                "maxChars": {
                  "type": "integer",
                  "description": "正文最大返回字符数，默认 8000，上限 12000"
                }
              }
            }
            """;

    private final DocBiz docBiz;
    private final DocChapterBiz docChapterBiz;
    private final DocChapterDetailBiz docChapterDetailBiz;
    private final DocAccessBiz docAccessBiz;
    private final ToolResultTruncator truncator;

    public DocToolProvider(DocBiz docBiz,
                           DocChapterBiz docChapterBiz,
                           DocChapterDetailBiz docChapterDetailBiz,
                           DocAccessBiz docAccessBiz,
                           ObjectProvider<ToolResultTruncator> truncatorProvider) {
        this.docBiz = docBiz;
        this.docChapterBiz = docChapterBiz;
        this.docChapterDetailBiz = docChapterDetailBiz;
        this.docAccessBiz = docAccessBiz;
        ToolResultTruncator resolved = truncatorProvider == null ? null : truncatorProvider.getIfAvailable();
        this.truncator = resolved != null ? resolved : ToolResultTruncator.defaultInstance();
    }

    @Override
    public String providerType() {
        return AgentToolMetadata.CATEGORY_ATOMIC_LOCAL;
    }

    @Override
    public List<AgentToolMetadata> listCatalogMetadata() {
        return List.of(docSearchMetadata(), docReadChapterMetadata());
    }

    @Override
    public List<AgentTool> listTools(AgentToolScope scope) {
        Set<String> enabled = extractEnabledBuiltinTools(scope);
        List<AgentTool> tools = new ArrayList<>();
        if (enabled.contains(TOOL_DOC_SEARCH)) {
            tools.add(new DocSearchTool());
        }
        if (enabled.contains(TOOL_DOC_READ_CHAPTER)) {
            tools.add(new DocReadChapterTool());
        }
        return tools;
    }

    private AgentToolMetadata docSearchMetadata() {
        return AgentToolMetadata.builder()
                .name(TOOL_DOC_SEARCH)
                .displayName("企业文档检索")
                .category(AgentToolMetadata.CATEGORY_ATOMIC_LOCAL)
                .groupName("企业文档")
                .description("按关键词搜索当前用户有权限访问的企业文档与章节目录（只读，严格权限隔离）")
                .requiresApproval(false)
                .requireAuth(true)
                .riskLevel(1)
                .timeoutSeconds(15)
                .maxOutputChars(8000)
                .build();
    }

    private AgentToolMetadata docReadChapterMetadata() {
        return AgentToolMetadata.builder()
                .name(TOOL_DOC_READ_CHAPTER)
                .displayName("企业文档章节读取")
                .category(AgentToolMetadata.CATEGORY_ATOMIC_LOCAL)
                .groupName("企业文档")
                .description("按章节 ID 或文档 ID 读取当前用户有权限访问的企业文档完整正文（只读，超长自动裁剪）")
                .requiresApproval(false)
                .requireAuth(true)
                .riskLevel(1)
                .timeoutSeconds(15)
                .maxOutputChars(MAX_CONTENT_CHARS)
                .build();
    }

    private Set<String> extractEnabledBuiltinTools(AgentToolScope scope) {
        if (scope == null || scope.autonomousConfig() == null) {
            return Set.of();
        }
        Object raw = scope.autonomousConfig().get("enabledBuiltinTools");
        if (!(raw instanceof Collection<?> items)) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (Object item : items) {
            if (item != null && StrUtil.isNotBlank(String.valueOf(item))) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    // ==================== 1. doc_search ====================

    String executeDocSearch(String rawArgs, AgentSecurityContext securityContext) {
        JSONObject args = parseJsonObject(rawArgs);
        String keyword = StrUtil.trimToNull(args.getStr("keyword"));
        Integer docId = parseOptionalInt(args.get("docId"), "docId");
        int limit = Math.max(1, Math.min(MAX_SEARCH_LIMIT, args.getInt("limit", DEFAULT_SEARCH_LIMIT)));

        return securityContext.runWithContext(() -> {
            if (docId != null) {
                Doc doc = docAccessBiz.requireDocAccess(docId);
                var chapterQuery = docChapterBiz.lambdaQuery()
                        .eq(DocChapter::getDocId, docId);
                if (keyword != null) {
                    chapterQuery.like(DocChapter::getName, keyword);
                }
                chapterQuery.orderByAsc(DocChapter::getSort).orderByAsc(DocChapter::getId);
                List<DocChapter> allChapters = chapterQuery.list();
                if (allChapters == null) {
                    allChapters = List.of();
                }
                boolean truncated = allChapters.size() > limit;
                List<DocChapter> limited = truncated ? allChapters.subList(0, limit) : allChapters;

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("doc", projectDoc(doc));
                result.put("chapterCount", limited.size());
                result.put("totalChapters", allChapters.size());
                result.put("truncated", truncated);
                result.put("chapters", limited.stream()
                        .map(ch -> projectChapter(ch, doc.getName()))
                        .toList());
                return JSONUtil.toJsonStr(result);
            }

            List<Integer> rawAccessible = docAccessBiz.getAccessibleDocIds();
            List<Integer> accessibleDocIds = rawAccessible == null ? List.of() : rawAccessible.stream()
                    .filter(id -> id != null && id > 0)
                    .toList();
            if (accessibleDocIds.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("docCount", 0);
                empty.put("chapterCount", 0);
                empty.put("docs", List.of());
                empty.put("chapters", List.of());
                return JSONUtil.toJsonStr(empty);
            }

            var docQuery = docBiz.lambdaQuery().in(Doc::getId, accessibleDocIds);
            if (keyword != null) {
                docQuery.like(Doc::getName, keyword);
            }
            docQuery.orderByDesc(Doc::getUpdTime).orderByDesc(Doc::getId);
            List<Doc> matchedDocs = docQuery.list();
            if (matchedDocs == null) {
                matchedDocs = List.of();
            }
            boolean docsTruncated = matchedDocs.size() > limit;
            List<Doc> limitedDocs = docsTruncated ? matchedDocs.subList(0, limit) : matchedDocs;

            var chapterQuery = docChapterBiz.lambdaQuery().in(DocChapter::getDocId, accessibleDocIds);
            if (keyword != null) {
                chapterQuery.like(DocChapter::getName, keyword);
            }
            chapterQuery.orderByAsc(DocChapter::getDocId)
                    .orderByAsc(DocChapter::getSort)
                    .orderByAsc(DocChapter::getId);
            List<DocChapter> matchedChapters = chapterQuery.list();
            if (matchedChapters == null) {
                matchedChapters = List.of();
            }
            boolean chaptersTruncated = matchedChapters.size() > limit;
            List<DocChapter> limitedChapters = chaptersTruncated ? matchedChapters.subList(0, limit) : matchedChapters;

            Map<Integer, String> docNameMap = new HashMap<>();
            for (Doc d : limitedDocs) {
                if (d != null && d.getId() != null) {
                    docNameMap.put(d.getId(), d.getName());
                }
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("docCount", limitedDocs.size());
            result.put("totalMatchedDocs", matchedDocs.size());
            result.put("docsTruncated", docsTruncated);
            result.put("docs", limitedDocs.stream().map(this::projectDoc).toList());
            result.put("chapterCount", limitedChapters.size());
            result.put("totalMatchedChapters", matchedChapters.size());
            result.put("chaptersTruncated", chaptersTruncated);
            result.put("chapters", limitedChapters.stream()
                    .map(ch -> projectChapter(ch, docNameMap.get(ch.getDocId())))
                    .toList());
            return JSONUtil.toJsonStr(result);
        });
    }

    // ==================== 2. doc_read_chapter ====================

    String executeDocReadChapter(String rawArgs, AgentSecurityContext securityContext) {
        JSONObject args = parseJsonObject(rawArgs);
        Integer chapterId = parseOptionalInt(args.get("chapterId"), "chapterId");
        Integer docId = parseOptionalInt(args.get("docId"), "docId");
        int maxChars = Math.max(500, Math.min(MAX_CONTENT_CHARS, args.getInt("maxChars", DEFAULT_MAX_CHARS)));

        if (chapterId == null && docId == null) {
            throw new BuzzException("chapterId 或 docId 至少提供一个");
        }

        return securityContext.runWithContext(() -> {
            if (chapterId != null) {
                DocChapter chapter = docAccessBiz.requireChapterAccess(chapterId);
                Doc doc = docAccessBiz.requireDocAccess(chapter.getDocId());
                DocChapterDetail detail = docChapterDetailBiz.getById(chapterId);
                String plainText = extractPlainText(detail == null ? null : detail.getContent());
                ToolResultTruncator.TruncateResult truncated = truncator.truncate(
                        securityContext.runId(), TOOL_DOC_READ_CHAPTER, plainText, maxChars
                );

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("docId", doc.getId());
                result.put("docName", doc.getName());
                result.put("chapterId", chapter.getId());
                result.put("chapterName", chapter.getName());
                result.put("parentId", chapter.getParentId());
                result.put("originalChars", truncated.originalChars());
                result.put("truncated", truncated.truncated());
                if (StrUtil.isNotBlank(truncated.refId())) {
                    result.put("refId", truncated.refId());
                }
                result.put("content", truncated.content());
                return JSONUtil.toJsonStr(result);
            }

            Doc doc = docAccessBiz.requireDocAccess(docId);
            List<DocChapter> allChapters = docChapterBiz.lambdaQuery()
                    .eq(DocChapter::getDocId, docId)
                    .orderByAsc(DocChapter::getSort)
                    .orderByAsc(DocChapter::getId)
                    .list();
            if (allChapters == null) {
                allChapters = List.of();
            }

            StringBuilder combined = new StringBuilder();
            int readLimit = Math.min(MAX_DOC_CHAPTERS_READ, allChapters.size());
            for (int i = 0; i < readLimit; i++) {
                DocChapter ch = allChapters.get(i);
                DocChapterDetail detail = docChapterDetailBiz.getById(ch.getId());
                String plain = extractPlainText(detail == null ? null : detail.getContent());
                if (combined.length() > 0) {
                    combined.append("\n\n");
                }
                combined.append("## ").append(StrUtil.nullToEmpty(ch.getName()))
                        .append(" (chapterId=").append(ch.getId()).append(")\n")
                        .append(plain);
            }

            ToolResultTruncator.TruncateResult truncated = truncator.truncate(
                    securityContext.runId(), TOOL_DOC_READ_CHAPTER, combined.toString(), maxChars
            );

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("doc", projectDoc(doc));
            result.put("totalChapters", allChapters.size());
            result.put("readChapterCount", readLimit);
            result.put("chapterDirectory", allChapters.stream()
                    .limit(MAX_SEARCH_LIMIT)
                    .map(ch -> projectChapter(ch, doc.getName()))
                    .toList());
            result.put("originalChars", truncated.originalChars());
            result.put("truncated", truncated.truncated());
            if (StrUtil.isNotBlank(truncated.refId())) {
                result.put("refId", truncated.refId());
            }
            result.put("content", truncated.content());
            return JSONUtil.toJsonStr(result);
        });
    }

    private String extractPlainText(String html) {
        if (StrUtil.isBlank(html)) {
            return "";
        }
        return Jsoup.parse(html).text();
    }

    private Map<String, Object> projectDoc(Doc doc) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", doc.getId());
        item.put("name", doc.getName());
        item.put("isPublic", doc.getIsPublic());
        return item;
    }

    private Map<String, Object> projectChapter(DocChapter chapter, String docName) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", chapter.getId());
        item.put("docId", chapter.getDocId());
        if (StrUtil.isNotBlank(docName)) {
            item.put("docName", docName);
        }
        item.put("parentId", chapter.getParentId());
        item.put("name", chapter.getName());
        item.put("sort", chapter.getSort());
        return item;
    }

    private Integer parseOptionalInt(Object raw, String fieldName) {
        if (raw == null) {
            return null;
        }
        String str = StrUtil.trimToNull(String.valueOf(raw));
        if (str == null) {
            return null;
        }
        try {
            return Integer.parseInt(str);
        } catch (NumberFormatException e) {
            throw new BuzzException(fieldName + " 必须为整数: " + str);
        }
    }

    private JSONObject parseJsonObject(String rawArgs) {
        if (StrUtil.isBlank(rawArgs) || !JSONUtil.isTypeJSONObject(rawArgs)) {
            return new JSONObject();
        }
        return JSONUtil.parseObj(rawArgs);
    }

    // ==================== ToolCallback Wrappers ====================

    private final class DocSearchTool implements AgentTool {
        private final AgentToolMetadata meta = docSearchMetadata();
        private final ToolDefinition definition = DefaultToolDefinition.builder()
                .name(meta.name())
                .description(meta.description())
                .inputSchema(SEARCH_SCHEMA)
                .build();

        @Override
        public AgentToolMetadata metadata() {
            return meta;
        }

        @Override
        public ToolCallback toToolCallback() {
            return new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() {
                    return definition;
                }

                @Override
                public String call(String toolInput) {
                    return call(toolInput, null);
                }

                @Override
                public String call(String toolInput, ToolContext toolContext) {
                    AgentSecurityContext securityContext = AgentSecurityContext.requireFromToolContext(toolContext);
                    securityContext.requireAuthenticated(meta.displayName());
                    return executeDocSearch(toolInput, securityContext);
                }
            };
        }
    }

    private final class DocReadChapterTool implements AgentTool {
        private final AgentToolMetadata meta = docReadChapterMetadata();
        private final ToolDefinition definition = DefaultToolDefinition.builder()
                .name(meta.name())
                .description(meta.description())
                .inputSchema(READ_CHAPTER_SCHEMA)
                .build();

        @Override
        public AgentToolMetadata metadata() {
            return meta;
        }

        @Override
        public ToolCallback toToolCallback() {
            return new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() {
                    return definition;
                }

                @Override
                public String call(String toolInput) {
                    return call(toolInput, null);
                }

                @Override
                public String call(String toolInput, ToolContext toolContext) {
                    AgentSecurityContext securityContext = AgentSecurityContext.requireFromToolContext(toolContext);
                    securityContext.requireAuthenticated(meta.displayName());
                    return executeDocReadChapter(toolInput, securityContext);
                }
            };
        }
    }

}
