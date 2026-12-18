package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;

/** 저장한 대기 작업을 처리하도록 작업자를 깨웁니다. 무엇을 할지는 모두 작업 행에 적혀 있다. */
public interface DocumentParseJobLauncher {

    void launch(AiJob job);
}
