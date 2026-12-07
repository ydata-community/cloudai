package com.cloudai.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cloudai.common.JsonNodeTypeHandler;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** RSI 自迭代：定时根据评测任务的结果改写 Agent 提示词 */
public final class RsiEntities {
    private RsiEntities() {}

    @Data
    @TableName("rsi_task")
    public static class RsiTask {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private String name;
        private String agentId;
        /** 依赖的评测任务（前提条件） */
        private Long evalTaskId;
        /** 为空时使用评测任务的评测模型 */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String optimizerModelRef;
        private String cronMode;
        private String cron;
        private String timezone;
        private Boolean enabled;
        private Boolean runEvalFirst;
        private Integer minSamples;
        private Integer targetScore;
        private Boolean autoApply;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String extraInstruction;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private LocalDateTime nextFireAt;
        private String lastStatus;
        private LocalDateTime lastRunAt;
        private Long creatorId;
        private LocalDateTime createdAt;
        @TableField(fill = FieldFill.INSERT_UPDATE)
        private LocalDateTime updatedAt;
    }

    @Data
    @TableName(value = "rsi_run", autoResultMap = true)
    public static class RsiRun {
        @TableId(type = IdType.AUTO)
        private Long id;
        private Long taskId;
        private String spaceId;
        private String agentId;
        /** schedule/manual */
        private String triggerType;
        /** running/pending/applied/skipped/rejected/rolled_back/failed */
        private String status;
        /** evaluating/collecting/optimizing */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String stage;
        private Integer baseVersion;
        private Integer newVersion;
        private Long evalRunId;
        private Integer sampleCount;
        private BigDecimal avgScore;
        private Long lastResultId;
        private String analysis;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode changes;
        private String oldPrompt;
        private String newPrompt;
        private String message;
        private String optimizerModelRef;
        private Integer inputTokens;
        private Integer outputTokens;
        private Long creatorId;
        private Long appliedBy;
        private LocalDateTime appliedAt;
        private LocalDateTime createdAt;
        private LocalDateTime finishedAt;
    }
}
