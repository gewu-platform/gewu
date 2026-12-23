package com.gewu.module.audit.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gewu.module.audit.entity.AuditLog;
import com.gewu.module.audit.mapper.AuditLogMapper;
import com.gewu.support.MethodSecurityTestConfig;
import jakarta.annotation.PostConstruct;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.22.0 TB4：越权矩阵——审计日志查询端点（@PreAuthorize settings:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。只读端点，无 owner 语义。
 */
@WebMvcTest(
    controllers = AuditLogController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class AuditLogControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuditLogMapper auditLogMapper;

    /**
     * 控制器构造 LambdaQueryWrapper 需要 MyBatis-Plus 的实体元数据缓存；
     * 切片测试无 MyBatis 装配，这里手动初始化 AuditLog 的 TableInfo。
     */
    @PostConstruct
    void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, AuditLog.class);
    }

    @Test
    @DisplayName("持有 settings:manage：GET 审计列表 200")
    void adminAllowed() throws Exception {
        when(auditLogMapper.selectList(any())).thenReturn(List.<AuditLog>of());

        mockMvc.perform(get("/api/settings/audit-logs").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("settings:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET 403（不触达查询）")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/settings/audit-logs").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/settings/audit-logs")).andExpect(status().isUnauthorized());
    }
}
