package com.li.lipicturecloud.deployment;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class LiquibaseChangelogContractTest {

    private static final Pattern INCLUDE = Pattern.compile(
            "<include\\s+file=\"changes/([^\"]+)\"");
    private static final Pattern CHANGESET = Pattern.compile(
            "<changeSet\\s+id=\"[^\"]+\"\\s+author=\"([^\"]+)\"");

    /** 每个 master 引用的 changelog 都存在，且 changeSet 作者统一，便于在 DATABASECHANGELOG 中追溯。 */
    @Test
    void everyMasterChangelogUsesTheProjectAuthor() throws IOException {
        assertAuthors("db/changelog", "db.changelog-master.xml");
    }

    @Test
    void pgChangelogUsesTheProjectAuthor() throws IOException {
        assertAuthors("db/changelog-pg", "db.changelog-pg-master.xml");
    }

    private void assertAuthors(String directory, String filenameOfMaster) throws IOException {
        String base = "src/main/resources/" + directory + "/";
        String master = read(base + filenameOfMaster);
        List<String> includedFiles = captures(INCLUDE, master);
        assertThat(includedFiles).isNotEmpty();

        for (String filename : includedFiles) {
            String changelog = read(base + "changes/" + filename);
            List<String> authors = captures(CHANGESET, changelog);
            assertThat(authors)
                    .as("changeSet authors in %s", filename)
                    .isNotEmpty()
                    .containsOnly("li-picture-cloud");
        }
    }

    private static List<String> captures(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        List<String> values = new ArrayList<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private String read(String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
