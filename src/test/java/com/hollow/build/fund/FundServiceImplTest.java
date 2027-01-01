package com.hollow.build.fund;

import com.hollow.build.fund.client.EastMoneyFundClient;
import com.hollow.build.fund.config.FundConfigurationProperties;
import com.hollow.build.fund.dto.FundSnapshotSyncResultDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class FundServiceImplTest {

    private FundMapper fundMapper;
    private EastMoneyFundClient client;
    private FundServiceImpl service;

    @BeforeEach
    void setUp() {
        fundMapper = mock(FundMapper.class);
        client = mock(EastMoneyFundClient.class);
        service = new FundServiceImpl(fundMapper, client, new FundConfigurationProperties());
    }

    @Test
    void syncAllLatestShouldBlockBatchWhenMultipleFundsReturnIdenticalHoneypotRanks() throws Exception {
        Fund f1 = fund("270042");
        Fund f2 = fund("007520");
        when(fundMapper.selectEnabledList()).thenReturn(List.of(f1, f2));
        when(fundMapper.selectMaxNavDate(anyString())).thenReturn(LocalDate.of(2026, 12, 30));
        when(client.fetchNavHistory(anyString(), anyInt(), anyInt()))
                .thenReturn(new EastMoneyFundClient.NavPage(List.of(), 0));
        when(client.fetchProfile("270042")).thenReturn(profile("270042", "1.68", "-10.15", "-11.27", "1.65"));
        when(client.fetchProfile("007520")).thenReturn(profile("007520", "-0.58", "-1.40", "-0.81", "1.40"));

        // 两只完全不同的基金却返回一模一样的蜜罐阶段排名
        when(client.fetchPeriodRanks("270042")).thenReturn(honeypotRanks("270042"));
        when(client.fetchPeriodRanks("007520")).thenReturn(honeypotRanks("007520"));

        service.syncAllLatest();

        verify(fundMapper, never()).batchUpsertPeriodRank(any());
    }

    @Test
    void syncAllLatestShouldSaveDistinctConsistentRanksAndFillAsOf() throws Exception {
        Fund f1 = fund("270042");
        Fund f2 = fund("007520");
        when(fundMapper.selectEnabledList()).thenReturn(List.of(f1, f2));
        when(fundMapper.selectMaxNavDate("270042")).thenReturn(LocalDate.of(2026, 12, 30));
        when(fundMapper.selectMaxNavDate("007520")).thenReturn(LocalDate.of(2026, 12, 31));
        when(fundMapper.selectPeriodRanksByCode(anyString())).thenReturn(List.of());
        when(fundMapper.selectNavByCodeAndRange(anyString(), any())).thenReturn(List.of());
        when(client.fetchNavHistory(anyString(), anyInt(), anyInt()))
                .thenReturn(new EastMoneyFundClient.NavPage(List.of(), 0));

        when(client.fetchProfile("270042")).thenReturn(profile("270042", "1.68", "-10.15", "-11.27", "1.65"));
        when(client.fetchProfile("007520")).thenReturn(profile("007520", "-0.58", "-1.40", "-0.81", "1.40"));

        List<FundPeriodRank> ranks1 = List.of(
                rank("270042", "Z", "-1.26", 262, 410),
                rank("270042", "Y", "1.68", 107, 405),
                rank("270042", "3Y", "-10.15", 226, 363),
                rank("270042", "6Y", "-11.27", 258, 362),
                rank("270042", "1N", "1.65", 165, 354)
        );
        List<FundPeriodRank> ranks2 = List.of(
                rank("007520", "Z", "-0.11", 2283, 2353),
                rank("007520", "Y", "-0.58", 2530, 2572),
                rank("007520", "3Y", "-1.40", 2434, 2473),
                rank("007520", "6Y", "-0.81", 2406, 2448),
                rank("007520", "1N", "1.40", 2229, 2425)
        );
        when(client.fetchPeriodRanks("270042")).thenReturn(ranks1);
        when(client.fetchPeriodRanks("007520")).thenReturn(ranks2);

        service.syncAllLatest();

        verify(fundMapper).batchUpsertPeriodRank(ranks1);
        verify(fundMapper).batchUpsertPeriodRank(ranks2);
        assertEquals(LocalDate.of(2026, 12, 30), ranks1.get(0).getAsOf());
        assertEquals(LocalDate.of(2026, 12, 31), ranks2.get(0).getAsOf());
    }

    @Test
    void syncSnapshotShouldRejectWhenMatchingAnotherFundInDatabase() {
        when(fundMapper.selectByCode("270042")).thenReturn(fund("270042"));
        when(fundMapper.selectEnabledList()).thenReturn(List.of(fund("270042"), fund("007520")));
        when(fundMapper.selectPeriodRanksByCode("007520")).thenReturn(honeypotRanks("007520"));
        when(client.fetchPeriodRanks("270042")).thenReturn(honeypotRanks("270042"));

        FundSnapshotSyncResultDto result = service.syncSnapshot("270042");

        assertNotNull(result);
        assertEquals(0, result.getPeriodRankCount());
        assertNotNull(result.getNote());
        verify(fundMapper, never()).batchUpsertPeriodRank(any());
    }

    @Test
    void isConsistentWithProfileShouldBlockHoneypotAndAllowSmallLag() {
        FundProfile nasdaqProfile = profile("270042", "1.68", "-10.15", "-11.27", "1.65");
        FundProfile bondProfile = profile("007520", "-0.58", "-1.40", "-0.81", "1.40");

        // 蜜罐数据（6Y 偏差 10.07%，纯债 3Y 偏差 5.22%）应被拦截
        assertFalse(FundServiceImpl.isConsistentWithProfile(
                "270042", honeypotRanks("270042"), nasdaqProfile, new BigDecimal("0.74")));
        assertFalse(FundServiceImpl.isConsistentWithProfile(
                "007520", honeypotRanks("007520"), bondProfile, new BigDecimal("0.04")));

        // 正常一致数据放行
        List<FundPeriodRank> exact = List.of(
                rank("270042", "Y", "1.68", 107, 405),
                rank("270042", "3Y", "-10.15", 226, 363),
                rank("270042", "6Y", "-11.27", 258, 362),
                rank("270042", "1N", "1.65", 165, 354)
        );
        assertTrue(FundServiceImpl.isConsistentWithProfile(
                "270042", exact, nasdaqProfile, new BigDecimal("0.74")));

        // 两接口偶发 1 个交易日错位（全阶段平移 ~2%）放行
        List<FundPeriodRank> oneDayLag = List.of(
                rank("270042", "Y", "3.48", 100, 405),
                rank("270042", "3Y", "-8.35", 210, 363),
                rank("270042", "6Y", "-9.47", 240, 362),
                rank("270042", "1N", "3.45", 150, 354)
        );
        assertTrue(FundServiceImpl.isConsistentWithProfile(
                "270042", oneDayLag, nasdaqProfile, new BigDecimal("2.10")));
    }

    private static Fund fund(String code) {
        Fund f = new Fund();
        f.setFundCode(code);
        f.setEnabled(1);
        return f;
    }

    private static FundProfile profile(String code, String r1m, String r3m, String r6m, String r1y) {
        FundProfile p = new FundProfile();
        p.setFundCode(code);
        p.setReturn1m(new BigDecimal(r1m));
        p.setReturn3m(new BigDecimal(r3m));
        p.setReturn6m(new BigDecimal(r6m));
        p.setReturn1y(new BigDecimal(r1y));
        return p;
    }

    private static List<FundPeriodRank> honeypotRanks(String code) {
        return List.of(
                rank(code, "Z", "0.60", 104, 404),
                rank(code, "Y", "2.19", 119, 360),
                rank(code, "3Y", "-6.62", 117, 358),
                rank(code, "6Y", "-1.20", 142, 357),
                rank(code, "1N", "1.12", 168, 349)
        );
    }

    private static FundPeriodRank rank(String code, String periodCode, String ret, int rankNo, int rankTotal) {
        FundPeriodRank r = new FundPeriodRank();
        r.setFundCode(code);
        r.setPeriodCode(periodCode);
        r.setFundReturn(new BigDecimal(ret));
        r.setRankNo(rankNo);
        r.setRankTotal(rankTotal);
        return r;
    }
}
