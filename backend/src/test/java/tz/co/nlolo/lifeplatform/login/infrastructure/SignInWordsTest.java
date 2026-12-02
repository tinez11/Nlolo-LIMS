package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every word on the sign-in pages exists in English AND Swahili (2026-12-01, ticket 10): the two bundles name the same
 * keys, every key a template uses is in both, and so is every key the one-message page builds from its page name. No
 * database, no Spring: the files are just files.
 */
class SignInWordsTest {

    private static final Path BUNDLES = Path.of("src/main/resources/login");
    private static final Path TEMPLATES = Path.of("src/main/resources/templates/login");
    /** The pages login/notice.html shows; each needs a serial, a title and a lede. */
    private static final List<String> NOTICES = List.of("expired", "saved", "signed-out", "session-ended", "error");

    private static Properties bundle(String name) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(BUNDLES.resolve(name), StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return p;
    }

    private static Set<String> keysUsedByTemplates() throws IOException {
        Pattern key = Pattern.compile("#\\{([a-zA-Z0-9.\\-]+)(?:\\(|})");
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path f : files.toList()) {
                Matcher m = key.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) used.add(m.group(1));
            }
        }
        return used;
    }

    @Test
    void englishAndSwahiliNameTheSameWords() throws IOException {
        assertThat(bundle("messages_sw.properties").stringPropertyNames())
            .containsExactlyInAnyOrderElementsOf(bundle("messages.properties").stringPropertyNames());
    }

    @Test
    void everyWordATemplateUsesIsInBothLanguages() throws IOException {
        Set<String> used = keysUsedByTemplates();
        assertThat(used).as("the templates use some words").contains("welcome", "refused", "code.title");
        assertThat(bundle("messages.properties").stringPropertyNames()).containsAll(used);
        assertThat(bundle("messages_sw.properties").stringPropertyNames()).containsAll(used);
    }

    @Test
    void everyOneMessagePageHasItsWordsInBothLanguages() throws IOException {
        for (String which : NOTICES) {
            for (String part : List.of("serial", "title", "lede")) {
                String k = "notice." + which + "." + part;
                assertThat(bundle("messages.properties").getProperty(k)).as(k).isNotBlank();
                assertThat(bundle("messages_sw.properties").getProperty(k)).as(k + " (sw)").isNotBlank();
            }
        }
    }

    @Test
    void noWordIsLeftEmpty() throws IOException {
        for (String name : List.of("messages.properties", "messages_sw.properties")) {
            Properties p = bundle(name);
            for (String k : p.stringPropertyNames()) assertThat(p.getProperty(k)).as(name + " " + k).isNotBlank();
        }
    }
}
