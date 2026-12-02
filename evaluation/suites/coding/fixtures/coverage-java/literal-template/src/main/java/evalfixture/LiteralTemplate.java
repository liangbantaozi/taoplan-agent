package evalfixture;

public final class LiteralTemplate {
    public static String substitute(String template, String value) {
        return template.replaceFirst("\\{item}", value);
    }
}
