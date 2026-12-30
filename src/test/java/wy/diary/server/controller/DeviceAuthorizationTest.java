package wy.diary.server.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static wy.diary.server.util.DeviceDigest.digest;

@SpringBootTest(properties = "android.appid=fixture_device_owner")
@AutoConfigureMockMvc
@Transactional
class DeviceAuthorizationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    private String issue(boolean expired) {
        String code = UUID.randomUUID().toString().replace("-","");
        db.update("""
            INSERT INTO android_device(owner,code_hash,code_until)
            VALUES ('fixture_device_owner',?,TIMESTAMPADD(MINUTE,?,UTC_TIMESTAMP()))
            """,digest(code),expired ? -1 : 10);
        return code;
    }

    private String pair(String code,int expected) throws Exception {
        String response = mvc.perform(post("/auth/android/pair").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("code",code))))
            .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return expected == 200 ? json.readTree(response).path("data").path("token").asText() : "";
    }

    private void verify(String token,int expected) throws Exception {
        mvc.perform(get("/api/todo/changes").header("Authorization","Bearer " + token))
            .andExpect(status().is(expected));
    }

    @Test void publicProbeAndSelfRevocation() throws Exception {
        mvc.perform(get("/auth/android/info")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.service").value("diary-server"))
            .andExpect(jsonPath("$.data.owner").doesNotExist());
        String first = pair(issue(false),200);
        String other = pair(issue(false),200);
        mvc.perform(delete("/api/android/device")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/android/device").header("Authorization","Bearer " + first))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        verify(first,401);
        verify(other,200);
    }

    @Test void activeDeviceRenewsOnlyNearExpiry() throws Exception {
        String token = pair(issue(false),200);
        byte[] digest = digest(token);
        String remaining = "SELECT TIMESTAMPDIFF(HOUR,UTC_TIMESTAMP(),valid_until) FROM android_device WHERE token_hash=?";
        db.update("UPDATE android_device SET valid_until=UTC_TIMESTAMP()+INTERVAL 45 DAY WHERE token_hash=?",digest);
        verify(token,200);
        org.junit.jupiter.api.Assertions.assertTrue(db.queryForObject(remaining,Integer.class,digest) <= 45 * 24);
        db.update("UPDATE android_device SET valid_until=UTC_TIMESTAMP()+INTERVAL 1 DAY WHERE token_hash=?",digest);
        verify(token,200);
        org.junit.jupiter.api.Assertions.assertTrue(db.queryForObject(remaining,Integer.class,digest) >= 89 * 24);
        db.update("UPDATE android_device SET valid_until=UTC_TIMESTAMP()+INTERVAL 1 DAY,revoked_at=UTC_TIMESTAMP() WHERE token_hash=?",digest);
        verify(token,401);
        org.junit.jupiter.api.Assertions.assertTrue(db.queryForObject(remaining,Integer.class,digest) <= 24);
    }

    @Test void credentialsAreSingleUseAndScopedToOneDevice() throws Exception {
        verify("fixture_device_owner",401);
        pair(issue(true),401);
        String code = issue(false);
        String first = pair(code,200);
        pair(code,401);
        String second = pair(issue(false),200);
        verify(first,200);
        db.update("UPDATE android_device SET revoked_at=UTC_TIMESTAMP() WHERE token_hash=?",digest(first));
        verify(first,401);
        verify(second,200);
        db.update("UPDATE android_device SET valid_until=UTC_TIMESTAMP() WHERE token_hash=?",digest(second));
        verify(second,401);
        mvc.perform(get("/api/images/view").param("file","fixture.jpg").param("id","fixture_device_owner"))
            .andExpect(status().isUnauthorized());
    }
}
