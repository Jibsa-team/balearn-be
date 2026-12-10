package com.jipsa.balearn.api.global.config

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@SpringBootTest(properties = ["frontend.url=https://balearn.example.test"])
@AutoConfigureMockMvc
@ActiveProfiles("dev", "cluster")
class ClusterCorsIntegrationTests @Autowired constructor(private val mvc: MockMvc) {
    private val frontend = "https://balearn.example.test"
    private val localDevelopment = "http://localhost:3000"

    @Test
    fun `cluster allows API preflight from its configured frontend and denies localhost`() {
        mvc.perform(
            options("/api/user/me")
                .header(HttpHeaders.ORIGIN, frontend)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
        ).andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, frontend))

        mvc.perform(
            options("/api/user/me")
                .header(HttpHeaders.ORIGIN, localDevelopment)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
        ).andExpect(status().isForbidden)
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
    }

    @Test
    fun `SockJS uses the same cluster origin list`() {
        mvc.perform(get("/ws/info").header(HttpHeaders.ORIGIN, frontend))
            .andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, frontend))

        mvc.perform(get("/ws/info").header(HttpHeaders.ORIGIN, localDevelopment))
            .andExpect(status().isForbidden)
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
    }
}
