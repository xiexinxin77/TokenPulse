package dev.tokenpulse.source;

public final class LineResult {

    public enum Kind {
        EVENT,
        SKIP,
        ERROR
    }

    private static final LineResult SKIP_INSTANCE = new LineResult(Kind.SKIP, null, null, null);

    private final Kind kind;
    private final UsageEvent event;
    private final String errorCode;
    private final String errorMessage;

    private LineResult(Kind kind, UsageEvent event, String errorCode, String errorMessage) {
        this.kind = kind;
        this.event = event;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
    }

    public static LineResult event(UsageEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("event must not be null");
        }
        return new LineResult(Kind.EVENT, event, null, null);
    }

    public static LineResult skip() {
        return SKIP_INSTANCE;
    }

    public static LineResult error(String code, String message) {
        return new LineResult(Kind.ERROR, null, code, message);
    }

    public Kind kind() {
        return kind;
    }

    public UsageEvent event() {
        return event;
    }

    public String errorCode() {
        return errorCode;
    }

    public String errorMessage() {
        return errorMessage;
    }
}
