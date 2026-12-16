package com.leadradar.lead;

import com.leadradar.merchant.Merchant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LeadApiIT {
    @Autowired
    MockMvc mvc;
    @Autowired
    LeadRepository repo;

    private final Merchant m = new Merchant("api-m", "店", "中餐厅", List.of(), List.of(), List.of(), null, "");

    @Test
    void markSeenIsIdempotent() {
        assertTrue(repo.markSeen("k:1"));
        assertFalse(repo.markSeen("k:1"));
    }

    @Test
    void patchStatusRecordsOutcome() throws Exception {
        long id = repo.save(new Lead(new Post("fb", "9", "https://x/9", "a", "text", Instant.now()), m, "s", "r", 80));

        mvc.perform(patch("/api/leads/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"WON\",\"note\":\"4人火锅\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WON"))
                .andExpect(jsonPath("$.note").value("4人火锅"));

        mvc.perform(get("/api/leads").param("merchantId", "api-m").param("status", "WON"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id));
    }

    @Test
    void patchUnknownLeadIs404AndMissingStatusIs400() throws Exception {
        mvc.perform(patch("/api/leads/999999").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"WON\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/leads/1").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void manualImportEndpointQueuesPost() throws Exception {
        mvc.perform(post("/api/posts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"hello\",\"url\":\"https://x/q\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void wonIsCountedOnceAtFirstTransition() throws Exception {
        var mw = new Merchant("won-m", "店", "中餐厅", List.of(), List.of(), List.of(), null, "");
        long id = repo.save(new Lead(new Post("fb", "w1", "https://x/w1", "a", "text", Instant.now()), mw, "s", "r", 80));
        var t0 = Instant.now().minusSeconds(1);
        assertTrue(repo.updateStatus(id, LeadStatus.WON, null));
        Thread.sleep(20);
        var t1 = Instant.now();
        Thread.sleep(20);
        assertEquals(1, repo.countWon("won-m", t0, t1));

        // 已成交后补备注：成交时间不变，不会被挪到之后的统计窗口
        assertTrue(repo.updateStatus(id, LeadStatus.WON, "补充备注"));
        assertEquals(1, repo.countWon("won-m", t0, t1));
        assertEquals(0, repo.countWon("won-m", t1, Instant.now().plusSeconds(60)));

        // 改回未成交后不再计入
        assertTrue(repo.updateStatus(id, LeadStatus.LOST, null));
        assertEquals(0, repo.countWon("won-m", t0, Instant.now().plusSeconds(60)));
    }

    @Test
    void manualImportRejectsBlankText() throws Exception {
        mvc.perform(post("/api/posts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://x/blank\"}"))
                .andExpect(status().isBadRequest());
    }
}
