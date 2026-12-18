package cn.imlaomi.cloud.calendar.service;

import static cn.imlaomi.cloud.calendar.dto.Weekly.*;

import cn.imlaomi.cloud.calendar.client.*;
import cn.imlaomi.cloud.calendar.dao.CalendarStateDao;
import cn.imlaomi.cloud.calendar.dto.CalendarData;
import cn.imlaomi.cloud.calendar.util.CalendarJson;
import cn.imlaomi.cloud.common.dto.WeeklySources;
import cn.imlaomi.cloud.common.dto.WeeklySources.*;
import cn.imlaomi.cloud.common.util.AiBridgeTokens;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** 先构造模板允许发送的统计，再附加仅本人可见的展示数据。 */
@Service
public class WeeklyMaterials {

    public record Material(String snapshot, String input, boolean empty) {}

    private final CalendarStateDao states;
    private final WeeklyBookClient books;
    private final WeeklyDiaryClient diaries;
    private final AiBridgeTokens tokens;
    private final ObjectMapper json;

    /** 独立密钥仅在读取记账及日记统计时使用。 */
    public WeeklyMaterials(
        CalendarStateDao states,
        WeeklyBookClient books,
        WeeklyDiaryClient diaries,
        ObjectMapper json,
        @Value("${WEEKLY_BRIDGE_SECRET:}") String secret
    ) {
        this.states = states;
        this.books = books;
        this.diaries = diaries;
        this.json = json;
        this.tokens = new AiBridgeTokens(secret);
    }

    /** 模型重试沿用当时统计，避免在下周悄悄纳入新同步的记录。 */
    public Material retry(String snapshot) {
        var root = json.readTree(snapshot);
        var input = new TreeMap<String, Object>();
        for (String field : List.of("week", "current", "previous"))
            input.put(field, root.get(field));
        return new Material(snapshot, json.writeValueAsString(input), false);
    }

    /** 构建当前周与上周的对比。工作模板根本不访问账本和日记。 */
    public Material collect(Key k) {
        var week = k.week();
        var prev = week.minusWeeks(1);
        String body = week.toString();
        var current = new TreeMap<String, Object>();
        var previous = new TreeMap<String, Object>();
        List<Large> largest = List.of();
        boolean data = false;
        if (k.kind() != Kind.FINANCE) {
            var state = states.find(k.account());
            var root = json.readTree(state == null ? "{}" : state.payload());
            if (!root.isObject()) throw new IllegalStateException();
            var calendar = CalendarJson.read(root);
            data = calendarStats(current, calendar, k.kind(), week, true);
            calendarStats(previous, calendar, k.kind(), prev, false);
        }
        if (k.kind() != Kind.WORK) {
            var money = books.read(tokens.issue(k.account(), WeeklySources.BOOK, body), body);
            boolean detail = k.kind() == Kind.FINANCE;
            data |= moneyStats(current, money, week, detail);
            moneyStats(previous, money, prev, detail);
            if (detail) largest = Objects.requireNonNull(money.largest());
            else {
                var counts = diaries.read(
                    tokens.issue(k.account(), WeeklySources.DIARY, body),
                    body
                );
                current.put("日记篇数", counts.current());
                previous.put("日记篇数", counts.previous());
                data |= counts.current() > 0;
            }
        }
        var view = new TreeMap<String, Object>();
        view.put("week", body);
        view.put("current", current);
        view.put("previous", previous);
        String input = json.writeValueAsString(view);
        view.put("largest", largest);
        return new Material(json.writeValueAsString(view), input, !data);
    }

    /** 按所属日算完成率，另列非本周计划的实际完成事项。 */
    private static boolean calendarStats(
        Map<String, Object> out,
        CalendarData calendar,
        Kind kind,
        LocalDate start,
        boolean detail
    ) {
        boolean work = kind == Kind.WORK;
        String domain = work ? "work" : "life";
        int planned = 0,
            done = 0,
            notes = 0,
            checks = 0,
            extra = 0;
        List<String> events = new ArrayList<>(),
            next = new ArrayList<>();
        for (var p : calendar.plans()) {
            if (
                p.deletedAt() != null || p.sharedBy() != null || !domain.equals(p.domain())
            ) continue;
            if (inWeek(p.date(), start)) {
                planned++;
                if (p.done()) done++;
                info(events, p.date(), p.done() ? "已完成" : "进行中", p.text());
            } else if (work && p.done() && p.doneAt() != null && inWeek(day(p.doneAt()), start)) {
                extra++;
                info(events, day(p.doneAt()), "跨周完成", p.text());
            } else if (work && detail && inWeek(p.date(), start.plusWeeks(1)) && !p.done()) {
                info(next, p.date(), "下周安排", p.text());
            }
        }
        for (var n : calendar.notes()) {
            if (
                n.deletedAt() != null ||
                n.sharedBy() != null ||
                !domain.equals(n.domain()) ||
                !inWeek(n.date(), start)
            ) continue;
            notes++;
            info(events, n.date(), "记录", n.text());
        }
        if (!work) {
            for (var h : calendar.habits()) {
                if (h.deletedAt() != null || !domain.equals(h.domain())) continue;
                checks += h
                    .checkIns()
                    .stream()
                    .distinct()
                    .filter(
                        d ->
                            inWeek(d, start) &&
                            d.compareTo(day(h.createdAt())) >= 0 &&
                            (h.archivedAt() == null || d.compareTo(day(h.archivedAt())) <= 0)
                    )
                    .count();
            }
            out.put("打卡次数", checks);
        } else out.put("跨周完成", extra);
        out.put("计划数", planned);
        out.put("完成数", done);
        out.put("记录数", notes);
        if (detail) {
            Collections.sort(events);
            Collections.sort(next);
            out.put("事项", events);
            out.put("下周安排", next);
        }
        return planned + notes + checks + extra + next.size() > 0;
    }

    /** 输入容量按模板限制，统计仍覆盖所有有效记录。 */
    private static void info(List<String> items, String date, String label, String text) {
        if (items.size() < 35) items.add(
            date +
                " " +
                label +
                " " +
                text.substring(
                    0,
                    text.offsetByCodePoints(0, Math.min(120, text.codePointCount(0, text.length())))
                )
        );
    }

    /** 业务时间统一换算到北京日期。 */
    private static String day(Number time) {
        return Instant.ofEpochMilli(time.longValue()).atZone(ZONE).toLocalDate().toString();
    }

    /** 采用左闭右开日期范围。 */
    private static boolean inWeek(String date, LocalDate week) {
        return (
            date.compareTo(week.toString()) >= 0 && date.compareTo(week.plusWeeks(1).toString()) < 0
        );
    }

    /** 财务只汇总金额和笔数，生活模板只取得合计。 */
    private static boolean moneyStats(
        Map<String, Object> out,
        Money money,
        LocalDate week,
        boolean detail
    ) {
        long income = 0,
            cost = 0,
            count = 0;
        var daily = new TreeMap<String, Long>();
        var categories = new TreeMap<String, Long>();
        var scopes = new TreeMap<String, Long>(Map.of("家庭", 0L, "个人", 0L, "待分类", 0L));
        for (int i = 0; i < 7; i++) daily.put(week.plusDays(i).toString(), 0L);
        for (var g : money.groups()) {
            if (!inWeek(g.day(), week)) continue;
            if (g.entries() < 1 || g.cents() < 1) throw new IllegalArgumentException();
            count = Math.addExact(count, g.entries());
            if ("INCOME".equals(g.direction())) income = Math.addExact(income, g.cents());
            else if ("EXPENSE".equals(g.direction())) {
                cost = Math.addExact(cost, g.cents());
                daily.merge(g.day(), g.cents(), Math::addExact);
                categories.merge(g.category(), g.cents(), Math::addExact);
                scopes.merge(
                    switch (g.scope()) {
                        case "FAMILY" -> "家庭";
                        case "PERSONAL" -> "个人";
                        case "UNCLASSIFIED" -> "待分类";
                        default -> throw new IllegalArgumentException();
                    },
                    g.cents(),
                    Math::addExact
                );
            } else throw new IllegalArgumentException();
        }
        out.put("收入分", income);
        out.put("支出分", cost);
        out.put("结余分", income - cost);
        if (detail) {
            out.put("流水笔数", count);
            out.put("每日支出分", daily);
            out.put("分类支出分", categories);
            out.put("归属支出分", scopes);
        }
        return count > 0;
    }
}
