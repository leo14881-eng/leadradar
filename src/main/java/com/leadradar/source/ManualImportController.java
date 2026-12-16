package com.leadradar.source;

import com.leadradar.lead.Post;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/posts")
public class ManualImportController {
    private final ManualImportSource source;

    public ManualImportController(ManualImportSource source) {
        this.source = source;
    }

    public record ImportRequest(String source, String url, String author, String text) {
    }

    @PostMapping
    public String submit(@RequestBody ImportRequest req) {
        // 正文为空的帖子进流水线后会被标记为"已处理"（去重键=url），
        // 之后补上正文重新提交会被当作重复静默丢弃，所以入口直接拒绝
        if (req == null || req.text() == null || req.text().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text 必填");
        }
        var id = req.url() != null ? req.url() : UUID.randomUUID().toString();
        source.submit(new Post(req.source() == null ? "manual" : req.source(), id, req.url(), req.author(), req.text(), Instant.now()));
        return "queued";
    }
}
