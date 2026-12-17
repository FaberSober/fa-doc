package com.faber.api.dm.doc;

import cn.hutool.json.JSONUtil;
import com.faber.api.ai.runtime.security.AgentSecurityContext;
import com.faber.api.ai.runtime.tool.AgentToolScope;
import com.faber.api.dm.doc.ai.DocToolProvider;
import com.faber.api.base.admin.biz.SystemUpdateLogBiz;
import com.faber.api.base.admin.vo.dto.FaSqlHeader;
import com.faber.api.dm.doc.biz.*;
import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.api.dm.doc.mapper.*;
import com.faber.api.dm.doc.rest.DocSearchController;
import com.faber.api.dm.doc.vo.req.DocSearchReqVo;
import com.faber.core.config.mybatis.MybatisPlusConfig;
import com.faber.core.constant.FaSetting;
import com.faber.core.context.BaseContextHandler;
import com.faber.core.exception.BuzzException;
import com.faber.core.exception.auth.UserNoPermissionException;
import com.faber.core.utils.SqlUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;

import static org.junit.jupiter.api.Assertions.*;

class DocSearchTest {
    private String migration(String db) {
        List<FaSqlHeader> headers = ReflectionTestUtils.invokeMethod(new SystemUpdateLogBiz(),
                "loadAndValidateSqlHeaders", "fa-doc", db);
        return headers.stream().filter(h -> h.getVer() == 1_000_004L).findFirst().orElseThrow().getSql();
    }

    @Test
    void validateUpgradeHeaders() {
        for (String db : List.of("mysql", "postgre")) assertTrue(migration(db).contains("plain_text"));
    }

    // 两种方言分别提供 DOC_TEST_MYSQL_* 和 DOC_TEST_POSTGRE_*，仅使用独立空库。
    @ParameterizedTest
    @ValueSource(strings = {"mysql", "postgre"})
    void search(String db) throws Exception {
        String prefix = "DOC_TEST_" + db.toUpperCase(java.util.Locale.ROOT) + "_";
        String url = System.getenv(prefix + "URL");
        Assumptions.assumeTrue(url != null);
        var ds = new DriverManagerDataSource(url, System.getenv(prefix + "USER"), System.getenv(prefix + "PASSWORD"));
        try (var conn = ds.getConnection(); var sql = conn.createStatement()) {
            try (var tables = conn.getMetaData().getTables(conn.getCatalog(), conn.getSchema(), "dm_doc%", null)) {
                assertFalse(tables.next(), "需要没有文档表的临时测试库");
            }
            String ddl = SqlUtils.readSqlScript(new org.springframework.core.io.ClassPathResource(
                    "sql/fa-doc/" + db + "/1.0.0_fa_doc_ddl.sql"));
            SqlUtils.executeSql(conn, ddl.substring(0, ddl.indexOf("INSERT INTO")));
            sql.execute("ALTER TABLE dm_doc ADD COLUMN tenant_id VARCHAR(32)");
            sql.execute("INSERT INTO dm_doc (id,name,tenant_id,crt_user,crt_name) VALUES (1,'数据库备份','t','me','A'),(2,'数据库外部','t','other','B'),(3,'数据库跨租户','x','me','A')");
            sql.execute("INSERT INTO dm_doc_chapter (id,doc_id,parent_id,name,crt_user,crt_name) VALUES (10,1,0,'上级','me','A'),(11,1,10,'备份','me','A'),(12,1,0,'数据库空章','me','A'),(13,1,0,'数据库删除','me','A'),(14,2,0,'备份','other','B'),(15,3,0,'备份','me','A')");
            sql.execute("UPDATE dm_doc_chapter SET deleted=true WHERE id=13");
            sql.execute("INSERT INTO dm_doc_chapter_detail(id,content,crt_user,crt_name) VALUES (11,'<strong>数据库</strong>备份 %_!','me','A')");

        }
        var settings = new FaSetting();
        settings.setTenant(new FaSetting.Tenant());
        settings.getTenant().setEnabled(true);
        var config = new MybatisPlusConfig();
        ReflectionTestUtils.setField(config, "faSetting", settings);
        var factory = config.sqlSessionFactory(ds, config.globalConfig(ds));
        restoreContext("me");
        try (var session = factory.openSession()) {
            var details = session.getMapper(DocChapterDetailMapper.class);
            var chapters = session.getMapper(DocChapterMapper.class);
            var access = new DocAccessBiz();
            ReflectionTestUtils.setField(access, "docMapper", session.getMapper(DocMapper.class));
            ReflectionTestUtils.setField(access, "docUserMapper", session.getMapper(DocUserMapper.class));
            ReflectionTestUtils.setField(access, "docChapterMapper", chapters);
            var text = new DocSearchText(details, factory);
            text.run(); // 尚未执行迁移时不阻断启动
            var docs = new DocBiz();
            ReflectionTestUtils.setField(docs, "baseMapper", session.getMapper(DocMapper.class));
            var searchBiz = new DocSearchBiz(text, access, docs, details, chapters);
            assertEquals(1, searchBiz.searchCatalog(1, "备份", 10).chapters().getTotal());
            session.commit(true); // 释放目录查询持有的表锁，再用独立连接升级
            try (var conn = ds.getConnection()) {
                SqlUtils.executeSql(conn, migration(db));
                SqlUtils.executeSql(conn, migration(db));
            }
            session.clearCache();
            text.run();
            text.run();
            assertEquals(0, details.fillText(11, "stale"));
            var controller = new DocSearchController(searchBiz);
            var q = new DocSearchReqVo();
            q.setKeyword("数据库");
            var page = controller.search(q).getData();
            assertEquals(3, page.getTotal());
            var hit = page.getRows().stream().filter(r -> Integer.valueOf(11).equals(r.getChapterId())).findFirst().orElseThrow();
            assertEquals("上级", hit.getPath());
            assertEquals("数据库备份 %_!", hit.getSummary());
            var within = new DocSearchReqVo();
            within.setKeyword("备份");
            within.setDocId(1);
            var matches = controller.search(within).getData();
            assertEquals(1, matches.getTotal());
            assertEquals(11, matches.getRows().get(0).getChapterId());
            within.setDocId(2);
            assertThrows(UserNoPermissionException.class, () -> controller.search(within));
            within.setDocId(3);
            assertThrows(BuzzException.class, () -> controller.search(within));
            within.setDocId(1);
            within.setKeyword("数据库 备份");
            assertEquals(1, controller.search(within).getData().getTotal());
            within.setKeyword("不存在的内容");
            assertEquals(0, controller.search(within).getData().getTotal());
            q.setPageSize(1);
            for (int i = 1; i <= 3; i++) {
                q.setCurrent(i);
                assertEquals(page.getRows().get(i - 1), controller.search(q).getData().getRows().get(0));
            }
            q.setCurrent(1);
            q.setKeyword("数据库 备份");
            assertEquals(2, controller.search(q).getData().getTotal());
            q.setScope(DocSearchReqVo.Scope.DOC);
            assertEquals(1, controller.search(q).getData().getTotal());
            q.setScope(DocSearchReqVo.Scope.CHAPTER);
            assertEquals(0, controller.search(q).getData().getTotal());
            q.setScope(DocSearchReqVo.Scope.CONTENT);
            q.setKeyword("%_!");
            assertEquals(1, controller.search(q).getData().getTotal());
            var writer = new DocChapterDetailBiz();
            ReflectionTestUtils.setField(writer, "baseMapper", details);
            ReflectionTestUtils.setField(writer, "docAccessBiz", access);
            var history = new DocChapterHisBiz();
            var historyDetails = new DocChapterHisDetailBiz();
            var chapterBiz = new DocChapterBiz();
            var historyMapper = session.getMapper(DocChapterHisMapper.class);
            ReflectionTestUtils.setField(access, "docChapterHisMapper", historyMapper);
            ReflectionTestUtils.setField(chapterBiz, "baseMapper", chapters);
            ReflectionTestUtils.setField(chapterBiz, "docAccessBiz", access);
            ReflectionTestUtils.setField(history, "baseMapper", historyMapper);
            ReflectionTestUtils.setField(history, "docChapterBiz", chapterBiz);
            ReflectionTestUtils.setField(history, "docChapterHisDetailBiz", historyDetails);
            ReflectionTestUtils.setField(history, "docAccessBiz", access);
            ReflectionTestUtils.setField(historyDetails, "baseMapper", session.getMapper(DocChapterHisDetailMapper.class));
            ReflectionTestUtils.setField(historyDetails, "docAccessBiz", access);
            ReflectionTestUtils.setField(writer, "docChapterHisBiz", history);
            ReflectionTestUtils.setField(writer, "searchText", text);
            var row = new DocChapterDetail();
            row.setId(12);
            row.setContent("数据库新章");
            assertTrue(writer.save(row));
            q.setKeyword("新章");
            assertEquals(1, controller.search(q).getData().getTotal());
            row.setContent("更新的新章");
            assertTrue(writer.updateBatchById(List.of(row)));
            var saved = historyDetails.getById(history.getTopByChapterId(12).getId());
            row.setContent("");
            assertTrue(writer.updateById(row));
            assertEquals(0, controller.search(q).getData().getTotal());
            var provider = new DocToolProvider(searchBiz, chapterBiz, writer, access, null);
            var tools = provider.listTools(AgentToolScope.builder().agentId(3)
                    .autonomousConfig(Map.of("enabledBuiltinTools", List.of("doc_search", "doc_read_chapter"))).build());
            var search = tools.get(0).toToolCallback();
            var read = tools.get(1).toToolCallback();
            var me = context("me");
            var guest = context("guest");
            var old = JSONUtil.parseObj(search.call("{\"keyword\":\"新章\"}", me));
            assertEquals(0, old.getInt("totalMatchedChapters"));
            var body = JSONUtil.parseObj(search.call("{\"keyword\":\"%_!\"}", me));
            assertEquals(0, body.getInt("docCount"));
            assertEquals(1, body.getInt("totalMatchedChapters"));
            var match = body.getJSONArray("chapters").getJSONObject(0);
            assertEquals(11, match.getInt("id"));
            assertEquals("数据库备份", match.getStr("docName"));
            assertTrue(JSONUtil.parseObj(read.call("{\"chapterId\":11}", me)).getStr("content").contains("%_!"));
            var directory = JSONUtil.parseObj(search.call("{\"limit\":1}", me));
            assertEquals(1, directory.getInt("totalMatchedDocs"));
            assertEquals(false, directory.getJSONArray("docs").getJSONObject(0).getBool("isPublic"));
            assertEquals(3, directory.getInt("totalMatchedChapters"));
            assertEquals(1, directory.getInt("chapterCount"));
            assertTrue(directory.getBool("chaptersTruncated"));
            var scoped = JSONUtil.parseObj(search.call("{\"docId\":1,\"keyword\":\"数据库 备份\"}", me));
            assertEquals(1, scoped.getInt("totalChapters"));
            assertEquals(11, scoped.getJSONArray("chapters").getJSONObject(0).getInt("id"));
            assertThrows(UserNoPermissionException.class, () -> search.call("{\"docId\":2}", me));
            assertThrows(BuzzException.class, () -> search.call("{\"docId\":3}", me));
            restoreContext("me");
            row.setContent(saved.getContent());
            assertTrue(writer.updateById(row));
            assertEquals(1, controller.search(q).getData().getTotal());
            BaseContextHandler.setUserId("guest");
            assertEquals(0, controller.search(q).getData().getTotal());
            try (var sql = session.getConnection().createStatement()) {
                sql.execute("INSERT INTO dm_doc_user(doc_id,user_id,crt_user,crt_name) VALUES (1,'guest','me','A')");
                session.clearCache();
                assertEquals(1, controller.search(q).getData().getTotal());
                within.setKeyword("备份");
                assertEquals(1, controller.search(within).getData().getTotal());
                String lookup = "{\"docId\":1,\"keyword\":\"新章\"}";
                assertEquals(1, JSONUtil.parseObj(search.call(lookup, guest)).getInt("totalChapters"));
                sql.execute("UPDATE dm_doc_user SET deleted=true WHERE user_id='guest'");
                session.clearCache();
                assertThrows(UserNoPermissionException.class, () -> search.call(lookup, guest));
                assertThrows(UserNoPermissionException.class, () -> read.call("{\"chapterId\":12}", guest));
                assertEquals(0, JSONUtil.parseObj(search.call("{}", guest)).getInt("chapterCount"));
                restoreContext("guest");
                assertEquals(0, controller.search(q).getData().getTotal());
                assertThrows(UserNoPermissionException.class, () -> controller.search(within));
                sql.execute("UPDATE dm_doc SET share_code='public1', is_public=true WHERE id=1");
                session.clearCache();
                BaseContextHandler.setTenantId("x");
                within.setDocId(3);
                within.setScope(DocSearchReqVo.Scope.DOC);
                assertThrows(BuzzException.class, () -> controller.outSearch("missing", within));
                var shared = controller.outSearch("public1", within).getData();
                assertEquals(1, shared.getTotal());
                assertEquals(11, shared.getRows().get(0).getChapterId());
                assertEquals("x", BaseContextHandler.getTenantId());
                sql.execute("UPDATE dm_doc SET is_public=false WHERE id=1");
                session.clearCache();
                assertThrows(BuzzException.class, () -> controller.outSearch("public1", within));
                BaseContextHandler.setTenantId("t");
                BaseContextHandler.setUserId("me");
                for (int i = 100; i < 131; i++) {
                    sql.addBatch("INSERT INTO dm_doc_chapter (id,doc_id,parent_id,name,crt_user,crt_name) VALUES ("
                            + i + ",1,0,'分页验证','me','A')");
                }
                sql.executeBatch();
                session.clearCache();
                var capped = JSONUtil.parseObj(search.call("{\"docId\":1,\"keyword\":\"分页验证\",\"limit\":99}", me));
                assertEquals(31, capped.getInt("totalChapters"));
                assertEquals(30, capped.getJSONArray("chapters").size());
                assertTrue(capped.getBool("truncated"));
                restoreContext("me");
                sql.execute("UPDATE dm_doc SET deleted=true WHERE id=1");
                session.clearCache();
                assertEquals(0, controller.search(q).getData().getTotal());
                assertEquals(0, JSONUtil.parseObj(search.call("{}", me)).getInt("chapterCount"));
            }
        } finally {
            BaseContextHandler.remove();
        }
    }

    private ToolContext context(String user) {
        return new ToolContext(AgentSecurityContext.builder().runId("doc-test").agentId(3)
                .executionMode(AgentSecurityContext.MODE_PORTAL).authenticated(true)
                .userId(user).tenantId("t").build().toToolContextMap());
    }

    // 工具执行结束会清理线程上下文，后续业务调用重新设置登录用户。
    private void restoreContext(String user) {
        BaseContextHandler.setTenantId("t");
        BaseContextHandler.setUserId(user);
        BaseContextHandler.setName("A");
        BaseContextHandler.setLogin(true);
    }
}
