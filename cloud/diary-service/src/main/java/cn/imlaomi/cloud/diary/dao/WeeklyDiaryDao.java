package cn.imlaomi.cloud.diary.dao;

import cn.imlaomi.cloud.common.dto.WeeklySources.Diaries;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WeeklyDiaryDao {
    /** 一次只读查询获取两周篇数，不加载标题、正文和搜索索引。 */
    @Select(
        """
        SELECT COUNT(CASE WHEN diary_date>=#{week} THEN 1 END),COUNT(CASE WHEN diary_date<#{week} THEN 1 END)
        FROM cloud_diary_entries WHERE account_id=#{account} AND deleted=false AND revision>0 AND REGEXP_LIKE(content,#{pattern}) AND diary_date>=#{start} AND diary_date<#{end}
        """
    )
    Diaries counts(
        @Param("account") String account,
        @Param("start") String start,
        @Param("week") String week,
        @Param("end") String end,
        @Param("pattern") String pattern
    );
}
