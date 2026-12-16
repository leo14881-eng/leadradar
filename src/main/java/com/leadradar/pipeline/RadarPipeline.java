package com.leadradar.pipeline;

import com.leadradar.filter.RuleFilter;
import com.leadradar.judge.LeadJudge;
import com.leadradar.judge.LlmProperties;
import com.leadradar.lead.LeadRepository;
import com.leadradar.lead.Post;
import com.leadradar.merchant.MerchantProperties;
import com.leadradar.notify.Notifier;
import com.leadradar.source.PostSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主流程：采集 → 去重 → 规则粗筛 → LLM 精判 → 入库 → 推送。
 */
@Component
public class RadarPipeline {
    private static final Logger log = LoggerFactory.getLogger(RadarPipeline.class);

    private final List<PostSource> sources;
    private final MerchantProperties merchants;
    private final RuleFilter filter;
    private final LeadJudge judge;
    private final LeadRepository repo;
    private final Notifier notifier;
    private final int minScore;
    private final Clock clock;
    /** 每个数据源各自的"上次成功拉取时间"；拉取失败不推进，下次重拉同一时间窗，避免漏帖。 */
    private final Map<String, Instant> lastFetched = new ConcurrentHashMap<>();
    private final Instant initialSince;

    public RadarPipeline(List<PostSource> sources, MerchantProperties merchants, RuleFilter filter, LeadJudge judge,
                         LeadRepository repo, Notifier notifier, LlmProperties llm, Clock clock) {
        this.sources = sources;
        this.merchants = merchants;
        this.filter = filter;
        this.judge = judge;
        this.repo = repo;
        this.notifier = notifier;
        this.minScore = llm.minScore();
        this.clock = clock;
        this.initialSince = clock.instant().minusSeconds(3600);
    }

    @Scheduled(fixedDelayString = "${leadradar.poll-interval:PT1M}")
    public synchronized int run() {
        int pushed = 0;
        for (var source : sources) {
            var since = lastFetched.getOrDefault(source.name(), initialSince);
            var fetchStartedAt = clock.instant();
            List<Post> posts;
            try {
                posts = source.fetchSince(since);
            } catch (RuntimeException e) {
                log.error("Source {} failed: {}", source.name(), e.toString());
                continue;
            }
            lastFetched.put(source.name(), fetchStartedAt);
            for (var post : posts) {
                // 单条帖子处理异常（如入库失败）不能中断整批：本批其余帖子已从数据源取出，中断即丢失
                try {
                    pushed += process(post);
                } catch (RuntimeException e) {
                    log.error("Failed to process post {}: {}", post.dedupKey(), e.toString(), e);
                }
            }
        }
        return pushed;
    }

    private int process(Post post) {
        if (!repo.markSeen(post.dedupKey())) {
            return 0;
        }
        int pushed = 0;
        for (var merchant : merchants.merchants()) {
            try {
                if (!filter.matches(post, merchant)) {
                    continue;
                }
                var lead = judge.judge(post, merchant);
                if (lead.isEmpty() || (lead.get().modelScored() && lead.get().score() < minScore)) {
                    log.debug("Dropped {} for {}", post.dedupKey(), merchant.id());
                    continue;
                }
                long id = repo.save(lead.get());
                log.info("lead #{} {} -> {} (score {})", id, post.dedupKey(), merchant.id(), lead.get().score());
                notifier.send(id, lead.get());
                pushed++;
            } catch (RuntimeException e) {
                // 某个商家处理失败不影响同一帖子推给其他商家
                log.error("Failed to process post {} for merchant {}: {}", post.dedupKey(), merchant.id(), e.toString(), e);
            }
        }
        return pushed;
    }
}
