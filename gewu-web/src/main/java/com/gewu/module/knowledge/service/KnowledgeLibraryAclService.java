package com.gewu.module.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.entity.KnowledgeLibraryShare;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryShareMapper;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 知识库库级 ACL（V3.0.0 R3.6）：
 *
 * <p>可见性语义：`visibility` = all（租户内全可见，默认=现状）/ creator（仅创建人）/ shared（创建人+显式共享）。
 * 范围红线：仅覆盖 knowledge 链路（列表可见性 + 检索准入）；memory 不挂库不涉及。</p>
 *
 * <p>创建人比较基于 username（knowledge_library.created_by 存的是 auth.getName()）。
 * 平台 ADMIN 与租户管理员不受 ACL 限制（管理视角）。检索准入走 {@link #assertReadable}。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeLibraryAclService {

    private final KnowledgeLibraryMapper libraryMapper;
    private final KnowledgeLibraryShareMapper shareMapper;
    private final UserMapper userMapper;

    /** 库对用户是否可读（username 为登录名） */
    public boolean readable(KnowledgeLibrary lib, String username, boolean isAdminOrTenantManager) {
        if (lib == null) {
            return false;
        }
        if (isAdminOrTenantManager) {
            return true;
        }
        String visibility = lib.getVisibility() == null ? "all" : lib.getVisibility();
        if ("all".equals(visibility)) {
            return true;
        }
        // creator/shared：创建人可见
        if (username != null && username.equals(lib.getCreatedBy())) {
            return true;
        }
        if ("shared".equals(visibility)) {
            User u = findUser(username);
            if (u != null) {
                return shareMapper.selectCount(new LambdaQueryWrapper<KnowledgeLibraryShare>()
                        .eq(KnowledgeLibraryShare::getLibraryId, lib.getId())
                        .eq(KnowledgeLibraryShare::getUserId, u.getId())) > 0;
            }
        }
        return false;
    }

    /**
     * 检索/绑定准入：不可读抛 403（防跨 ACL 经检索路径取数——与 T3.3 向量租户过滤同源防线）。
     */
    public void assertReadable(String libraryId, String username, boolean isAdminOrTenantManager) {
        KnowledgeLibrary lib = libraryMapper.selectById(libraryId);
        if (lib == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "知识库不存在: " + libraryId);
        }
        if (!readable(lib, username, isAdminOrTenantManager)) {
            throw new BizException(ErrorCode.FORBIDDEN.getCode(), "无权访问知识库: " + libraryId);
        }
    }

    /** 用户可见的库 id 集合（列表过滤用）；adminOrManager 传 true 返回 null 表示不过滤 */
    public Set<String> visibleLibraryIds(String username, boolean isAdminOrTenantManager) {
        if (isAdminOrTenantManager) {
            return null;
        }
        List<KnowledgeLibrary> all = libraryMapper.selectList(null);
        return all.stream()
                .filter(lib -> readable(lib, username, false))
                .map(KnowledgeLibrary::getId)
                .collect(Collectors.toSet());
    }

    /** 设置可见性（创建人或管理员） */
    @Transactional
    public void setVisibility(String libraryId, String visibility, String operatorUsername, boolean isAdmin) {
        List<String> allowed = List.of("all", "creator", "shared");
        if (!allowed.contains(visibility)) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "visibility 必须为 all/creator/shared");
        }
        KnowledgeLibrary lib = libraryMapper.selectById(libraryId);
        if (lib == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "知识库不存在");
        }
        if (!isAdmin && !operatorUsername.equals(lib.getCreatedBy())) {
            throw new BizException(ErrorCode.FORBIDDEN.getCode(), "仅创建人或管理员可设置可见性");
        }
        lib.setVisibility(visibility);
        libraryMapper.updateById(lib);
    }

    /** 显式共享：授权/取消（创建人或管理员） */
    @Transactional
    public void share(String libraryId, Long targetUserId, boolean revoke, String operatorUsername, boolean isAdmin) {
        KnowledgeLibrary lib = libraryMapper.selectById(libraryId);
        if (lib == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "知识库不存在");
        }
        if (!isAdmin && !operatorUsername.equals(lib.getCreatedBy())) {
            throw new BizException(ErrorCode.FORBIDDEN.getCode(), "仅创建人或管理员可管理共享");
        }
        if (revoke) {
            shareMapper.delete(new LambdaQueryWrapper<KnowledgeLibraryShare>()
                    .eq(KnowledgeLibraryShare::getLibraryId, libraryId)
                    .eq(KnowledgeLibraryShare::getUserId, targetUserId));
        } else {
            KnowledgeLibraryShare share = new KnowledgeLibraryShare();
            share.setLibraryId(libraryId);
            share.setUserId(targetUserId);
            share.setGrantedBy(operatorUsername);
            try {
                shareMapper.insert(share);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                log.info("[R3.6] 库 {} 已共享给用户 {}（幂等跳过）", libraryId, targetUserId);
            }
        }
    }

    /** 库的共享用户清单（管理视图） */
    public List<KnowledgeLibraryShare> shares(String libraryId) {
        return shareMapper.selectList(new LambdaQueryWrapper<KnowledgeLibraryShare>()
                .eq(KnowledgeLibraryShare::getLibraryId, libraryId));
    }

    private User findUser(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username)
                .last("LIMIT 1"));
    }
}
