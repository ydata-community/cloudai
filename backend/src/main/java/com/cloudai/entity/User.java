package com.cloudai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_user")
public class User {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String email;
    private String displayName;
    @JsonIgnore
    private String passwordHash;
    private String avatar;
    /** 外观设置（主题、配色、导航，JSON）；只通过 /api/auth/prefs 读写，不随用户信息一起返回 */
    @JsonIgnore
    private String uiPrefs;
    private Boolean isAdmin;
    private String status;
    private LocalDateTime lastLoginAt;
    private LocalDateTime createdAt;
    @com.baomidou.mybatisplus.annotation.TableField(fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
