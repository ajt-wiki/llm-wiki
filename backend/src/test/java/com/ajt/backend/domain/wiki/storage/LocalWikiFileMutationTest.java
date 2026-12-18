package com.ajt.backend.domain.wiki.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("로컬 Wiki 파일 반영")
class LocalWikiFileMutationTest {

    @TempDir
    Path storageRoot;

    @Test
    @DisplayName("새 경로에 만든 본문은 롤백하면 지운다")
    void deletesCreatedFileOnRollback() throws Exception {
        LocalWikiFileStorage storage = new LocalWikiFileStorage(storageRoot);
        WikiFileMutation mutation = storage.beginMutation();

        mutation.createWikiMarkdown("wiki/ALL/pages/.versions/v1/new.md", "새 본문");
        assertThat(storage.readWikiMarkdown("wiki/ALL/pages/.versions/v1/new.md")).isEqualTo("새 본문");
        mutation.rollback();

        assertThat(Files.exists(storageRoot.resolve("wiki/ALL/pages/.versions/v1/new.md"))).isFalse();
    }

    @Test
    @DisplayName("이미 있는 파일은 덮어쓰지 않고, 롤백해도 지우지 않는다")
    void neverTouchesExistingFile() throws Exception {
        LocalWikiFileStorage storage = new LocalWikiFileStorage(storageRoot);
        storage.storeWikiMarkdown("wiki/ALL/pages/leave.md", "기존 본문");
        WikiFileMutation mutation = storage.beginMutation();

        assertThatThrownBy(() -> mutation.createWikiMarkdown("wiki/ALL/pages/leave.md", "새 본문"))
                .isInstanceOf(FileAlreadyExistsException.class);
        mutation.rollback();

        assertThat(storage.readWikiMarkdown("wiki/ALL/pages/leave.md")).isEqualTo("기존 본문");
    }
}
