package com.liusongboyy.guarddata.iam.web;

import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.iam.security.IamUserDetails;
import com.liusongboyy.guarddata.iam.security.IamUserDetailsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录、登出、当前主体。
 *
 * <h2>登录失败的提示统一，不区分"用户不存在"与"密码错"</h2>
 *
 * <p>区分了就等于给攻击者一个**探测账号是否存在**的接口。
 * 这是所有登录接口的常识，但很容易因为"提示更友好"被改掉。
 */
@RestController
@RequestMapping("/iam")
@Validated
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    /** 登录失败的统一提示。 */
    private static final String LOGIN_FAILED = "用户名或密码错误";

    private final AuthenticationManager authenticationManager;
    private final com.liusongboyy.guarddata.iam.token.UserTokenIssuer tokenIssuer;
    private final SecurityContextRepository securityContextRepository;
    private final IamUserDetailsService userDetails;

    public AuthController(AuthenticationManager authenticationManager,
                          SecurityContextRepository securityContextRepository,
                          IamUserDetailsService userDetails,
                          com.liusongboyy.guarddata.iam.token.UserTokenIssuer tokenIssuer) {
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.userDetails = userDetails;
        this.tokenIssuer = tokenIssuer;
    }

    public record LoginBody(
            @NotBlank(message = "不能为空") String username,
            @NotBlank(message = "不能为空") String password) {
    }

    @PostMapping("/auth/login")
    public ResponseEntity<Result<Map<String, Object>>> login(@RequestBody LoginBody body,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        Authentication auth;
        try {
            auth = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(body.username(), body.password()));
        } catch (AuthenticationException e) {
            // 失败的细节进日志（供排查），给用户的话术统一
            log.warn("登录失败：username={} 原因={}", body.username(), e.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Result.error(40100, LOGIN_FAILED));
        }

        // 必须显式写入仓库：登录接口不是过滤链上的认证动作，
        // 不写的话"登录成功但下一个请求仍是未登录"
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);

        IamUserDetails principal = userDetails.loadPrincipal(auth.getName());

        // **登录成功即签发令牌**。
        //
        // 之前这里只建会话、不返回令牌，于是 BFF 无法把令牌转发给下游——
        // 症状是"登录成功但每个 API 都 401"。令牌是浏览器不可见的：
        // 它被放进 HttpOnly Cookie（由网关写），JS 拿不到。
        Map<String, Object> payload = new LinkedHashMap<>(toBody(principal));
        payload.put("accessToken", tokenIssuer.issue(auth));

        log.info("登录成功：username={}", auth.getName());
        return ResponseEntity.ok(Result.success(payload));
    }

    /**
     * 当前主体。
     *
     * <p>**前端据此决定显示哪些按钮**，所以它必须与 {@code @PreAuthorize}
     * 走同一个解析器——见 {@code EffectivePermissionResolver}。
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me(Authentication authentication) {
        return Result.success(toBody(userDetails.loadPrincipal(authentication.getName())));
    }

    private static Map<String, Object> toBody(IamUserDetails p) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", p.userId());
        out.put("tenant", p.tenant());
        out.put("username", p.username());
        out.put("displayName", p.displayName());
        out.put("orgId", p.orgId());
        out.put("orgCode", p.orgCode());
        out.put("orgPath", p.orgPath());
        out.put("orgPaths", p.orgPaths());
        out.put("orgCodePath", p.orgCodePath());
        out.put("orgCodePaths", p.orgCodePaths());
        out.put("roles", p.roleCodes());
        // 权限是列表而不是集合：前端要按目录顺序渲染，
        // 集合的迭代顺序不稳定，会让按钮顺序在两次刷新之间变来变去
        out.put("permissions", p.permissionCodes());
        out.put("tokenVersion", p.tokenVersion());
        return out;
    }
}
