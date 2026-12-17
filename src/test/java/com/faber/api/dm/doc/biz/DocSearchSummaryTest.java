package com.faber.api.dm.doc.biz;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class DocSearchSummaryTest {
    @Test
    void matchesOnOriginalTextAndPreservesSurrogatePairs() {
        String excerpt = "😀" + "a".repeat(39) + "查询" + "b".repeat(117) + "😀";
        Pattern term = Pattern.compile("查询");
        assertEquals("…" + excerpt + "…", DocSearchBiz.summary("İ".repeat(200) + excerpt + "更多", term));
        assertNull(DocSearchBiz.summary("无关文本", term));
    }
}
