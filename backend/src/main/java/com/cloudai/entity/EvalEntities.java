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

/** Agent 评测任务、执行批次、评测结果、人工审核 */
public final class EvalEntities {
    private EvalEntities() {}

    @Data
    @TableName(value = "eval_task", autoResultMap = true)
    public static class EvalTask {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private String name;
        private String description;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode agentIds;
        /** 评测数据来源：sessions=Agent 执行记录；dataset=评测用例（用户上传文档解析得到，逐条调用 Agent 执行后评测） */
        private String sourceType;
        private String judgeModelRef;
        /** sessions：为空直接评测原会话日志，非空用该模型重放原会话的用户输入后再评测；dataset：Agent 执行用例时用的模型，为空用 Agent 自己的模型 */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String replayModelRef;
        /** {timeMode:all/range/recent, from, to, recentHours, sessionIds:[], keyword, sources:[], statuses:[]} */
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode filters;
        private String criteria;
        private Integer passScore;
        private Boolean skipEvaluated;
        /** manual/schedule/realtime */
        private String triggerMode;
        private String cron;
        private String timezone;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private LocalDateTime nextFireAt;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private LocalDateTime realtimeSince;
        private Boolean enabled;
        private String lastStatus;
        private LocalDateTime lastRunAt;
        private Long creatorId;
        private LocalDateTime createdAt;
        @TableField(fill = FieldFill.INSERT_UPDATE)
        private LocalDateTime updatedAt;
    }

    @Data
    @TableName("eval_run")
    public static class EvalRun {
        @TableId(type = IdType.AUTO)
        private Long id;
        private Long taskId;
        private String spaceId;
        /** manual/schedule/realtime */
        private String triggerType;
        /** running/success/partial/failed/stopped */
        private String status;
        private Integer total;
        private Integer done;
        private Integer failed;
        private BigDecimal avgScore;
        private Integer passCount;
        private String error;
        private Long creatorId;
        private LocalDateTime startedAt;
        private LocalDateTime finishedAt;
    }

    @Data
    @TableName(value = "eval_result", autoResultMap = true)
    public static class EvalResult {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private Long taskId;
        private Long runId;
        private String sessionId;
        private String replaySessionId;
        private String agentId;
        private Integer agentVersion;
        private String sessionTitle;
        private String sessionModelRef;
        private String judgeModelRef;
        private LocalDateTime sessionLastEventAt;
        /** 用例评测：对应的评测用例 id（用例之后可能被改或删，内容以 caseData 快照为准） */
        private Long caseId;
        /** 用例评测：执行时的用例快照 {seq, input, expected, criteria, source} */
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode caseData;
        /** pending/running/success/failed */
        private String status;
        private BigDecimal score;
        private Boolean passed;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode dimensions;
        private String summary;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode issues;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode suggestions;
        private String improvedReply;
        private Integer judgeInputTokens;
        private Integer judgeOutputTokens;
        private Long durationMs;
        private String error;
        private LocalDateTime createdAt;
        private LocalDateTime finishedAt;
    }

    /** 评测用例：用户上传的 Excel / PDF / Word 等文档解析得到，或手工填写 */
    @Data
    @TableName("eval_case")
    public static class EvalCase {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private Long taskId;
        private Integer seq;
        /** 发给 Agent 的问题 / 指令 */
        private String input;
        /** 参考答案 / 期望结果，可为空 */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String expected;
        /** 这条用例的评分要点，可为空 */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String criteria;
        /** 来源：文件名（工作表 / 行号）或「手工添加」 */
        private String source;
        private LocalDateTime createdAt;
        @TableField(fill = FieldFill.INSERT_UPDATE)
        private LocalDateTime updatedAt;
    }

    /** 人工打标数据集：用户上传的 Excel / PDF / Word 等文档解析得到，逐条人工打标 */
    @Data
    @TableName(value = "annotation_dataset", autoResultMap = true)
    public static class AnnotationDataset {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private String name;
        /** 上传的文件名 */
        private String fileName;
        /** 列定义 [{role: input/reply/expected/extra, name}]，role=extra 的顺序对应 AnnotationItem.extra */
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode fieldDefs;
        private Integer itemCount;
        private Long creatorId;
        private LocalDateTime createdAt;
        @TableField(fill = FieldFill.INSERT_UPDATE)
        private LocalDateTime updatedAt;
    }

    /** 人工打标数据：上传文档里的一行（或一组问答） */
    @Data
    @TableName(value = "annotation_item", autoResultMap = true)
    public static class AnnotationItem {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        private Long datasetId;
        private Integer seq;
        /** 问题 / 用户输入 */
        private String input;
        /** 待打标的回复 / 内容 */
        private String reply;
        /** 参考答案 */
        private String expected;
        /** 其他列的值，顺序对应数据集 fieldDefs 里 role=extra 的列 */
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode extra;
        /** 来源：文件名 · 工作表 第 N 行 */
        private String source;
        private LocalDateTime createdAt;
    }

    @Data
    @TableName(value = "eval_annotation", autoResultMap = true)
    public static class EvalAnnotation {
        @TableId(type = IdType.AUTO)
        private Long id;
        private String spaceId;
        /** eval=基于模型评测结果 / session=直接基于会话 / dataset=基于上传文档 */
        private String mode;
        private Long evalResultId;
        /** dataset 模式：打标数据 id（annotation_item） */
        private Long itemId;
        /** dataset 模式为空 */
        private String sessionId;
        private String agentId;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private Integer score;
        /** good/acceptable/bad */
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String label;
        @TableField(typeHandler = JsonNodeTypeHandler.class)
        private JsonNode tags;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private Boolean agreeWithModel;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String comment;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String correctedReply;
        private Long annotatorId;
        private LocalDateTime createdAt;
        @TableField(fill = FieldFill.INSERT_UPDATE)
        private LocalDateTime updatedAt;
    }
}
