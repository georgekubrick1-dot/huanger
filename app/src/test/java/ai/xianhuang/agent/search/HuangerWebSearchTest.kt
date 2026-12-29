package ai.xianhuang.agent.search

import ai.xianhuang.agent.core.general.SearchHit
import ai.xianhuang.agent.core.general.SearchOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class HuangerWebSearchTest {
    @Test fun parsesResultsAndSkipsEntriesWithoutUrl() {
        val out = HuangerWebSearch.parse(200, """{"results":[
            {"title":"A","url":"https://a.com/1","snippet":"s","site":"A站","publishedAt":"2026-11-10"},
            {"title":"no url"},
            {"url":"https://b.com","snippet":null}]}""")
        assertEquals(SearchOutcome.Ok(listOf(
            SearchHit("A", "https://a.com/1", "s", "A站", "2026-11-10"),
            SearchHit("https://b.com", "https://b.com", "", null, null),
        )), out)
    }

    @Test fun mapsGatewayErrorCodes() {
        assertEquals(SearchOutcome.Failed("out_of_credits", "积分不足"),
            HuangerWebSearch.parse(402, """{"error":{"code":"out_of_credits","message":"积分不足"}}"""))
        assertEquals(SearchOutcome.Failed("http_404", "HTTP 404"), HuangerWebSearch.parse(404, "<html>"))
    }
}
