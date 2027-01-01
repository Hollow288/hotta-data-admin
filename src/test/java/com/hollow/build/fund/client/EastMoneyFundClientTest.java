package com.hollow.build.fund.client;

import com.hollow.build.fund.FundPeriodRank;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EastMoneyFundClientTest {

    @Test
    void parseJdzfPeriodRanksShouldExtractAllPeriodsAndHandlePlaceholders() {
        String sample = "var apidata={ content:\"<div class='jdzfnew'>"
                + "<ul class='fcol'><li class='title'></li><li>涨幅</li><li>同类平均</li><li>沪深300</li><li>同类排名</li><li>排名变动</li></ul>"
                + "<ul><li class='title'>今年来</li><li class='tor red bold'>2.98%</li><li class='tor grn bold'>-6.92%</li><li class='tor grn bold'>-13.91%</li><li class='tlpm'>147<font class='gray'>|</font>354</li><li class='pmbd'>3<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近1周</li><li class='tor grn bold'>-0.69%</li><li class='tor grn bold'>-0.87%</li><li class='tor red bold'>1.43%</li><li class='tlpm'>143<font class='gray'>|</font>410</li><li class='pmbd'>27<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近1月</li><li class='tor grn bold'>-0.28%</li><li class='tor grn bold'>-0.63%</li><li class='tor grn bold'>-3.12%</li><li class='tlpm'>214<font class='gray'>|</font>405</li><li class='pmbd'>29<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近3月</li><li class='tor grn bold'>-4.43%</li><li class='tor grn bold'>-7.56%</li><li class='tor grn bold'>-8.53%</li><li class='tlpm'>111<font class='gray'>|</font>363</li><li class='pmbd'>---</li></ul>"
                + "<ul><li class='title'>近6月</li><li class='tor grn bold'>-3.40%</li><li class='tor grn bold'>-5.62%</li><li class='tor grn bold'>-19.95%</li><li class='tlpm'>148<font class='gray'>|</font>362</li><li class='pmbd'>15<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近1年</li><li class='tor red bold'>2.21%</li><li class='tor grn bold'>-7.70%</li><li class='tor grn bold'>-13.91%</li><li class='tlpm'>148<font class='gray'>|</font>354</li><li class='pmbd'>9<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近2年</li><li class='tor red bold'>15.86%</li><li class='tor red bold'>11.98%</li><li class='tor red bold'>1.29%</li><li class='tlpm'>190<font class='gray'>|</font>325</li><li class='pmbd'>4<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近3年</li><li class='tor red bold'>40.70%</li><li class='tor red bold'>29.57%</li><li class='tor red bold'>16.17%</li><li class='tlpm'>111<font class='gray'>|</font>270</li><li class='pmbd'>2<font class='grn'>↓</font></li></ul>"
                + "<ul><li class='title'>近5年</li><li class='tor grn bold'>---</li><li class='tor red bold'>26.14%</li><li class='tor grn bold'>-19.32%</li><li class='tlpm'>---<font class='gray'>|</font>140</li><li class='pmbd'>---</li></ul>"
                + "<ul class='last'><li class='title'>成立来</li><li class='tor red bold'>61.73%</li><li class='tlpm'>---</li><li class='tlpm'>---</li><li class='tlpm'>---</li><li class='pmbd'>---</li></ul>"
                + "</div>\"};";

        List<FundPeriodRank> ranks = EastMoneyFundClient.parseJdzfPeriodRanks("017641", sample);
        assertEquals(10, ranks.size());

        Map<String, FundPeriodRank> byCode = ranks.stream()
                .collect(Collectors.toMap(FundPeriodRank::getPeriodCode, Function.identity()));

        FundPeriodRank week = byCode.get("Z");
        assertNotNull(week);
        assertEquals("017641", week.getFundCode());
        assertEquals("近1周", week.getPeriodName());
        assertEquals(new BigDecimal("-0.69"), week.getFundReturn());
        assertEquals(new BigDecimal("-0.87"), week.getSimilarAverageReturn());
        assertEquals(new BigDecimal("1.43"), week.getBenchmarkReturn());
        assertEquals(143, week.getRankNo());
        assertEquals(410, week.getRankTotal());

        FundPeriodRank fiveYear = byCode.get("5N");
        assertNotNull(fiveYear);
        assertNull(fiveYear.getFundReturn());
        assertEquals(new BigDecimal("26.14"), fiveYear.getSimilarAverageReturn());
        assertNull(fiveYear.getRankNo());
        assertEquals(140, fiveYear.getRankTotal());

        FundPeriodRank sinceEst = byCode.get("LN");
        assertNotNull(sinceEst);
        assertEquals("成立以来", sinceEst.getPeriodName());
        assertEquals(new BigDecimal("61.73"), sinceEst.getFundReturn());
        assertNull(sinceEst.getSimilarAverageReturn());
        assertNull(sinceEst.getBenchmarkReturn());
        assertNull(sinceEst.getRankNo());
        assertNull(sinceEst.getRankTotal());

        FundPeriodRank ytd = byCode.get("JN");
        assertNotNull(ytd);
        assertEquals("今年以来", ytd.getPeriodName());
        assertEquals(new BigDecimal("2.98"), ytd.getFundReturn());
    }

    @Test
    void parseJdzfPeriodRanksShouldReturnEmptyOnInvalidOrAllBlankBody() {
        assertTrue(EastMoneyFundClient.parseJdzfPeriodRanks("270042", null).isEmpty());
        assertTrue(EastMoneyFundClient.parseJdzfPeriodRanks("270042", "").isEmpty());
        assertTrue(EastMoneyFundClient.parseJdzfPeriodRanks("270042", "var apidata={ content:\"\"};").isEmpty());

        String allPlaceholder = "var apidata={ content:\"<div class='jdzfnew'>"
                + "<ul><li class='title'>近1周</li><li>---</li><li>---</li><li>---</li><li>---</li></ul>"
                + "</div>\"};";
        assertTrue(EastMoneyFundClient.parseJdzfPeriodRanks("270042", allPlaceholder).isEmpty());
    }

    @Test
    void isAntiBotFlaggedShouldDetectNonZeroXDataFlagHeader() {
        HttpResponse<?> flagged = mock(HttpResponse.class);
        when(flagged.headers()).thenReturn(HttpHeaders.of(Map.of("X-Data-Flag", List.of("1")), (a, b) -> true));
        assertTrue(EastMoneyFundClient.isAntiBotFlagged(flagged));

        HttpResponse<?> zero = mock(HttpResponse.class);
        when(zero.headers()).thenReturn(HttpHeaders.of(Map.of("X-Data-Flag", List.of("0")), (a, b) -> true));
        assertFalse(EastMoneyFundClient.isAntiBotFlagged(zero));

        HttpResponse<?> absent = mock(HttpResponse.class);
        when(absent.headers()).thenReturn(HttpHeaders.of(Map.of(), (a, b) -> true));
        assertFalse(EastMoneyFundClient.isAntiBotFlagged(absent));
    }
}
