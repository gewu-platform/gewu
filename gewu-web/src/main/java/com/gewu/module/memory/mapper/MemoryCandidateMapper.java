package com.gewu.module.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.memory.entity.MemoryCandidate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 记忆候选暂存 Mapper（V2.23.0 MA2/MA4）。
 *
 * <p>BaseMapper 通用 CRUD 覆盖候选写入（INSERT）与终态回写（UPDATE status）；
 * consolidation 批量取数与替代扫描走本接口自定义方法。</p>
 */
@Mapper
public interface MemoryCandidateMapper extends BaseMapper<MemoryCandidate> {

    /**
     * MA4：取某用户全部 pending 候选（按时间升序，consolidation 按批消费）。
     * 一次 sweep 的候选总量上限在服务层截断（模型成本兜底）。
     */
    List<MemoryCandidate> selectPendingByUser(@Param("userId") Long userId,
                                              @Param("limit") int limit);

    /**
     * MA5：按替代锚找同主题既有条目（主表），供 consolidation 决定「替代」而非「新增」。
     * 返回主表条目 id 与内容摘要。
     */
    List<com.gewu.module.memory.entity.MemoryEntry> selectBySupersessionKeys(
            @Param("userId") Long userId,
            @Param("keys") List<String> keys);

    /** MA4 终态回写：候选晋级 → 指向主表条目 */
    int markPromoted(@Param("id") Long id, @Param("entryId") Long entryId);

    /** MA4 终态回写：候选否决（重复/低质/门控补偿） */
    int markRejected(@Param("id") Long id);

    /** MA4：本轮有 pending 候选的用户清单（distinct，每 tick 户数上限在服务层定） */
    List<Long> selectPendingUserIds(@Param("limit") int limit);
}
