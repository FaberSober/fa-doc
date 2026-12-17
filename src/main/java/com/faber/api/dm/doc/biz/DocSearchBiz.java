package com.faber.api.dm.doc.biz;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.faber.api.dm.doc.entity.Doc;
import com.faber.api.dm.doc.entity.DocChapter;
import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.api.dm.doc.mapper.DocChapterDetailMapper;
import com.faber.api.dm.doc.mapper.DocChapterMapper;
import com.faber.api.dm.doc.vo.req.DocSearchReqVo;
import com.faber.api.dm.doc.vo.ret.DocSearchRetVo;
import com.faber.core.context.TenantContext;
import com.faber.core.exception.BuzzException;
import com.faber.core.vo.msg.TableRet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DocSearchBiz {
    private final DocSearchText searchText;
    private final DocAccessBiz access;
    private final DocBiz docs;
    private final DocChapterDetailMapper details;
    private final DocChapterMapper chapters;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TableRet<DocSearchRetVo> search(DocSearchReqVo query) {
        List<Integer> ids = query.getDocId() == null
                ? accessibleIds()
                : List.of(access.requireDocAccess(query.getDocId()).getId());
        return searchChaptersAndDocs(query, ids);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TableRet<DocSearchRetVo> outSearch(String shareCode, DocSearchReqVo query) {
        String previousTenant = TenantContext.getTenantId();
        try {
            // 公开请求的范围只取自分享码，不能使用客户端传入的文档 ID。
            Integer id = docs.getPublicByShareCode(shareCode).getId();
            query.setDocId(id);
            query.setScope(DocSearchReqVo.Scope.ALL);
            return searchChaptersAndDocs(query, List.of(id));
        } finally {
            TenantContext.setTenantId(previousTenant);
        }
    }

    private TableRet<DocSearchRetVo> searchChaptersAndDocs(DocSearchReqVo query, List<Integer> ids) {
        requireSearchReady();
        Page<DocSearchRetVo> page = new Page<>(query.getCurrent(), query.getPageSize());
        if (ids.isEmpty()) return new TableRet<>(page);

        String keyword = normalize(query.getKeyword());
        if (keyword.isEmpty()) return new TableRet<>(page);
        query.setKeyword(keyword);
        List<String> terms = terms(keyword);
        List<String> patterns = patterns(terms);
        page.setOptimizeCountSql(false);
        details.search(page, query, ids, patterns, containsPattern(keyword));
        List<DocSearchRetVo> rows = page.getRecords().stream().filter(row -> row.getChapterId() != null).toList();
        if (!rows.isEmpty()) {
            fillPaths(rows);
            if (query.getScope() != DocSearchReqVo.Scope.CHAPTER) fillSummaries(rows, terms);
        }
        return new TableRet<>(page);
    }

    public record Catalog(Doc doc, Page<Doc> documents, Page<DocSearchRetVo> chapters) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Catalog searchCatalog(Integer docId, String keyword, int limit) {
        Doc doc = docId == null ? null : access.requireDocAccess(docId);
        List<Integer> ids = doc == null ? accessibleIds() : List.of(doc.getId());
        var result = new Catalog(doc, new Page<>(1, limit), new Page<>(1, limit));
        if (ids.isEmpty()) return result;

        List<String> patterns = patterns(terms(normalize(keyword)));
        // 未升级正文列的环境仍保留原有标题检索和目录浏览。
        var scope = searchText.isReady() ? DocSearchReqVo.Scope.ALL : DocSearchReqVo.Scope.CHAPTER;
        if (doc == null) details.catalogDocs(result.documents(), ids, patterns);
        details.catalogChapters(result.chapters(), ids, patterns, scope.name());
        return result;
    }

    private List<Integer> accessibleIds() {
        return access.getAccessibleDocIds().stream().filter(id -> id > 0).toList();
    }

    private void requireSearchReady() {
        if (!searchText.isReady()) throw new BuzzException("当前数据库尚未启用文档搜索，请检查文档模块升级版本");
    }

    private static String normalize(String keyword) {
        return keyword == null ? "" : keyword.replaceAll("(?U)\\s+", " ").strip();
    }

    private static List<String> terms(String keyword) {
        return keyword.isEmpty() ? List.of() : Arrays.stream(keyword.split(" ")).distinct().toList();
    }

    private static List<String> patterns(List<String> terms) {
        return terms.stream().map(DocSearchBiz::containsPattern).toList();
    }

    private static String containsPattern(String text) {
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private void fillSummaries(List<DocSearchRetVo> rows, List<String> terms) {
        Map<Integer, DocSearchRetVo> hits = new HashMap<>();
        rows.forEach(row -> hits.put(row.getChapterId(), row));
        var query = Wrappers.lambdaQuery(DocChapterDetail.class)
                .select(DocChapterDetail::getId, DocChapterDetail::getPlainText)
                .in(DocChapterDetail::getId, hits.keySet());
        Pattern matches = Pattern.compile(terms.stream().map(Pattern::quote).collect(Collectors.joining("|")),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        for (DocChapterDetail detail : details.selectList(query)) {
            hits.get(detail.getId()).setSummary(summary(detail.getPlainText(), matches));
        }
    }

    static String summary(String text, Pattern matches) {
        if (text == null) return null;
        var match = matches.matcher(text);
        if (!match.find()) return null;
        int from = Math.max(0, match.start() - 40);
        int to = Math.min(text.length(), Math.max(match.start() + 120, match.end()));
        if (from > 0 && Character.isLowSurrogate(text.charAt(from))) from--;
        if (to < text.length() && Character.isLowSurrogate(text.charAt(to))) to++;
        return (from > 0 ? "…" : "") + text.substring(from, to) + (to < text.length() ? "…" : "");
    }

    // 按层批量取祖先，避免为每条搜索结果加载整棵目录树。
    private void fillPaths(List<DocSearchRetVo> rows) {
        List<Integer> docIds = rows.stream().map(DocSearchRetVo::getDocId).distinct().toList();
        Map<Integer, DocChapter> parents = new HashMap<>();
        Set<Integer> pending = new HashSet<>();
        rows.forEach(row -> pending.add(row.getParentId()));
        while (!pending.isEmpty()) {
            pending.remove(0);
            pending.removeAll(parents.keySet());
            if (pending.isEmpty()) break;
            var ancestors = chapters.selectList(Wrappers.lambdaQuery(DocChapter.class)
                    .select(DocChapter::getId, DocChapter::getDocId, DocChapter::getParentId, DocChapter::getName)
                    .in(DocChapter::getId, pending)
                    .in(DocChapter::getDocId, docIds));
            pending.clear();
            for (DocChapter ancestor : ancestors) {
                parents.put(ancestor.getId(), ancestor);
                pending.add(ancestor.getParentId());
            }
        }
        for (DocSearchRetVo row : rows) {
            Deque<String> path = new ArrayDeque<>();
            Set<Integer> visited = new HashSet<>();
            DocChapter node = parents.get(row.getParentId());
            while (node != null && row.getDocId().equals(node.getDocId()) && visited.add(node.getId())) {
                path.addFirst(node.getName());
                node = parents.get(node.getParentId());
            }
            row.setPath(String.join(" / ", path));
        }
    }
}
