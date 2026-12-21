package com.example.studyroom.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.common.BizException;
import com.example.studyroom.common.ErrorCode;
import com.example.studyroom.common.RedisKeys;
import com.example.studyroom.dto.LoginRequest;
import com.example.studyroom.dto.RegisterRequest;
import com.example.studyroom.entity.User;
import com.example.studyroom.mapper.UserMapper;
import com.example.studyroom.security.JwtProperties;
import com.example.studyroom.security.JwtService;
import com.example.studyroom.security.LoginGuard;
import com.example.studyroom.vo.TokenPairVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;

/**
 * 认证服务：注册、登录、静默续签、登出
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final LoginGuard loginGuard;

    public AuthService(UserMapper userMapper,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService,
                       JwtProperties jwtProperties,
                       StringRedisTemplate redis,
                       ObjectMapper objectMapper,
                       LoginGuard loginGuard) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.loginGuard = loginGuard;
    }

    /**
     * 注册
     * 不做「先查后插」，直接插入靠 uk_username 兜底，注册并发下也不会产生重复账号
     */
    @Transactional(rollbackFor = Exception.class)
    public Long register(RegisterRequest req) {
        User user = new User();
        user.setUsername(req.getUsername());
        user.setPassword(passwordEncoder.encode(req.getPassword())); // BCrypt 自带盐
        user.setNickname(req.getNickname() == null ? req.getUsername() : req.getNickname());
        user.setRole(0);
        user.setStatus(1);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.USER_EXISTS);
        }
        return user.getId();
    }

    /**
     * 登录：校验密码后签发双 token
     * 防爆破顺序不能颠倒：先看锁，再验密码。
     * 反过来写的话，锁定期间用户仍能触发 BCrypt 计算，锁就只挡住了结果、没挡住开销。
     */
    public TokenPairVO login(LoginRequest req) {
        String username = req.getUsername();
        // ① 仍在锁定中：直接拒绝，不查库、不做 BCrypt
        loginGuard.assertNotLocked(username);

        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        // 用户不存在与密码错误返回同一提示，避免账号枚举
        // 两种失败都计入次数：否则攻击者可以靠「用户名是否存在」绕过计数
        if (user == null || !passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            loginGuard.recordFailure(username);
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            // 密码正确但账号被禁用：不记失败也不清零，保持原有计数不动
            throw new BizException(ErrorCode.USER_DISABLED);
        }
        // ② 成功清零，下次从 0 开始计
        loginGuard.recordSuccess(username);
        return issue(user); // 已经查到完整 User，直接走 issue(User) 不重复查库
    }

    /**
     * 静默续签
     * 关键点：轮换是「删除即占用」，靠 Redis DEL 的返回值决定谁有权签发新 token，
     * 抢不到的那个请求走宽限期缓存，返回同一份结果 —— 多标签页并发刷新不会互相踢掉。
     */
    public TokenPairVO refresh(String refreshToken) {
        Claims claims = jwtService.parse(refreshToken, JwtService.TYPE_REFRESH); // 验签 + 验类型
        String jti = claims.getId();                                            // token 唯一标识
        Long userId = Long.valueOf(claims.getSubject());
        String whitelistKey = RedisKeys.refreshToken(jti);                      // 白名单 key
        String graceKey = RedisKeys.refreshGrace(jti);                          // 宽限期缓存 key

        // 删除成功说明本请求抢到了轮换权
        Boolean owned = redis.delete(whitelistKey);
        if (Boolean.TRUE.equals(owned)) {
            TokenPairVO pair = issue(userId);
            try {
                // 把新 token 对缓存到宽限期，供并发请求复用
                redis.opsForValue().set(graceKey,
                        objectMapper.writeValueAsString(pair),
                        jwtProperties.getRefreshGrace().toMillis(), TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                log.warn("宽限期缓存写入失败，不影响本次续签", e);
            }
            return pair;
        }

        // 没抢到：可能是并发刷新，等待宽限期缓存落库后复用
        for (int i = 0; i < 5; i++) {
            String cached = redis.opsForValue().get(graceKey);
            if (cached != null) {
                try {
                    return objectMapper.readValue(cached, TokenPairVO.class);
                } catch (Exception e) {
                    break;
                }
            }
            try {
                Thread.sleep(20L); // 最多等 100ms，避免长时间占用请求线程
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // 宽限期也过期了：说明这个 refresh token 已经用过或已被吊销
        throw new BizException(ErrorCode.REFRESH_EXPIRED);
    }

    /**
     * 登出：吊销 refresh token
     * access token 无状态无法即时失效，靠短时效（30 分钟）自然过期
     */
    public void logout(String refreshToken) {
        try {
            Claims claims = jwtService.parse(refreshToken, JwtService.TYPE_REFRESH);
            jwtService.revokeRefresh(claims.getId());
        } catch (BizException e) {
            // token 本身已失效时登出视为成功，不做报错
            log.debug("登出时 refresh token 已失效: {}", e.getMessage());
        }
    }

    /**
     * 同步账号禁用状态到 Redis
     * access token 是无状态的，禁用后本来最多还能再用 30 分钟；
     * 这里写一个与 access ttl 同寿命的标记，拦截器一次 hasKey 就能让封禁立即生效，
     * 不必为了「禁用即失效」让每个请求都回查一次数据库
     */
    public void syncBanState(Long userId, Integer status) {
        try {
            if (status != null && status == 1) {
                redis.delete(RedisKeys.userBanned(userId)); // 解禁：立刻恢复访问
                return;
            }
            redis.opsForValue().set(RedisKeys.userBanned(userId), "1",
                    jwtProperties.getAccessTtl().toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            log.error("账号禁用状态同步失败，最迟一个 access token 周期后才生效 userId={}", userId, e);
        }
    }

    /** 查询个人信息 */
    public User currentUser(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        user.setPassword(null); // 绝不把密码哈希返回前端
        return user;
    }

    /**
     * 最底层签发：从完整 User 对象直接生成双 token
     * 登录链路已经查到 user 了，走这里不重复查库
     */
    private TokenPairVO issue(User user) {
        int role = user.getRole() == null ? 0 : user.getRole();
        String access = jwtService.createAccessToken(user.getId(), user.getUsername(), role);
        String refresh = jwtService.createRefreshToken(user.getId());
        return new TokenPairVO(access, refresh, jwtProperties.getAccessTtl().toSeconds());
    }

    /**
     * 次底层签发：只有 userId 时回查完整用户再走 issue(User)
     * refresh 链路只有 userId，走这里
     */
    private TokenPairVO issue(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw new BizException(ErrorCode.USER_DISABLED);
        }
        return issue(user);
    }
}
