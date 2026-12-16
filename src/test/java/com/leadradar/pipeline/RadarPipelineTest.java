package com.leadradar.pipeline;

import com.leadradar.filter.RuleFilter;
import com.leadradar.judge.KeywordOnlyJudge;
import com.leadradar.judge.LlmProperties;
import com.leadradar.lead.Lead;
import com.leadradar.lead.LeadRepository;
import com.leadradar.lead.Post;
import com.leadradar.merchant.Merchant;
import com.leadradar.merchant.MerchantProperties;
import com.leadradar.notify.Notifier;
import com.leadradar.source.PostSource;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RadarPipelineTest {
    private final Merchant merchant = new Merchant("m1", "店", "中餐厅",
            List.of(), List.of("món trung"), List.of(), null, "");

    private Post post(String id) {
        return new Post("s", id, null, "a", "món trung " + id, Instant.now());
    }

    private RadarPipeline pipeline(PostSource source, LeadRepository repo) {
        return new RadarPipeline(List.of(source), new MerchantProperties(List.of(merchant)), new RuleFilter(),
                new KeywordOnlyJudge(), repo, mock(Notifier.class), new LlmProperties("none", null, null, null, null),
                Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC));
    }

    /** 数据源拉取失败时不能推进时间窗，下一轮要重拉同一个 since。 */
    @Test
    void failedFetchDoesNotAdvanceWindow() {
        var sinces = new ArrayList<Instant>();
        var calls = new int[]{0};
        PostSource flaky = new PostSource() {
            public String name() {
                return "flaky";
            }

            public List<Post> fetchSince(Instant since) {
                sinces.add(since);
                if (calls[0]++ == 0) {
                    throw new IllegalStateException("timeout");
                }
                return List.of();
            }
        };
        var p = pipeline(flaky, mock(LeadRepository.class));
        p.run();
        p.run();
        assertEquals(sinces.get(0), sinces.get(1));
    }

    /** 单条帖子入库失败不能让同批其余帖子丢失。 */
    @Test
    void oneFailingPostDoesNotAbortBatch() {
        PostSource src = new PostSource() {
            public String name() {
                return "s";
            }

            public List<Post> fetchSince(Instant since) {
                return List.of(post("bad"), post("good"));
            }
        };
        var repo = mock(LeadRepository.class);
        when(repo.markSeen(anyString())).thenReturn(true);
        when(repo.save(any(Lead.class))).thenAnswer(inv -> {
            Lead l = inv.getArgument(0);
            if (l.post().sourceId().equals("bad")) {
                throw new IllegalStateException("db down");
            }
            return 1L;
        });
        assertEquals(1, pipeline(src, repo).run());
    }
}
