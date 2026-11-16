package com.liusongboyy.guarddata.common.core.exception;

/**
 * 业务错误：**请求本身没问题，是业务规则不让做**。
 *
 * <h2>与 IllegalArgumentException 的分工</h2>
 *
 * <p>{@code IllegalArgumentException} 表示"调用方传错了参数"，那是程序员错误，
 * 应该 500 并把堆栈写在日志里。本类是"参数合法但业务上不允许"——
 * 例如"该表已被接入，不能重复接入"，它对用户是有意义的，应该 400 并把
 * message 原样给用户看。
 *
 * <p>混用两者的后果：要么用户看到一堆校验堆栈，要么真正的程序缺陷被当成
 * 用户输入错误静默吞掉。
 *
 * <h2>message 会直接给用户看</h2>
 *
 * <p>所以它**不能含内部细节**（表名、SQL、连接串）。需要记录细节时用
 * {@link #detail}，那个只进日志。
 */
public class BusinessException extends RuntimeException {

    private final int code;
    private final String detail;

    public BusinessException(String message) {
        this(40000, message, null);
    }

    /** 带业务错误码、没有额外日志细节。最常见的一种。 */
    public BusinessException(int code, String message) {
        this(code, message, null);
    }

    /**
     * @param code   业务错误码，前端可据此做分支（如引导用户去某个页面）
     * @param message 给用户看的说明
     * @param detail  只进日志的细节，可为 null
     */
    public BusinessException(int code, String message, String detail) {
        super(message);
        this.code = code;
        this.detail = detail;
    }

    public int code() {
        return code;
    }

    public String detail() {
        return detail;
    }
}
