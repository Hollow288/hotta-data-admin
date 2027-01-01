package com.hollow.build.fund.client;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.hollow.build.fund.FundNav;
import com.hollow.build.fund.FundPeriodRank;
import com.hollow.build.fund.FundProfile;
import com.hollow.build.fund.config.FundConfigurationProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 东方财富/天天基金公开接口客户端。
 * <p>
 * 负责四件事：
 * <ol>
 *   <li>{@link #searchFund(String)} —— 校验基金代码是否存在并取名称/类型（搜索接口）；</li>
 *   <li>{@link #fetchNavHistory(String, int, int)} —— 拉取官方历史真实净值（lsjz 接口，需带 Referer）；</li>
 *   <li>{@link #fetchProfile(String)} —— 拉取基金画像（pingzhongdata，JS 文件，正则提取阶段涨幅/排名/规模/经理）；</li>
 *   <li>{@link #fetchPeriodRanks(String)} —— 拉取阶段涨幅与同类排名（网页版 F10 jdzf 接口）。</li>
 * </ol>
 * 均为非官方接口，调用方需自行处理失败与限流。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EastMoneyFundClient {

    /** 国内接口，不走代理，独立短连接超时（参照 OcrRemoteClient 的 static HttpClient 写法）。 */
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    /** 常规浏览器 UA，部分接口对空 UA 会拒绝。 */
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";

    /** 基金搜索/联想接口（用于校验代码 + 取名称、类型）。 */
    private static final String SEARCH_URL = "https://fundsuggest.eastmoney.com/FundSearch/api/FundSearchAPI.ashx?m=1&key=";

    /** 历史净值接口（官方真实净值，必须带 Referer）。 */
    private static final String LSJZ_URL = "https://api.fund.eastmoney.com/f10/lsjz";

    /** 基金画像数据接口（JS 文件，含阶段涨幅/排名/规模/经理等）。 */
    private static final String PINGZHONG_URL = "https://fund.eastmoney.com/pingzhongdata/";

    /** 基金阶段涨幅与同类排名接口（网页版 F10 jdzf，替代已触发反爬假数据的移动端 FundMNPeriodIncrease）。 */
    private static final String JDZF_URL = "https://fundf10.eastmoney.com/FundArchivesDatas.aspx?type=jdzf&code=";

    private static final Pattern UL_PATTERN =
            Pattern.compile("<ul\\b[^>]*>(.*?)</ul>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LI_PATTERN =
            Pattern.compile("<li\\b[^>]*>(.*?)</li>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    private final FundConfigurationProperties fundConfig;

    /**
     * 按基金代码精确查询基金基本信息，用于添加监控时校验代码并自动取名称/类型。
     *
     * @param code 基金代码
     * @return 匹配到的基金基本信息；代码不存在或调用失败返回 {@code null}
     */
    public FundBasic searchFund(String code) {
        try {
            URI uri = URI.create(SEARCH_URL + URLEncoder.encode(code, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .header("User-Agent", USER_AGENT)
                    .timeout(Duration.ofSeconds(fundConfig.getRequestTimeoutSeconds()))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("基金搜索接口异常状态码: {}, code={}", resp.statusCode(), code);
                return null;
            }
            JSONObject root = JSON.parseObject(resp.body());
            JSONArray datas = root == null ? null : root.getJSONArray("Datas");
            if (datas == null || datas.isEmpty()) {
                return null;
            }
            // 搜索可能返回多个候选，取代码精确匹配的那一条
            for (int i = 0; i < datas.size(); i++) {
                JSONObject item = datas.getJSONObject(i);
                if (item != null && code.equals(item.getString("CODE"))) {
                    String name = item.getString("NAME");
                    String type = null;
                    JSONObject base = item.getJSONObject("FundBaseInfo");
                    if (base != null) {
                        type = base.getString("FTYPE");
                    }
                    return new FundBasic(code, name, type);
                }
            }
            return null;
        } catch (Exception e) {
            log.error("调用基金搜索接口失败 code={}", code, e);
            return null;
        }
    }

    /**
     * 拉取一页历史净值（按日期倒序，第 1 页是最新的）。
     *
     * @param code      基金代码
     * @param pageIndex 页码（从 1 开始）
     * @param pageSize  每页条数
     * @return 该页净值列表（已转为 {@link FundNav}，仅填充业务字段）与总条数
     * @throws Exception 网络异常或接口返回非 200 时抛出，交由上层处理/重试
     */
    public NavPage fetchNavHistory(String code, int pageIndex, int pageSize) throws Exception {
        String url = LSJZ_URL
                + "?fundCode=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
                + "&pageIndex=" + pageIndex
                + "&pageSize=" + pageSize;
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("User-Agent", USER_AGENT)
                .header("Referer", fundConfig.getEastmoneyReferer())
                .timeout(Duration.ofSeconds(fundConfig.getRequestTimeoutSeconds()))
                .GET()
                .build();
        HttpResponse<String> resp = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("历史净值接口异常状态码: " + resp.statusCode() + ", code=" + code);
        }
        if (isAntiBotFlagged(resp)) {
            throw new IllegalStateException("历史净值接口返回反爬标记 X-Data-Flag, code=" + code);
        }

        JSONObject root = JSON.parseObject(resp.body());
        if (root == null) {
            throw new IllegalStateException("历史净值接口返回为空, code=" + code);
        }
        int total = root.getIntValue("TotalCount");
        JSONObject data = root.getJSONObject("Data");
        List<FundNav> list = new ArrayList<>();
        if (data != null) {
            JSONArray arr = data.getJSONArray("LSJZList");
            if (arr != null) {
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject item = arr.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    BigDecimal unitNav = parseDecimal(item.getString("DWJZ"));
                    if (unitNav == null) {
                        continue; // 没有单位净值的记录跳过（如货币基金/异常行）
                    }
                    FundNav nav = new FundNav();
                    nav.setFundCode(code);
                    nav.setNavDate(LocalDate.parse(item.getString("FSRQ")));
                    nav.setUnitNav(unitNav);
                    nav.setAccNav(parseDecimal(item.getString("LJJZ")));
                    nav.setGrowthRate(parseDecimal(item.getString("JZZZL")));
                    list.add(nav);
                }
            }
        }
        return new NavPage(list, total);
    }

    /**
     * 拉取基金画像（pingzhongdata）。该接口是 JS 文件，通过标量正则 + 括号配对提取 JSON 块解析。
     *
     * @param code 基金代码
     * @return 画像快照；调用或解析失败返回 {@code null}
     */
    public FundProfile fetchProfile(String code) {
        try {
            URI uri = URI.create(PINGZHONG_URL + URLEncoder.encode(code, StandardCharsets.UTF_8) + ".js");
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", fundConfig.getEastmoneyReferer())
                    .timeout(Duration.ofSeconds(fundConfig.getRequestTimeoutSeconds()))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("pingzhongdata 异常状态码: {}, code={}", resp.statusCode(), code);
                return null;
            }
            if (isAntiBotFlagged(resp)) {
                log.error("pingzhongdata 返回反爬标记 X-Data-Flag，已拒绝入库 code={}", code);
                return null;
            }
            String body = resp.body();

            String returnedCode = extractScalar(body, "var fS_code");
            if (returnedCode != null && !returnedCode.isBlank() && !code.equals(returnedCode)) {
                log.error("pingzhongdata 返回基金代码不匹配，疑似反爬/错配响应，已拒绝入库 expected={} actual={}",
                        code, returnedCode);
                return null;
            }

            FundProfile p = new FundProfile();
            p.setFundCode(code);
            // 阶段涨幅：syl_1y=近1月, syl_3y=近3月, syl_6y=近6月, syl_1n=近1年
            p.setReturn1m(parseDecimal(extractScalar(body, "var syl_1y")));
            p.setReturn3m(parseDecimal(extractScalar(body, "var syl_3y")));
            p.setReturn6m(parseDecimal(extractScalar(body, "var syl_6y")));
            p.setReturn1y(parseDecimal(extractScalar(body, "var syl_1n")));
            p.setBuyRate(parseDecimal(extractScalar(body, "var fund_Rate")));
            p.setMinBuy(parseDecimal(extractScalar(body, "var fund_minsg")));

            // 同类排名百分位：走势最后一个点的值
            String simJson = extractBracketJson(body, "var Data_rateInSimilarPersent");
            if (simJson != null) {
                JSONArray arr = JSON.parseArray(simJson);
                if (arr != null && !arr.isEmpty()) {
                    JSONArray last = arr.getJSONArray(arr.size() - 1);
                    if (last != null && last.size() >= 2) {
                        p.setSimilarPercent(last.getBigDecimal(1));
                    }
                }
            }

            // 规模：series 最后一个 y + categories 最后一个季度末日期
            String scaleJson = extractBracketJson(body, "var Data_fluctuationScale");
            if (scaleJson != null) {
                JSONObject obj = JSON.parseObject(scaleJson);
                JSONArray series = obj.getJSONArray("series");
                JSONArray cats = obj.getJSONArray("categories");
                if (series != null && !series.isEmpty()) {
                    JSONObject lastS = series.getJSONObject(series.size() - 1);
                    if (lastS != null) {
                        p.setFundScale(lastS.getBigDecimal("y"));
                    }
                }
                if (cats != null && !cats.isEmpty()) {
                    String d = cats.getString(cats.size() - 1);
                    if (d != null && !d.isBlank()) {
                        try {
                            p.setScaleDate(LocalDate.parse(d));
                        } catch (Exception ignore) {
                            // 日期格式异常忽略
                        }
                    }
                }
            }

            // 基金经理：取第一个
            String mgrJson = extractBracketJson(body, "var Data_currentFundManager");
            if (mgrJson != null) {
                JSONArray arr = JSON.parseArray(mgrJson);
                if (arr != null && !arr.isEmpty()) {
                    JSONObject m = arr.getJSONObject(0);
                    if (m != null) {
                        p.setManagerName(m.getString("name"));
                        p.setManagerStar(m.getInteger("star"));
                        p.setManagerWorkTime(m.getString("workTime"));
                        p.setManagerSize(m.getString("fundSize"));
                        JSONObject power = m.getJSONObject("power");
                        if (power != null) {
                            p.setManagerScore(parseDecimal(power.getString("avr")));
                        }
                    }
                }
            }
            return p;
        } catch (Exception e) {
            log.error("拉取 pingzhongdata 失败 code={}", code, e);
            return null;
        }
    }

    /**
     * 拉取阶段收益、同类平均、沪深300对比与同类排名（东方财富网页版 F10 jdzf 接口）。
     *
     * @param code 基金代码
     * @return 阶段排名列表；调用或解析失败返回空列表
     */
    public List<FundPeriodRank> fetchPeriodRanks(String code) {
        try {
            String encoded = URLEncoder.encode(code, StandardCharsets.UTF_8);
            URI uri = URI.create(JDZF_URL + encoded);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", "https://fundf10.eastmoney.com/jdzf_" + encoded + ".html")
                    .timeout(Duration.ofSeconds(fundConfig.getRequestTimeoutSeconds()))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("阶段排名接口异常状态码: {}, code={}", resp.statusCode(), code);
                return List.of();
            }
            if (isAntiBotFlagged(resp)) {
                log.error("阶段排名接口返回反爬标记 X-Data-Flag，已拒绝入库 code={}", code);
                return List.of();
            }

            List<FundPeriodRank> list = parseJdzfPeriodRanks(code, resp.body());
            if (list.isEmpty()) {
                log.warn("阶段排名接口无有效数据 code={} body={}", code, bodySnippet(resp.body()));
            }
            return list;
        } catch (Exception e) {
            log.error("拉取阶段排名失败 code={}", code, e);
            return List.of();
        }
    }

    /**
     * 解析 F10 {@code type=jdzf} 返回的 {@code var apidata={ content:"..." };} HTML 片段。
     */
    static List<FundPeriodRank> parseJdzfPeriodRanks(String code, String body) {
        String html = extractJdzfContent(body);
        if (html == null || html.isBlank()) {
            return List.of();
        }

        List<FundPeriodRank> list = new ArrayList<>();
        Matcher ulMatcher = UL_PATTERN.matcher(html);
        while (ulMatcher.find()) {
            String ulInner = ulMatcher.group(1);
            List<String> cells = new ArrayList<>();
            Matcher liMatcher = LI_PATTERN.matcher(ulInner);
            while (liMatcher.find()) {
                cells.add(stripHtml(liMatcher.group(1)));
            }
            if (cells.size() < 5) {
                continue;
            }
            String periodCode = periodCodeFromTitle(cells.get(0));
            if (periodCode == null) {
                continue;
            }

            FundPeriodRank rank = new FundPeriodRank();
            rank.setFundCode(code);
            rank.setPeriodCode(periodCode);
            rank.setPeriodName(periodName(periodCode));
            rank.setFundReturn(parsePercent(cells.get(1)));
            rank.setSimilarAverageReturn(parsePercent(cells.get(2)));
            rank.setBenchmarkReturn(parsePercent(cells.get(3)));
            fillRank(rank, cells.get(4));
            list.add(rank);
        }
        boolean hasAnyReturn = list.stream().anyMatch(r -> r.getFundReturn() != null);
        return hasAnyReturn ? list : List.of();
    }

    /**
     * 检查东方财富响应头是否带有反爬假数据标记（如 {@code X-Data-Flag: 1}）。
     */
    static boolean isAntiBotFlagged(HttpResponse<?> resp) {
        if (resp == null || resp.headers() == null) {
            return false;
        }
        return resp.headers().firstValue("X-Data-Flag")
                .map(String::trim)
                .filter(v -> !v.isEmpty() && !"0".equals(v))
                .isPresent();
    }

    /**
     * 提取 {@code var X = "value";} 或 {@code var X = value;} 形式的标量值。
     *
     * @param content JS 文本
     * @param varDecl 变量声明前缀，如 {@code "var syl_1n"}
     * @return 标量字符串，未找到返回 {@code null}
     */
    private static String extractScalar(String content, String varDecl) {
        Matcher m = Pattern.compile(Pattern.quote(varDecl) + "\\s*=\\s*\"?([^\";]*)\"?\\s*;").matcher(content);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String extractJdzfContent(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        int keyIdx = body.indexOf("content");
        if (keyIdx < 0) {
            return null;
        }
        int colonIdx = body.indexOf(':', keyIdx + "content".length());
        if (colonIdx < 0) {
            return null;
        }
        int start = -1;
        for (int i = colonIdx + 1; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"') {
                start = i + 1;
                break;
            }
            if (!Character.isWhitespace(c)) {
                return null;
            }
        }
        if (start < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder(body.length() - start);
        for (int i = start; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length()) {
                sb.append(body.charAt(++i));
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private static String stripHtml(String fragment) {
        if (fragment == null) {
            return "";
        }
        return HTML_TAG_PATTERN.matcher(fragment).replaceAll("").replace("&nbsp;", " ").trim();
    }

    private static BigDecimal parsePercent(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace("%", "").trim();
        if (cleaned.isEmpty() || "---".equals(cleaned) || "--".equals(cleaned)) {
            return null;
        }
        return parseDecimal(cleaned);
    }

    private static void fillRank(FundPeriodRank rank, String rankText) {
        if (rankText == null) {
            return;
        }
        String text = rankText.trim();
        int sep = text.indexOf('|');
        if (sep < 0) {
            sep = text.indexOf('/');
        }
        if (sep < 0) {
            return;
        }
        rank.setRankNo(parseInteger(text.substring(0, sep)));
        rank.setRankTotal(parseInteger(text.substring(sep + 1)));
    }

    private static String periodCodeFromTitle(String title) {
        if (title == null) {
            return null;
        }
        return switch (title.trim()) {
            case "近1周" -> "Z";
            case "近1月" -> "Y";
            case "近3月" -> "3Y";
            case "近6月" -> "6Y";
            case "近1年" -> "1N";
            case "近2年" -> "2N";
            case "近3年" -> "3N";
            case "近5年" -> "5N";
            case "今年来", "今年以来" -> "JN";
            case "成立来", "成立以来" -> "LN";
            default -> null;
        };
    }

    private static String bodySnippet(String body) {
        if (body == null) {
            return null;
        }
        String text = body.replace('\r', ' ').replace('\n', ' ').trim();
        return text.length() <= 500 ? text : text.substring(0, 500);
    }

    private static String periodName(String code) {
        return switch (code) {
            case "Z" -> "近1周";
            case "Y" -> "近1月";
            case "3Y" -> "近3月";
            case "6Y" -> "近6月";
            case "1N" -> "近1年";
            case "2N" -> "近2年";
            case "3N" -> "近3年";
            case "5N" -> "近5年";
            case "JN" -> "今年以来";
            case "LN" -> "成立以来";
            default -> code;
        };
    }

    /**
     * 从 {@code var X = [...]} 或 {@code var X = {...}} 中提取完整的 JSON 数组/对象（按括号配对，
     * 正确处理嵌套与字符串内的括号）。
     *
     * @param content JS 文本
     * @param varDecl 变量声明前缀，如 {@code "var Data_currentFundManager"}
     * @return JSON 片段字符串，未找到返回 {@code null}
     */
    private static String extractBracketJson(String content, String varDecl) {
        int idx = content.indexOf(varDecl);
        if (idx < 0) {
            return null;
        }
        int eq = content.indexOf('=', idx);
        if (eq < 0) {
            return null;
        }
        int start = -1;
        char open = 0;
        char close = 0;
        for (int i = eq + 1; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '[' || c == '{') {
                start = i;
                open = c;
                close = (c == '[') ? ']' : '}';
                break;
            }
            if (!Character.isWhitespace(c)) {
                return null; // 不是数组/对象（标量），交给 extractScalar
            }
        }
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inStr = false;
        char quote = 0;
        for (int i = start; i < content.length(); i++) {
            char c = content.charAt(i);
            if (inStr) {
                if (c == quote && content.charAt(i - 1) != '\\') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                inStr = true;
                quote = c;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return content.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    /**
     * 把接口返回的字符串安全转为 {@link BigDecimal}，空串/非数字返回 {@code null}。
     */
    private static BigDecimal parseDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseInteger(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 基金基本信息。
     *
     * @param code 基金代码
     * @param name 基金名称
     * @param type 基金类型（可能为 null）
     */
    public record FundBasic(String code, String name, String type) {
    }

    /**
     * 一页历史净值结果。
     *
     * @param list       本页净值列表
     * @param totalCount 该基金历史净值总条数
     */
    public record NavPage(List<FundNav> list, int totalCount) {
    }
}
