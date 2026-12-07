package com.rmrx.delvequery.metadata.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.rmrx.delvequery.metadata.packet.PacketBuilder;
import com.rmrx.delvequery.persistence.Databases;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;

/**
 * Legend drift: every kind of line the packet renders for the dev relations is explained in the system prompt.
 * A line's kind is its first word ({@code keys}, {@code usual}, {@code query}, …); the prompt must mention it as
 * {@code `word}. Plain fact lines ({@code field: value}, a JSON value) are covered by the legend's catch-all.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIf("com.rmrx.delvequery.metadata.agent.TableAgentDevDbTest#devDatabasesUp")
class PromptLegendDevDbTest {

    private static final Pattern RAW_FACT = Pattern.compile("^[a-z][a-z_ ]*: (\"|\\[|\\{|true|false|null).*");

    @Autowired PacketBuilder packets;
    @Autowired Databases databases;

    @Test
    void everyPacketLineKindIsInTheLegend() throws Exception {
        String prompt = new ClassPathResource("prompts/table-agent-system.md").getContentAsString(StandardCharsets.UTF_8);
        String ds = databases.activeName();
        List<String> relations = databases.app().query(
                "SELECT relation_name FROM delveq.catalog_relation WHERE datasource = :ds AND schema_name = 'public'",
                Map.of("ds", ds), (rs, n) -> rs.getString(1));
        assertThat(relations).isNotEmpty();

        Map<String, String> missing = new TreeMap<>();
        for (String r : relations) {
            for (String text : List.of(packets.text(ds, "public", r), packets.compactText(ds, "public", r))) {
                for (String line : text.split("\n")) {
                    String kind = kind(line);
                    if (kind != null && !prompt.contains("`" + kind)) {
                        missing.putIfAbsent(kind, r + ": " + line);
                    }
                }
            }
        }
        assertThat(missing).as("packet line kinds missing from the prompt legend").isEmpty();
    }

    /** The first word of a line, or null for lines the legend explains by shape (headers, list items, raw facts). */
    static String kind(String line) {
        if (line.isBlank() || Character.isWhitespace(line.charAt(0)) || line.startsWith("- ") || line.startsWith("## ")
            || RAW_FACT.matcher(line).matches()) {
            return null;
        }
        if (line.startsWith("# ")) {
            int end = line.indexOf(' ', 2);
            return end < 0 ? line : line.substring(0, end);
        }
        int end = 0;
        while (end < line.length() && line.charAt(end) != ' ' && line.charAt(end) != ':') {
            end++;
        }
        return line.substring(0, end);
    }
}
