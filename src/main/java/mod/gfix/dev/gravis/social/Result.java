package mod.gfix.dev.gravis.social;

/**
 * Outcome of a social command: a message and whether it is good news.
 * Keeping the text in the result lets the managers stay free of command
 * classes and makes the same message usable from a future GUI.
 */
public record Result(boolean ok, String message) {

    public static Result ok(String message) {
        return new Result(true, message);
    }

    public static Result error(String message) {
        return new Result(false, message);
    }
}
