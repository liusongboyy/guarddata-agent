package com.liusongboyy.guarddata.common.core.exception;

import com.liusongboyy.guarddata.common.core.result.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.util.stream.Collectors;

/**
 * 全局异常 → 响应的唯一映射。
 *
 * <h2>三类异常，三种出路</h2>
 *
 * <table>
 *   <tr><th>异常</th><th>HTTP</th><th>message 给谁看</th><th>日志级别</th></tr>
 *   <tr><td>{@link BusinessException}</td><td>400</td><td>用户，原样</td><td>WARN（不加堆栈）</td></tr>
 *   <tr><td>{@code MethodArgumentNotValidException}</td><td>400</td><td>用户，字段名 + 原因</td><td>DEBUG</td></tr>
 *   <tr><td>其余 {@code RuntimeException}</td><td>500</td><td>用户，固定话术</td><td>ERROR（带堆栈）</td></tr>
 * </table>
 *
 * <p><strong>500 的 message 绝不透出原始异常文本。</strong>数据库报错里常含
 * 表名、列名甚至连接串——那既是信息泄露，也会把排查方向引向错误的地方
 * （用户会去搜索那段 SQL 报错，而真正的问题在我们的代码里）。
 *
 * <h2>安全异常必须单独处理，不能落到兜底</h2>
 *
 * <p>这一条是实测踩出来的：{@code @PreAuthorize} 拒绝时抛的是
 * {@code AuthorizationDeniedException}（Spring Security 7 起，
 * 它是 {@code AccessDeniedException} 的子类）。如果它落到下面的
 * {@code RuntimeException} 兜底，就会被当成"服务端 bug"返回 500。
 *
 * <p>后果不是"错了个状态码"，而是<b>用户看到的提示完全指错方向</b>：
 * 界面显示"服务内部错误，请联系管理员"，而真实原因是"你没有这项权限"。
 * 管理员去查服务日志，看到的也是一条 ERROR 级别的堆栈——
 * 一个正常的权限拒绝不该是 ERROR。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e) {
        // 有 detail 才打日志；detail 为空说明这是纯粹的业务拒绝，不是异常情况
        if (e.detail() != null) {
            log.warn("业务拒绝：{} | 细节：{}", e.getMessage(), e.detail());
        } else {
            log.warn("业务拒绝：{}", e.getMessage());
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(e.code(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("；"));
        log.debug("参数校验失败：{}", message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(40001, message.isBlank() ? "请求参数不合法" : message));
    }

    /**
     * 已认证但无权限。
     *
     * <p>返回 403 而不是 404：本项目**不需要隐藏资源是否存在**——
     * 权限判定发生在资源加载之前，能走到这里说明资源路径本身是公开的，
     * 只是这个人的角色不够。用 404 会让排查变成猜谜。
     *
     * <p>注意捕获的是 {@code AccessDeniedException} 而不是
     * {@code AuthorizationDeniedException}：前者是后者的父类，
     * 而方法级与过滤链级的拒绝抛的具体类型不同。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Result<Void>> handleAccessDenied(AccessDeniedException e) {
        log.warn("权限拒绝：{}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Result.error(40300, "没有执行该操作的权限"));
    }

    /**
     * 认证失败（令牌无效/过期）。
     *
     * <p>返回 401 让前端去走刷新令牌或跳登录页。落到兜底会变成 500，
     * 而前端对 500 的处理是"重试"——对一个已经过期的令牌重试永远不会成功。
     */
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<Result<Void>> handleAuthentication(AuthenticationException e) {
        log.warn("认证失败：{}", e.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Result.error(40100, "登录状态已失效，请重新登录"));
    }

    /**
     * 兜底。
     *
     * <p>它存在是为了保证**任何**异常都以统一格式回到前端——
     * 没有它时 Spring 会返回自己的错误结构，前端得写两套解析。
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Result<Void>> handleUnexpected(RuntimeException e) {
        log.error("未预期的服务端异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.error(50000, "服务内部错误，请稍后重试或联系管理员"));
    }
}
