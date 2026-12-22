package com.ajt.backend.domain.wiki.api;

import com.ajt.backend.domain.wiki.service.WikiChatMessageService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WikiChatMessageController {

    private final WikiChatMessageService wikiChatMessageService;

    public WikiChatMessageController(WikiChatMessageService wikiChatMessageService) {
        this.wikiChatMessageService = wikiChatMessageService;
    }

    /** 공간의 대화를 최근 것부터 쪽으로 나눠 준다. 1쪽이 가장 최근이다. */
    @GetMapping("/api/v1/wikis/{wikiId}/chat-messages")
    public WikiChatMessageListResponse getChatMessages(
            @PathVariable long wikiId,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size
    ) {
        return wikiChatMessageService.getChatMessages(wikiId, page, size);
    }

    @PostMapping("/api/v1/wikis/{wikiId}/chat-messages")
    public WikiChatReplyResponse sendChatMessage(
            @PathVariable long wikiId,
            @RequestBody WikiChatMessageCreateRequest request
    ) {
        return wikiChatMessageService.sendChatMessage(wikiId, request.content());
    }
}
