package com.faber.api.dm.doc.biz;

import com.faber.api.dm.doc.entity.DocChapterDetail;
import com.faber.api.dm.doc.mapper.DocChapterDetailMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.jsoup.Jsoup;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Order(2) // DbInitRunner 完成模块升级后回填
public class DocSearchText implements CommandLineRunner {
    private final DocChapterDetailMapper mapper;
    private final boolean supported;
    private volatile boolean ready;

    public DocSearchText(DocChapterDetailMapper mapper, SqlSessionFactory factory) {
        this.mapper = mapper;
        String db = factory.getConfiguration().getDatabaseId();
        supported = "mysql".equals(db) || "postgre".equals(db);
    }

    boolean isReady() {
        return ready;
    }

    String extract(String content) {
        return ready && content != null ? Jsoup.parse(content).text() : null;
    }

    @Override
    public void run(String... args) {
        ready = supported && mapper.hasSearchColumn();
        if (!ready) return;
        int afterId = 0;
        while (true) {
            List<DocChapterDetail> batch = mapper.pendingText(afterId);
            if (batch.isEmpty()) return;
            for (DocChapterDetail row : batch) {
                mapper.fillText(row.getId(), extract(row.getContent()));
                afterId = row.getId();
            }
        }
    }
}
