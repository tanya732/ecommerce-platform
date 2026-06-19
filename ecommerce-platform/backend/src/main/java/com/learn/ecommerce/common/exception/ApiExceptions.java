package com.learn.ecommerce.common.exception;

/** Domain exceptions mapped to HTTP status codes by GlobalExceptionHandler. */
public class ApiExceptions {

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String msg) { super(msg); }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String msg) { super(msg); }
    }

    public static class InsufficientStockException extends RuntimeException {
        public InsufficientStockException(String msg) { super(msg); }
    }

    /** Bad credentials at login. Mapped to 401. */
    public static class UnauthorizedException extends RuntimeException {
        public UnauthorizedException(String msg) { super(msg); }
    }

    /** Authenticated but not allowed to access the resource. Mapped to 403. */
    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String msg) { super(msg); }
    }
}
