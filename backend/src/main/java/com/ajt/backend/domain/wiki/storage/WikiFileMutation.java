package com.ajt.backend.domain.wiki.storage;

import java.io.IOException;

/**
 * 하나의 Wiki 반영이 트랜잭션 안에서 만드는 파일입니다.
 *
 * <p>파일 시스템은 DB 트랜잭션에 참여하지 않는다. 그래서 반영 중에는 DB 가 지금 가리키는 파일을
 * 덮어쓰거나 지우지 않고, 아무도 가리키지 않는 새 경로에만 파일을 만든다. 커밋되기 전에는 아무도 새 파일을
 * 읽지 않고, 서버가 어느 순간에 꺼져도 DB 가 가리키는 파일은 그 DB 내용과 맞는다.
 */
public interface WikiFileMutation {

    /**
     * 새 경로에 본문을 만듭니다.
     *
     * @throws java.nio.file.FileAlreadyExistsException 이미 파일이 있으면. 있던 파일은 건드리지 않는다
     */
    void createWikiMarkdown(String wikiPath, String contentMarkdown) throws IOException;

    /** 이 작업 단위가 만든 파일을 지웁니다. 원래 있던 파일은 바꾼 적이 없으므로 되돌릴 것도 없다. */
    void rollback() throws IOException;
}
