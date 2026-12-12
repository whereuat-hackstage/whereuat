package app.whereuat.common;

public record BaseResponse<T>(boolean success, String error, T data) {

    public static <T> BaseResponse<T> ok(T data) {
        return new BaseResponse<>(true, null, data);
    }

    public static BaseResponse<Void> ok() {
        return new BaseResponse<>(true, null, null);
    }

    public static BaseResponse<Void> error(String code) {
        return new BaseResponse<>(false, code, null);
    }
}
