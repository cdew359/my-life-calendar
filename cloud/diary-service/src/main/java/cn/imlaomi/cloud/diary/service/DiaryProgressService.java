package cn.imlaomi.cloud.diary.service;

import cn.imlaomi.cloud.common.dto.GrowthProgressDtos.DiaryProgressResponse;
import cn.imlaomi.cloud.common.exception.ApiException;
import cn.imlaomi.cloud.diary.dao.DiaryEntryDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 从日记权威库读取可信篇数，不访问 ES、不返回正文、不发放奖励。 */
@Service
public class DiaryProgressService {

    // Java trim() 仅去掉 U+0000 至 U+0020；存在范围外字符才是有效正文。
    // 使用绑定参数传递 ICU/Java 均支持的范围表达式，避免 SQL 字符串反斜杠转义差异。
    private static final String NON_BLANK_PATTERN = "[^\\x{0}-\\x{20}]";
    private final DiaryEntryDao entries;

    /** 注入现有日记 MyBatis DAO，统计条件始终绑定已验签账号。 */
    public DiaryProgressService(DiaryEntryDao entries) {
        this.entries = entries;
    }

    /** 按已有账号日期主键计篇数，零是成功结果，读取失败明确返回 503。 */
    @Transactional(readOnly = true)
    public DiaryProgressResponse retrieve(String account) {
        try {
            long count = entries.countValid(account, NON_BLANK_PATTERN);
            return new DiaryProgressResponse(count, System.currentTimeMillis());
        } catch (Exception failure) {
            throw new ApiException(503, "日记进度暂不可用");
        }
    }
}
