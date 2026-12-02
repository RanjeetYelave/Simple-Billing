package com.billing.simple.billsoft.controllers;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
public class SupportContextTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /api/system/support-context is accessible without auth and omits sensitive secrets")
    void testSupportContextEndpoint() throws Exception {
        mockMvc.perform(get("/api/system/support-context"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").isNotEmpty())
                .andExpect(jsonPath("$.os").isNotEmpty())
                .andExpect(jsonPath("$.supportEmail").value("rupeecrm@gmail.com"))
                .andExpect(jsonPath("$.supportWhatsApp").value("+91 88063 90220"))
                .andExpect(content().string(not(containsString("\"signature\""))))
                .andExpect(content().string(not(containsString("\"productKey\""))))
                .andExpect(content().string(not(containsString("\"password\""))))
                .andExpect(content().string(not(containsString("\"pin\""))));
    }
}
