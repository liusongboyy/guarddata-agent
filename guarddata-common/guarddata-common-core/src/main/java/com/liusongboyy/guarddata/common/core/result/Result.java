package com.liusongboyy.guarddata.common.core.result;

import java.io.Serializable;

/**
 * 统一返回信封。
 *
 * <h2>为什么 code 是 0 而不是 200</h2>
 *
 * <p>HTTP 状态码已经承担了"请求成不成功"，body 里的 code 就只该承担
 * "业务上的结果"。两者都用 200 会让前端写出 {@code if (res.code === 200)}
 * 这种把两层耦合在一起的判断——而一旦某天要用 201 表示"已创建"，
 * 前端就会把它当成失败。
 *
 * <p>故：{@code code = 0} 表示业务成功，非 0 是业务错误码；
 * HTTP 状态码只表达传输与鉴权层面的事（401 / 403 / 404 / 500）。
 *
 * @param code    0 = 成功；非 0 = 业务错误码
 * @param message 给人看的说明。失败时不得含内部细节（表名、SQL、堆栈）
 * @param data    载荷
 */
public record Result<T>(int code, String message, T data) implements Serializable {

    public static final int OK = 0;

    public static <T> Result<T> success(T data) {
        return new Result<>(OK, "success", data);
    }

    public static Result<Void> success() {
        return new Result<>(OK, "success", null);
    }

    public static <T> Result<T> error(int code, String message) {
        return new Result<>(code, message, null);
    }

    public boolean isSuccess() {
        return code == OK;
    }
}
